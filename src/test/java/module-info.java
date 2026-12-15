open module guiced.health.test {
    requires transitive com.guicedee.health;
    requires com.guicedee.service.registry;
    requires org.junit.jupiter.api;
    requires static lombok;
    requires jakarta.cdi;
    requires java.net.http;
    requires io.vertx.core;
    requires io.vertx.healthcheck;
    requires transitive com.guicedee.modules.services.health;

    exports com.guicedee.health.test;
}
