package com.guicedee.health.implementations;

import com.guicedee.health.HealthOptions;
import com.guicedee.vertx.web.spi.VertxRouterConfigurator;
import io.vertx.core.Handler;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.healthchecks.CheckResult;
import io.vertx.ext.healthchecks.HealthChecks;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;

/**
 * Configures the Vert.x Web Router to expose health check endpoints.
 *
 * <p>This configurator reads {@link HealthOptions} to determine the paths for the following endpoints:</p>
 * <ul>
 *     <li>Aggregated Health: defaults to {@code /health}</li>
 *     <li>Liveness: defaults to {@code /health/live}</li>
 *     <li>Readiness: defaults to {@code /health/ready}</li>
 *     <li>Startup: defaults to {@code /health/started}</li>
 * </ul>
 * <p>Each endpoint renders its Vert.x {@link HealthChecks} results in MicroProfile Health format.</p>
 */
public class HealthRouterConfigurator implements VertxRouterConfigurator<HealthRouterConfigurator> {
    /**
     * Creates a new health router configurator.
     */
    public HealthRouterConfigurator() {
        // Route configuration is applied when a router is supplied to builder.
    }

    /**
     * Configures the router with health check endpoints.
     *
     * @param router the router to configure
     * @return the configured router
     */
    @Override
    public Router builder(Router router) {
        HealthOptions options = HealthPreStartup.getOptions();
        if (options != null && !options.enabled()) {
            return router;
        }

        HealthChecks healthChecks = HealthPreStartup.getHealthChecks();
        HealthChecks livenessChecks = HealthPreStartup.getLivenessChecks();
        HealthChecks readinessChecks = HealthPreStartup.getReadinessChecks();
        HealthChecks startupChecks = HealthPreStartup.getStartupChecks();

        String healthPath = options != null ? options.path() : "/health";
        String livenessPath = options != null ? options.livenessPath() : "/health/live";
        String readinessPath = options != null ? options.readinessPath() : "/health/ready";
        String startupPath = options != null ? options.startupPath() : "/health/started";

        router.get(healthPath).handler(handler(healthChecks));
        router.get(livenessPath).handler(handler(livenessChecks));
        router.get(readinessPath).handler(handler(readinessChecks));
        router.get(startupPath).handler(handler(startupChecks));

        return router;
    }

    private static Handler<RoutingContext> handler(HealthChecks checks) {
        return context -> checks.checkStatus().compose(result -> {
            JsonArray entries = new JsonArray();
            int httpStatus = appendChecks(result, "", entries);
            boolean up = result.getUp();
            JsonObject body = new JsonObject().put("status", up ? "UP" : "DOWN").put("checks", entries);
            return context.response().setStatusCode(httpStatus)
                    .putHeader("Content-Type", "application/json;charset=UTF-8")
                    .end(body.encode());
        }).onFailure(context::fail);
    }

    private static int appendChecks(CheckResult result, String path, JsonArray entries) {
        if (result.getChecks() != null) {
            int status = 200;
            for (CheckResult child : result.getChecks()) {
                String childPath = path.isEmpty() ? child.getId() : path + "/" + child.getId();
                int childStatus = appendChecks(child, childPath, entries);
                if (childStatus != 200 && status != 500) status = childStatus;
            }
            return status;
        }
        String name = result.getStatus() instanceof HealthPreStartup.ResponseStatus status ? status.name : path;
        JsonObject entry = new JsonObject().put("name", name).put("status", result.getUp() ? "UP" : "DOWN");
        JsonObject data = result.getData();
        if (data != null) entry.put("data", data);
        entries.add(entry);
        if (result.getFailure() != null && data != null && data.getBoolean("procedure-execution-failure", false))
            return 500;
        return result.getUp() ? 200 : 503;
    }

    /**
     * Returns the sort order for this configurator.
     *
     * @return the sort order value
     */
    @Override
    public Integer sortOrder() {
        return Integer.MIN_VALUE + 60;
    }
}
