package com.dosth.backend.payments;

import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.dosth.backend.config.PaymentConfigValidator;
import com.dosth.backend.config.PaymentProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;

class PaymentConfigValidatorTest {

    @Test
    @DisplayName("provider=mock in dev/default profile succeeds")
    void testMockInDevProfileSucceeds() {
        PaymentProperties properties = new PaymentProperties();
        properties.getGateway().setProvider("mock");

        Environment env = mock(Environment.class);
        when(env.getActiveProfiles()).thenReturn(new String[]{"default"});

        PaymentConfigValidator validator = new PaymentConfigValidator(properties, env);
        assertThatNoException().isThrownBy(validator::validate);
    }

    @Test
    @DisplayName("provider=mock in prod profile refuses to start")
    void testMockInProdProfileThrows() {
        PaymentProperties properties = new PaymentProperties();
        properties.getGateway().setProvider("mock");

        Environment env = mock(Environment.class);
        when(env.getActiveProfiles()).thenReturn(new String[]{"production"});

        PaymentConfigValidator validator = new PaymentConfigValidator(properties, env);
        assertThatThrownBy(validator::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Mock payment gateway cannot be used in production environment.");
    }

    @Test
    @DisplayName("provider=razorpay with blank key-id fails fast")
    void testRazorpayBlankKeyIdThrows() {
        PaymentProperties properties = new PaymentProperties();
        properties.getGateway().setProvider("razorpay");
        properties.getRazorpay().setKeyId("");
        properties.getRazorpay().setKeySecret("secret");
        properties.getRazorpay().setWebhookSecret("wh_secret");

        Environment env = mock(Environment.class);
        when(env.getActiveProfiles()).thenReturn(new String[]{"prod"});

        PaymentConfigValidator validator = new PaymentConfigValidator(properties, env);
        assertThatThrownBy(validator::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("payment.razorpay.key-id");
    }

    @Test
    @DisplayName("provider=razorpay with blank key-secret fails fast")
    void testRazorpayBlankKeySecretThrows() {
        PaymentProperties properties = new PaymentProperties();
        properties.getGateway().setProvider("razorpay");
        properties.getRazorpay().setKeyId("key");
        properties.getRazorpay().setKeySecret("");
        properties.getRazorpay().setWebhookSecret("wh_secret");

        Environment env = mock(Environment.class);
        when(env.getActiveProfiles()).thenReturn(new String[]{"prod"});

        PaymentConfigValidator validator = new PaymentConfigValidator(properties, env);
        assertThatThrownBy(validator::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("payment.razorpay.key-secret");
    }

    @Test
    @DisplayName("provider=razorpay with blank webhook-secret fails fast")
    void testRazorpayBlankWebhookSecretThrows() {
        PaymentProperties properties = new PaymentProperties();
        properties.getGateway().setProvider("razorpay");
        properties.getRazorpay().setKeyId("key");
        properties.getRazorpay().setKeySecret("secret");
        properties.getRazorpay().setWebhookSecret("");

        Environment env = mock(Environment.class);
        when(env.getActiveProfiles()).thenReturn(new String[]{"prod"});

        PaymentConfigValidator validator = new PaymentConfigValidator(properties, env);
        assertThatThrownBy(validator::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("payment.razorpay.webhook-secret");
    }

    @Test
    @DisplayName("provider=razorpay with all keys present succeeds")
    void testRazorpayAllKeysPresentSucceeds() {
        PaymentProperties properties = new PaymentProperties();
        properties.getGateway().setProvider("razorpay");
        properties.getRazorpay().setKeyId("key");
        properties.getRazorpay().setKeySecret("secret");
        properties.getRazorpay().setWebhookSecret("wh_secret");

        Environment env = mock(Environment.class);
        when(env.getActiveProfiles()).thenReturn(new String[]{"prod"});

        PaymentConfigValidator validator = new PaymentConfigValidator(properties, env);
        assertThatNoException().isThrownBy(validator::validate);
    }
}
