package com.dosth.backend;

import com.dosth.backend.auth.AdminCredentialProvisioningRunner;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.web.SecurityFilterChain;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
    "jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
    "admin.totp-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
})
class DosthBackendApplicationTests {

    @Autowired(required = false)
    private AdminCredentialProvisioningRunner provisioningRunner;

    @Autowired(required = false)
    private SecurityFilterChain securityFilterChain;

    @Test
    @DisplayName("Application context loads in servlet web mode and security filter chain is available")
    void contextLoads() {
        // Confirms that normal API startup remains unaffected
        // and the provisioning runner bean is not activated by default
        assertThat(provisioningRunner).isNull();

        // Servlet security filter chain remains available in normal web mode
        assertThat(securityFilterChain).isNotNull();
    }

}
