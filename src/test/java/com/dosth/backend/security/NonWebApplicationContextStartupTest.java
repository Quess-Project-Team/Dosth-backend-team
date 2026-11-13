package com.dosth.backend.security;

import com.dosth.backend.service.AdminCredentialProvisioningService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
        "spring.main.web-application-type=none",
        "jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "admin.totp-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
    }
)
class NonWebApplicationContextStartupTest {

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired(required = false)
    private SecurityFilterChain securityFilterChain;

    @Autowired
    private AdminCredentialProvisioningService provisioningService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Test
    @DisplayName("Application context starts successfully in non-web mode without HttpSecurity/SecurityFilterChain")
    void testNonWebApplicationContextStartsSuccessfully() {
        assertThat(applicationContext).isNotNull();

        // HttpSecurity and SecurityFilterChain are absent in non-web context
        assertThat(securityFilterChain).isNull();

        // Essential beans for provisioning remain available and uninhibited
        assertThat(provisioningService).isNotNull();
        assertThat(passwordEncoder).isNotNull();
    }
}

