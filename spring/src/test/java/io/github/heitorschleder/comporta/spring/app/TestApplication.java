package io.github.heitorschleder.comporta.spring.app;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** Lives outside the starter's package, as a real application would, so component scanning cannot pick up the
 * auto-configuration's nested classes. */
@SpringBootApplication
public class TestApplication {

    @Bean
    MeterRegistry meterRegistry() {
        return new SimpleMeterRegistry();
    }

    @RestController
    static class Endpoints {

        @GetMapping("/api/search/products")
        String search() {
            return "results";
        }

        @PostMapping("/api/orders")
        String order() {
            return "created";
        }

        @GetMapping("/health")
        String health() {
            return "up";
        }
    }
}
