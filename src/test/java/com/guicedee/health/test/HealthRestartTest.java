package com.guicedee.health.test;

import com.guicedee.client.IGuiceContext;
import com.guicedee.health.implementations.HealthPreStartup;
import io.vertx.core.Vertx;
import io.vertx.ext.healthchecks.HealthChecks;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HealthRestartTest {
    @Test
    void newLifecycleRegistersChecksOnTheNewVertx() throws Exception {
        var context = IGuiceContext.instance();
        try {
            var first = context.inject();
            context.getLoadingFinished().toCompletionStage().toCompletableFuture().get(15, TimeUnit.SECONDS);
            var firstChecks = first.getInstance(HealthChecks.class);
            var firstVertx = first.getInstance(Vertx.class);
            context.destroy();

            var second = context.inject();
            context.getLoadingFinished().toCompletionStage().toCompletableFuture().get(15, TimeUnit.SECONDS);
            assertNotSame(firstVertx, second.getInstance(Vertx.class));
            assertNotSame(firstChecks, second.getInstance(HealthChecks.class));
            var result = HealthPreStartup.getLivenessChecks().checkStatus()
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertTrue(result.toJson().getJsonArray("checks").stream()
                    .map(io.vertx.core.json.JsonObject.class::cast)
                    .anyMatch(check -> HealthIntegrationTest.MockLivenessCheck.class.getName().equals(check.getString("id"))));
        } finally {
            context.destroy();
        }
    }
}
