package com.guicedee.health.implementations;

import com.guicedee.client.utils.Discovery;

import com.guicedee.client.IGuiceContext;
import com.guicedee.client.services.lifecycle.IGuicePreDestroy;
import com.guicedee.client.services.lifecycle.IGuicePreStartup;
import com.guicedee.client.services.lifecycle.IGuicePostStartup;
import com.guicedee.health.HealthOptions;
import com.guicedee.vertx.spi.VertXPreStartup;
import com.google.inject.TypeLiteral;
import com.google.inject.gee.InjectionPoint;
import com.guicedee.client.services.IGuiceConfig;
import com.guicedee.client.services.lifecycle.IGuiceConfigurator;
import jakarta.enterprise.inject.Produces;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.function.Supplier;
import io.smallrye.mutiny.Uni;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.healthchecks.HealthChecks;
import io.vertx.ext.healthchecks.Status;
import org.eclipse.microprofile.health.HealthCheck;
import org.eclipse.microprofile.health.HealthCheckResponse;
import org.eclipse.microprofile.health.Liveness;
import org.eclipse.microprofile.health.Readiness;
import org.eclipse.microprofile.health.Startup;

import java.util.ArrayList;
import java.util.List;

/**
 * Handles the lifecycle and registration of health checks in Guiced.
 *
 * <p>This class implements multiple Guiced lifecycle interfaces:</p>
 * <ul>
 *     <li>{@link IGuicePreStartup}: Initializes Vert.x {@link HealthChecks} instances and scans for {@link HealthCheck} implementations.</li>
 *     <li>{@link IGuicePostStartup}: Instantiates health checks via Guice and registers them with Vert.x health check instances.</li>
 *     <li>{@link IGuicePreDestroy}: Handles cleanup during application shutdown.</li>
 * </ul>
 */
public class HealthPreStartup
        implements IGuicePreStartup<HealthPreStartup>,
                IGuicePostStartup<HealthPreStartup>,
                IGuiceConfigurator<HealthPreStartup>,
                IGuicePreDestroy<HealthPreStartup> {
    /**
     * Creates a new health pre-startup handler.
     */
    public HealthPreStartup() {}

    /**
     * The main aggregated health checks instance.
     */
    private static HealthChecks healthChecks;
    /**
     * The liveness health checks instance.
     */
    private static HealthChecks livenessChecks;
    /**
     * The readiness health checks instance.
     */
    private static HealthChecks readinessChecks;
    /**
     * The startup health checks instance.
     */
    private static HealthChecks startupChecks;

    /**
     * List of discovered health check classes.
     */
    private static final List<Class<? extends HealthCheck>> healthCheckClasses = new ArrayList<>();

    /**
     * Initializes Vert.x health check instances and discovers health check implementations.
     *
     * @return a list of futures representing startup completion
     */
    @Override
    public List<Future<Boolean>> onStartup() {
        if (healthChecks == null) {
            var vertx = VertXPreStartup.getVertx();
            healthChecks = HealthChecks.create(vertx);
            livenessChecks = HealthChecks.create(vertx);
            readinessChecks = HealthChecks.create(vertx);
            startupChecks = HealthChecks.create(vertx);

            healthCheckClasses.addAll(Discovery.implementations(HealthCheck.class).stream()
                    .map(type -> type.asSubclass(HealthCheck.class))
                    .toList());
        }
        return List.of(Future.succeededFuture(true));
    }

    /**
     * Instantiates discovered health checks via Guice and registers them with Vert.x.
     *
     * @return a list of Uni representing registration completion
     */
    @Override
    public List<Uni<Boolean>> postLoad() {
        return List.of(Uni.createFrom().item(() -> {
            for (var type : healthCheckClasses)
                registerQualified(type, type.getName(), () -> IGuiceContext.get(type));

            if (CdiProducers.TYPE != null) registerProducers(CdiProducers.TYPE);
            return true;
        }));
    }

    private void registerProducers(Class<? extends java.lang.annotation.Annotation> annotation) {
        for (var type : Discovery.classesWithMethodAnnotation(annotation)) {
            for (var method : type.getDeclaredMethods()) {
                if (method.isAnnotationPresent(annotation) && !method.isBridge()
                        && HealthCheck.class.isAssignableFrom(method.getReturnType()))
                    registerQualified(method, method.toGenericString(), () -> produce(method));
            }
        }
        for (var type : Discovery.classesWithFieldAnnotation(annotation)) {
            for (var field : type.getDeclaredFields()) {
                if (field.isAnnotationPresent(annotation) && HealthCheck.class.isAssignableFrom(field.getType()))
                    registerQualified(field, field.toGenericString(), () -> {
                        try {
                            field.setAccessible(true);
                            return (HealthCheck) field.get(Modifier.isStatic(field.getModifiers()) ? null : IGuiceContext.get(type));
                        } catch (IllegalAccessException e) {
                            throw new IllegalStateException("Cannot read health producer " + field, e);
                        }
                    });
            }
        }
    }

    private static final class CdiProducers {
        private static final Class<? extends java.lang.annotation.Annotation> TYPE = load();

        private static Class<? extends java.lang.annotation.Annotation> load() {
            try {
                return Produces.class;
            } catch (NoClassDefFoundError absent) {
                return null;
            }
        }
    }

    @Override
    public IGuiceConfig<?> configure(IGuiceConfig<?> config) {
        if (!Discovery.isSpiOnly()) config.setAnnotationScanning(true).setMethodInfo(true).setFieldInfo(true)
                .setIgnoreClassVisibility(true).setIgnoreMethodVisibility(true).setIgnoreFieldVisibility(true);
        return config;
    }

    private HealthCheck produce(Method method) {
        Class<?> owner = method.getDeclaringClass();
        var arguments = InjectionPoint.forMethod(method, TypeLiteral.get(owner)).getDependencies().stream()
                .map(dependency -> IGuiceContext.get(dependency.getKey())).toArray();
        try {
            method.setAccessible(true);
            return (HealthCheck) method.invoke(Modifier.isStatic(method.getModifiers()) ? null : IGuiceContext.get(owner), arguments);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot invoke health producer " + method, e);
        }
    }

    private void registerQualified(AnnotatedElement member, String id, Supplier<HealthCheck> provider) {
        boolean live = member.isAnnotationPresent(Liveness.class);
        boolean ready = member.isAnnotationPresent(Readiness.class);
        boolean starting = member.isAnnotationPresent(Startup.class);
        boolean legacy = java.util.Arrays.stream(member.getAnnotations())
                .anyMatch(a -> a.annotationType().getName().equals("org.eclipse.microprofile.health.Health"));
        if (!live && !ready && !starting && !legacy) return;
        HealthCheck check = java.util.Objects.requireNonNull(provider.get(), "Null health check from " + id);
        if (live) register(livenessChecks, id, check);
        if (ready) register(readinessChecks, id, check);
        if (starting) register(startupChecks, id, check);
        register(healthChecks, id, check);
    }

    /**
     * Registers a MicroProfile {@link HealthCheck} to a Vert.x {@link HealthChecks} instance.
     *
     * @param hc    The Vert.x health checks instance to register with.
     * @param check The MicroProfile health check to register.
     */
    private void register(HealthChecks hc, String name, HealthCheck check) {
        hc.unregister(name);
        hc.register(name, 2000, promise -> {
            try {
                promise.complete(new ResponseStatus(check.call()));
            } catch (Exception e) {
                promise.fail(e);
            }
        });
    }

    /** Carries the per-invocation response name alongside the native Vert.x check data. */
    static final class ResponseStatus extends Status {
        final String name;

        ResponseStatus(HealthCheckResponse response) {
            name = response.getName();
            setOk(response.getStatus() == HealthCheckResponse.Status.UP);
            response.getData().ifPresent(data -> setData(new JsonObject(data)));
        }
    }

    /**
     * Returns the aggregated health checks instance.
     *
     * @return The HealthChecks instance.
     */
    public static HealthChecks getHealthChecks() {
        if (healthChecks == null) {
            new HealthPreStartup().onStartup();
        }
        return healthChecks;
    }

    /**
     * Returns the liveness health checks instance.
     *
     * @return The liveness HealthChecks instance.
     */
    public static HealthChecks getLivenessChecks() {
        if (livenessChecks == null) {
            new HealthPreStartup().onStartup();
        }
        return livenessChecks;
    }

    /**
     * Returns the readiness health checks instance.
     *
     * @return The readiness HealthChecks instance.
     */
    public static HealthChecks getReadinessChecks() {
        if (readinessChecks == null) {
            new HealthPreStartup().onStartup();
        }
        return readinessChecks;
    }

    /**
     * Returns the startup health checks instance.
     *
     * @return The startup HealthChecks instance.
     */
    public static HealthChecks getStartupChecks() {
        if (startupChecks == null) {
            new HealthPreStartup().onStartup();
        }
        return startupChecks;
    }

    /**
     * Retrieves the {@link HealthOptions} annotation from the application configuration.
     *
     * @return The HealthOptions annotation, or null if not found.
     */
    public static HealthOptions getOptions() {
        var healthConfig = Discovery.annotations(HealthOptions.class);
        if (healthConfig.size() == 1) {
            HealthOptions annotation = healthConfig.getFirst();
            return new HealthOptions() {
                @Override
                public Class<? extends java.lang.annotation.Annotation> annotationType() {
                    return HealthOptions.class;
                }

                @Override
                public boolean enabled() {
                    return Boolean.parseBoolean(com.guicedee.client.Environment.getSystemPropertyOrEnvironment(
                            "HEALTH_ENABLED", String.valueOf(annotation.enabled())));
                }

                @Override
                public String path() {
                    return com.guicedee.client.Environment.getSystemPropertyOrEnvironment(
                            "HEALTH_PATH", annotation.path());
                }

                @Override
                public String livenessPath() {
                    return com.guicedee.client.Environment.getSystemPropertyOrEnvironment(
                            "HEALTH_LIVENESS_PATH", annotation.livenessPath());
                }

                @Override
                public String readinessPath() {
                    return com.guicedee.client.Environment.getSystemPropertyOrEnvironment(
                            "HEALTH_READINESS_PATH", annotation.readinessPath());
                }

                @Override
                public String startupPath() {
                    return com.guicedee.client.Environment.getSystemPropertyOrEnvironment(
                            "HEALTH_STARTUP_PATH", annotation.startupPath());
                }
            };
        }
        return null;
    }

    /**
     * Performs cleanup during application shutdown.
     */
    @Override
    public void onDestroy() {
        healthCheckClasses.clear();
        healthChecks = null;
        livenessChecks = null;
        readinessChecks = null;
        startupChecks = null;
    }

    /**
     * Returns the sort order for this lifecycle hook.
     *
     * @return the sort order value
     */
    @Override
    public Integer sortOrder() {
        return Integer.MIN_VALUE + 60; // Just after VertXPreStartup (MIN_VALUE + 50)
    }
}
