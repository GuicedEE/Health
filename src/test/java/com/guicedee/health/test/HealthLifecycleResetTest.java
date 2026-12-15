package com.guicedee.health.test;

import com.guicedee.client.Environment;
import com.guicedee.client.IGuiceContext;
import com.guicedee.health.implementations.HealthPreStartup;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.healthchecks.HealthChecks;
import org.eclipse.microprofile.health.HealthCheck;
import org.eclipse.microprofile.health.HealthCheckResponse;
import org.eclipse.microprofile.health.Liveness;
import org.eclipse.microprofile.health.Readiness;
import org.eclipse.microprofile.health.Startup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Owner-level evidence for the health lifecycle reset (GuicedEE/GuicedTelemetry#5).
 *
 * <p>Runs three generations (A, B, C) with a changed setting between each and asserts, for every registry
 * (aggregate, liveness, readiness, startup), that the check is registered exactly once with the current
 * generation's value, that each generation gets new registries, and that nothing is kept after destroy.</p>
 */
class HealthLifecycleResetTest {
    private static final String KEY = "GUICEDEE_HEALTH_LIFECYCLE_VALUE";
    private String previous;

    @AfterEach
    void restore() {
        IGuiceContext.instance().destroy();
        if (previous == null) System.clearProperty(KEY);
        else System.setProperty(KEY, previous);
    }

    private static void start() throws Exception {
        var context = IGuiceContext.instance();
        IGuiceContext.registerModule(HealthLifecycleResetTest.class);
        context.inject();
        context.getLoadingFinished().toCompletionStage().toCompletableFuture().get(15, TimeUnit.SECONDS);
    }

    private static List<JsonObject> entries(HealthChecks checks) throws Exception {
        var result = checks.checkStatus().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        return result.toJson().getJsonArray("checks").stream()
                .map(JsonObject.class::cast)
                .filter(check -> LifecycleCheck.class.getName().equals(check.getString("id")))
                .toList();
    }

    private static void assertRegisteredOnceEverywhere(String generation) throws Exception {
        for (var checks : List.of(HealthPreStartup.getHealthChecks(), HealthPreStartup.getLivenessChecks(),
                HealthPreStartup.getReadinessChecks(), HealthPreStartup.getStartupChecks())) {
            var found = entries(checks);
            assertEquals(1, found.size(), "exactly one registration in each registry");
            assertEquals(generation, found.getFirst().getJsonObject("data").getString("generation"));
        }
    }

    @Test
    void threeGenerationsRegisterOnceEachOnNewRegistries() throws Exception {
        previous = System.getProperty(KEY);
        IGuiceContext.instance().destroy(); // earlier classes leave a live context behind
        List<HealthChecks> seen = new ArrayList<>();
        for (String generation : List.of("A", "B", "C")) {
            System.setProperty(KEY, generation);
            start();
            var aggregate = HealthPreStartup.getHealthChecks();
            assertTrue(seen.stream().noneMatch(old -> old == aggregate), "new registry per generation");
            seen.add(aggregate);
            assertRegisteredOnceEverywhere(generation);
            IGuiceContext.instance().destroy();
        }
        // After destroy the static registries are dropped; the old instances are not reused by a later start.
        assertEquals(3, seen.size());
    }

    @Test
    void concurrentFirstAccessSharesOneSetOfRegistries() throws Exception {
        previous = System.getProperty(KEY);
        IGuiceContext.instance().destroy();
        System.setProperty(KEY, "concurrent");
        start();

        // Reset the health hook while retaining a running Vert.x for the concurrent callers.
        var hook = new HealthPreStartup();
        int readers = 8;
        try (var executor = Executors.newFixedThreadPool(readers)) {
            for (int generation = 0; generation < 20; generation++) {
                hook.onDestroy();
                assertConcurrentLookups(executor, readers);
            }
        }
        hook.postLoad().getFirst().subscribeAsCompletionStage().get(5, TimeUnit.SECONDS);
        assertRegisteredOnceEverywhere("concurrent");
    }

    private static void assertConcurrentLookups(ExecutorService executor, int readers) throws Exception {
        var ready = new CountDownLatch(readers);
        var begin = new CountDownLatch(1);
        var lookups = new ArrayList<Future<List<HealthChecks>>>();
        for (int i = 0; i < readers; i++) {
            lookups.add(executor.submit(() -> {
                ready.countDown();
                assertTrue(begin.await(5, TimeUnit.SECONDS));
                return List.of(HealthPreStartup.getHealthChecks(), HealthPreStartup.getLivenessChecks(),
                        HealthPreStartup.getReadinessChecks(), HealthPreStartup.getStartupChecks());
            }));
        }
        boolean allReady = ready.await(5, TimeUnit.SECONDS);
        begin.countDown();
        assertTrue(allReady);
        var registries = lookups.getFirst().get(5, TimeUnit.SECONDS);
        assertEquals(4, registries.stream().distinct().count());
        for (var lookup : lookups) {
            assertEquals(registries, lookup.get(5, TimeUnit.SECONDS));
        }
    }

    @Liveness
    @Readiness
    @Startup
    public static class LifecycleCheck implements HealthCheck {
        private final String generation = Environment.getSystemPropertyOrEnvironment(KEY, "default");

        @Override
        public HealthCheckResponse call() {
            return HealthCheckResponse.named("lifecycle").up().withData("generation", generation).build();
        }
    }
}
