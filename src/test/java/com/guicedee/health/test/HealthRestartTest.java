package com.guicedee.health.test;

import com.guicedee.client.IGuiceContext;
import com.guicedee.client.Environment;
import com.guicedee.health.implementations.HealthPreStartup;
import io.vertx.core.Vertx;
import io.vertx.ext.healthchecks.HealthChecks;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.eclipse.microprofile.health.HealthCheck;
import org.eclipse.microprofile.health.HealthCheckResponse;
import org.eclipse.microprofile.health.Liveness;

import static org.junit.jupiter.api.Assertions.*;

class HealthRestartTest {
    @Test
    void newLifecycleRegistersChecksOnTheNewVertx() throws Exception {
        var context = IGuiceContext.instance();
        String previous = System.setProperty("GUICEDEE_HEALTH_RESET_VALUE", "A");
        try {
            IGuiceContext.registerModule(HealthRestartTest.class);
            var first = context.inject();
            context.getLoadingFinished().toCompletionStage().toCompletableFuture().get(15, TimeUnit.SECONDS);
            var firstChecks = first.getInstance(HealthChecks.class);
            var firstVertx = first.getInstance(Vertx.class);
            assertGeneration("A");
            context.destroy();

            System.setProperty("GUICEDEE_HEALTH_RESET_VALUE", "B");
            IGuiceContext.registerModule(HealthRestartTest.class);
            var second = context.inject();
            context.getLoadingFinished().toCompletionStage().toCompletableFuture().get(15, TimeUnit.SECONDS);
            assertNotSame(firstVertx, second.getInstance(Vertx.class));
            assertNotSame(firstChecks, second.getInstance(HealthChecks.class));
            assertGeneration("B");
        } finally {
            context.destroy();
            if (previous == null) System.clearProperty("GUICEDEE_HEALTH_RESET_VALUE");
            else System.setProperty("GUICEDEE_HEALTH_RESET_VALUE", previous);
        }
    }

    private static void assertGeneration(String expected) throws Exception {
        var result = HealthPreStartup.getLivenessChecks().checkStatus()
                .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        var checks = result.toJson().getJsonArray("checks").stream()
                .map(io.vertx.core.json.JsonObject.class::cast)
                .filter(check -> GenerationCheck.class.getName().equals(check.getString("id")))
                .toList();
        assertEquals(1, checks.size());
        assertEquals(expected, checks.getFirst().getJsonObject("data").getString("generation"));
    }

    @Liveness
    public static class GenerationCheck implements HealthCheck {
        private final String generation = Environment.getSystemPropertyOrEnvironment("GUICEDEE_HEALTH_RESET_VALUE", "default");

        @Override
        public HealthCheckResponse call() {
            return HealthCheckResponse.named("generation").up().withData("generation", generation).build();
        }
    }
}
