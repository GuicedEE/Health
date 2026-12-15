package com.guicedee.health.test;

import com.guicedee.client.IGuiceContext;
import com.guicedee.health.implementations.HealthPreStartup;
import com.guicedee.health.implementations.HealthRouterConfigurator;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.healthchecks.Status;
import io.vertx.ext.web.Router;
import jakarta.enterprise.inject.Produces;
import org.eclipse.microprofile.health.HealthCheck;
import org.eclipse.microprofile.health.HealthCheckResponse;
import org.eclipse.microprofile.health.Readiness;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HealthRouterTest {
    private static volatile Supplier<HealthCheckResponse> readiness = HealthRouterTest::ready;
    private Vertx vertx;

    @BeforeEach
    void startHealth() throws Exception {
        var context = IGuiceContext.instance();
        IGuiceContext.registerModule(HealthRouterTest.class);
        context.inject();
        context.getLoadingFinished().toCompletionStage().toCompletableFuture().get(15, TimeUnit.SECONDS);
        vertx = IGuiceContext.get(Vertx.class);
    }

    @Test
    void servesMicroProfileResponsesForHealthyDownAndFailedChecks() throws Exception {
        String plainCheck = "coverage/nested";
        String throwingCheck = "coverage/throwing";
        var checks = HealthPreStartup.getHealthChecks();
        var router = new HealthRouterConfigurator().builder(Router.router(vertx));
        var server = await(vertx.createHttpServer().requestHandler(router).listen(0, "127.0.0.1"));
        try (var client = HttpClient.newHttpClient()) {
            checks.register(plainCheck, promise -> promise.complete(Status.OK()));
            var aggregate = getHealth(client, server.actualPort(), "/health", 200, "UP");
            var plain = entry(aggregate, plainCheck);
            assertEquals("UP", plain.getString("status"));
            assertFalse(plain.containsKey("data"));

            var live = getHealth(client, server.actualPort(), "/health/live", 200, "UP");
            assertEquals("value", entry(live, "with-data").getJsonObject("data").getString("key"));
            var ready = getHealth(client, server.actualPort(), "/health/ready", 200, "UP");
            assertEquals("accepting", entry(ready, "route-readiness").getJsonObject("data").getString("mode"));
            var startup = getHealth(client, server.actualPort(), "/health/started", 200, "UP");
            assertEquals("UP", entry(startup, "mock-startup").getString("status"));

            readiness = () -> HealthCheckResponse.named("route-readiness").down().withData("mode", "draining").build();
            var down = getHealth(client, server.actualPort(), "/health/ready", 503, "DOWN");
            var downCheck = entry(down, "route-readiness");
            assertEquals("DOWN", downCheck.getString("status"));
            assertEquals("draining", downCheck.getJsonObject("data").getString("mode"));
            assertEquals("DOWN", entry(getHealth(client, server.actualPort(), "/health", 503, "DOWN"),
                    "route-readiness").getString("status"));

            readiness = () -> {
                throw new IllegalStateException("readiness fixture failed");
            };
            var failed = getHealth(client, server.actualPort(), "/health/ready", 503, "DOWN");
            assertTrue(failed.getJsonArray("checks").stream().map(JsonObject.class::cast)
                    .anyMatch(check -> "DOWN".equals(check.getString("status"))
                            && check.getJsonObject("data") != null
                            && "readiness fixture failed".equals(check.getJsonObject("data").getString("cause"))));

            checks.register(throwingCheck, promise -> {
                throw new IllegalStateException("Vert.x procedure failed");
            });
            var procedureFailure = getHealth(client, server.actualPort(), "/health", 500, "DOWN");
            var failedProcedure = entry(procedureFailure, throwingCheck);
            assertEquals("DOWN", failedProcedure.getString("status"));
            assertTrue(failedProcedure.getJsonObject("data").getBoolean("procedure-execution-failure"));
        } finally {
            readiness = HealthRouterTest::ready;
            checks.unregister(plainCheck);
            checks.unregister(throwingCheck);
            await(server.close());
        }
    }

    @Test
    void disabledHealthLeavesRouterWithoutHealthEndpoints() {
        String previous = System.setProperty("HEALTH_ENABLED", "false");
        try {
            var router = Router.router(vertx);
            assertSame(router, new HealthRouterConfigurator().builder(router));
            assertTrue(router.getRoutes().isEmpty());
        } finally {
            if (previous == null) System.clearProperty("HEALTH_ENABLED");
            else System.setProperty("HEALTH_ENABLED", previous);
        }
    }

    private static HealthCheckResponse ready() {
        return HealthCheckResponse.named("route-readiness").up().withData("mode", "accepting").build();
    }

    private static <T> T await(Future<T> future) throws Exception {
        return future.toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    private static JsonObject getHealth(HttpClient client, int port, String path, int statusCode, String status)
            throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10)).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(statusCode, response.statusCode(), () -> path + " returned " + response.body());
        assertEquals("application/json;charset=UTF-8", response.headers().firstValue("Content-Type").orElseThrow());
        var body = new JsonObject(response.body());
        assertEquals(status, body.getString("status"), path);
        return body;
    }

    private static JsonObject entry(JsonObject response, String name) {
        return response.getJsonArray("checks").stream().map(JsonObject.class::cast)
                .filter(check -> name.equals(check.getString("name")))
                .findFirst().orElseThrow(() -> new AssertionError("Missing check " + name + " in " + response));
    }

    public static class ProducedChecks {
        @Produces
        @Readiness
        private static final HealthCheck ROUTE_READINESS = () -> readiness.get();
    }
}
