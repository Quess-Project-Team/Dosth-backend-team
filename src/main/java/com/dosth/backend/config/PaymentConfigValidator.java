package com.dosth.backend.config;

import jakarta.annotation.PostConstruct;
import java.util.Arrays;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration
@EnableConfigurationProperties(PaymentProperties.class)
public class PaymentConfigValidator {

    private final PaymentProperties properties;
    private final Environment environment;

    public PaymentConfigValidator(PaymentProperties properties, Environment environment) {
        this.properties = properties;
        this.environment = environment;
    }

    @PostConstruct
    public void validate() {
        String provider = properties.getGateway().getProvider();
        if (provider == null || provider.isBlank()) {
            throw new IllegalStateException("payment.gateway.provider must not be blank.");
        }

        String normalizedProvider = provider.trim().toLowerCase();

        boolean isProd = Arrays.stream(environment.getActiveProfiles())
                .anyMatch(p -> "prod".equalsIgnoreCase(p) || "production".equalsIgnoreCase(p));

        if ("mock".equals(normalizedProvider)) {
            if (isProd) {
                throw new IllegalStateException("Mock payment gateway cannot be used in production environment.");
            }
        } else if ("razorpay".equals(normalizedProvider)) {
            PaymentProperties.Razorpay razorpay = properties.getRazorpay();
            if (razorpay.getKeyId() == null || razorpay.getKeyId().isBlank()) {
                throw new IllegalStateException("Razorpay configuration is incomplete. Missing required property: payment.razorpay.key-id");
            }
            if (razorpay.getKeySecret() == null || razorpay.getKeySecret().isBlank()) {
                throw new IllegalStateException("Razorpay configuration is incomplete. Missing required property: payment.razorpay.key-secret");
            }
            if (razorpay.getWebhookSecret() == null || razorpay.getWebhookSecret().isBlank()) {
                throw new IllegalStateException("Razorpay configuration is incomplete. Missing required property: payment.razorpay.webhook-secret");
            }
        } else {
            throw new IllegalStateException("Unsupported payment gateway provider: " + provider);
        }
    }
}
