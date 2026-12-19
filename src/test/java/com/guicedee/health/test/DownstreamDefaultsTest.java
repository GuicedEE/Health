package com.guicedee.health.test;

import com.guicedee.client.Environment;
import com.guicedee.client.annotations.HealthDefaults;
import com.guicedee.health.implementations.DownstreamHealthCheck;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DownstreamDefaultsTest {
    @HealthDefaults(downstreamEnabled = "false")
    static class App {}

    @Test
    void sharedLookupControlsReadiness() {
        String key = "HEALTH_DOWNSTREAM_ENABLED";
        String previous = System.clearProperty(key);
        try {
            Environment.configureApplication(App.class);
            var check = new DownstreamHealthCheck();
            assertEquals("disabled", check.call().getData().orElseThrow().get("status"));
            System.setProperty(key, "true");
            assertNotEquals("disabled", check.call().getData().orElseThrow().get("status"));
        } finally {
            if (previous == null) System.clearProperty(key);
            else System.setProperty(key, previous);
            Environment.configureApplication(DownstreamDefaultsTest.class);
        }
    }
}
