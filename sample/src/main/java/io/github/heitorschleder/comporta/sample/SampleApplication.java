package io.github.heitorschleder.comporta.sample;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * A small API with two limits: product search per API key (configured in application.yml, applied by the
 * starter's filter) and verification codes per phone number (programmatic, in {@link VerificationCodeController}).
 */
@SpringBootApplication
public class SampleApplication {

    public static void main(String[] args) {
        SpringApplication.run(SampleApplication.class, args);
    }
}
