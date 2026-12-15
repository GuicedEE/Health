package com.guicedee.health.test;

import org.eclipse.microprofile.health.HealthCheckResponse;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class HealthResponseBuilderTest {
    @Test
    void buildsNamedResponsesWithExplicitStatusAndTypedData() {
        var up = HealthCheckResponse.named("storage").down().status(true)
                .withData("region", "local")
                .withData("freeBytes", 5_000_000_000L)
                .withData("writable", true)
                .build();
        var down = HealthCheckResponse.named("storage").up().status(false).build();

        assertEquals("storage", up.getName());
        assertEquals(HealthCheckResponse.Status.UP, up.getStatus());
        assertEquals(Map.of("region", "local", "freeBytes", 5_000_000_000L, "writable", true),
                up.getData().orElseThrow());
        assertEquals(HealthCheckResponse.Status.DOWN, down.getStatus());
    }

    @Test
    void rejectsMissingEmptyAndWhitespaceOnlyNames() {
        assertThrows(IllegalArgumentException.class, () -> HealthCheckResponse.builder().build());
        assertThrows(IllegalArgumentException.class, () -> HealthCheckResponse.named("").build());
        assertThrows(IllegalArgumentException.class, () -> HealthCheckResponse.named(" \t").build());
    }
}
