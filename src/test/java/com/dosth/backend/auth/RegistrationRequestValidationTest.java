package com.dosth.backend.auth;

import com.dosth.backend.dto.CustomerRegisterRequest;
import com.dosth.backend.dto.HelperRegisterRequest;
import com.dosth.backend.dto.LogoutRequest;
import com.dosth.backend.dto.RefreshTokenRequest;
import com.dosth.backend.dto.UserLoginRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RegistrationRequestValidationTest {

    private static Validator validator;

    @BeforeAll
    static void setUpValidator() {
        ValidatorFactory factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @Nested
    @DisplayName("CustomerRegisterRequest validation")
    class CustomerValidationTests {

        @Test
        @DisplayName("Valid customer registration request produces zero violations")
        void testValidCustomerRequest() {
            CustomerRegisterRequest request = new CustomerRegisterRequest(
                    "valid_user",
                    "John Doe",
                    "+919876543210",
                    "john.doe@example.com",
                    "Secure@Password123"
            );

            Set<ConstraintViolation<CustomerRegisterRequest>> violations = validator.validate(request);
            assertThat(violations).isEmpty();
        }

        @Test
        @DisplayName("Null and blank fields produce violations on customer registration")
        void testNullAndBlankCustomerFields() {
            CustomerRegisterRequest request = new CustomerRegisterRequest(
                    "",
                    "  ",
                    null,
                    "",
                    null
            );

            Set<ConstraintViolation<CustomerRegisterRequest>> violations = validator.validate(request);
            assertThat(violations).isNotEmpty();
            assertThat(violations).anyMatch(v -> v.getPropertyPath().toString().equals("username"));
            assertThat(violations).anyMatch(v -> v.getPropertyPath().toString().equals("name"));
            assertThat(violations).anyMatch(v -> v.getPropertyPath().toString().equals("phone"));
            assertThat(violations).anyMatch(v -> v.getPropertyPath().toString().equals("email"));
            assertThat(violations).anyMatch(v -> v.getPropertyPath().toString().equals("password"));
        }

        @Test
        @DisplayName("Username pattern rejections on customer registration")
        void testUsernamePatternViolations() {
            CustomerRegisterRequest request = new CustomerRegisterRequest(
                    "1baduser",
                    "John Doe",
                    "+919876543210",
                    "john@example.com",
                    "Secure@Password123"
            );

            Set<ConstraintViolation<CustomerRegisterRequest>> violations = validator.validate(request);
            assertThat(violations).anyMatch(v -> v.getPropertyPath().toString().equals("username"));
        }

        @Test
        @DisplayName("Password pattern rejections on customer registration")
        void testPasswordPatternViolations() {
            CustomerRegisterRequest request = new CustomerRegisterRequest(
                    "valid_user",
                    "John Doe",
                    "+919876543210",
                    "john@example.com",
                    "weakpass"
            );

            Set<ConstraintViolation<CustomerRegisterRequest>> violations = validator.validate(request);
            assertThat(violations).anyMatch(v -> v.getPropertyPath().toString().equals("password"));
        }

        @Test
        @DisplayName("Validation error messages are static and do not echo the submitted secret or sensitive payload")
        void testMessagesNeverContainSubmittedSensitivePayload() {
            String sensitivePayload = "MySecretPassword!99";
            CustomerRegisterRequest request = new CustomerRegisterRequest(
                    "valid_user",
                    "John Doe",
                    "+919876543210",
                    "john@example.com",
                    sensitivePayload
            );

            Set<ConstraintViolation<CustomerRegisterRequest>> violations = validator.validate(request);
            assertThat(violations).isEmpty();

            String submittedUsername = "valid_user";
            String submittedBadPassword = "bad";
            CustomerRegisterRequest badPw = new CustomerRegisterRequest(
                    submittedUsername,
                    "John Doe",
                    "+919876543210",
                    "john@example.com",
                    submittedBadPassword
            );
            Set<ConstraintViolation<CustomerRegisterRequest>> pwViolations = validator.validate(badPw);
            assertThat(pwViolations).isNotEmpty();
            for (ConstraintViolation<CustomerRegisterRequest> v : pwViolations) {
                assertThat(v.getMessage())
                        .doesNotContain(submittedBadPassword)
                        .doesNotContain(submittedUsername);
            }
        }
    }

    @Nested
    @DisplayName("HelperRegisterRequest validation (no categoryIds per amendment A1/A2)")
    class HelperValidationTests {

        @Test
        @DisplayName("Valid helper registration request produces zero violations")
        void testValidHelperRequest() {
            HelperRegisterRequest request = new HelperRegisterRequest(
                    "helper_plumber",
                    "Bob Builder",
                    "+919876543210",
                    "Secure@Password123"
            );

            Set<ConstraintViolation<HelperRegisterRequest>> violations = validator.validate(request);
            assertThat(violations).isEmpty();
        }

        @Test
        @DisplayName("Null and blank fields produce violations on helper registration")
        void testNullAndBlankHelperFields() {
            HelperRegisterRequest request = new HelperRegisterRequest(
                    "",
                    "",
                    null,
                    null
            );

            Set<ConstraintViolation<HelperRegisterRequest>> violations = validator.validate(request);
            assertThat(violations).isNotEmpty();
            assertThat(violations).anyMatch(v -> v.getPropertyPath().toString().equals("username"));
            assertThat(violations).anyMatch(v -> v.getPropertyPath().toString().equals("name"));
            assertThat(violations).anyMatch(v -> v.getPropertyPath().toString().equals("phone"));
            assertThat(violations).anyMatch(v -> v.getPropertyPath().toString().equals("password"));
        }

        @Test
        @DisplayName("Invalid username and password patterns produce violations on helper registration")
        void testHelperInvalidPatterns() {
            HelperRegisterRequest request = new HelperRegisterRequest(
                    "inv@lid!",
                    "Bob Builder",
                    "+919876543210",
                    "lowercaseonly123"
            );

            Set<ConstraintViolation<HelperRegisterRequest>> violations = validator.validate(request);
            assertThat(violations).anyMatch(v -> v.getPropertyPath().toString().equals("username"));
            assertThat(violations).anyMatch(v -> v.getPropertyPath().toString().equals("password"));
        }
    }

    @Nested
    @DisplayName("UserLoginRequest, RefreshTokenRequest and LogoutRequest validation")
    class OtherDtoValidationTests {

        @Test
        @DisplayName("Valid login request has no violations, blank fields have violations")
        void testLoginRequestValidation() {
            UserLoginRequest valid = new UserLoginRequest("valid_user", "Valid@Password123");
            assertThat(validator.validate(valid)).isEmpty();

            UserLoginRequest invalid = new UserLoginRequest("", "");
            assertThat(validator.validate(invalid)).hasSize(2);
        }

        @Test
        @DisplayName("RefreshTokenRequest and LogoutRequest validate refreshToken presence")
        void testTokenRequestsValidation() {
            assertThat(validator.validate(new RefreshTokenRequest("valid-refresh-token"))).isEmpty();
            assertThat(validator.validate(new RefreshTokenRequest(""))).hasSize(1);
            assertThat(validator.validate(new RefreshTokenRequest(null))).hasSize(1);

            assertThat(validator.validate(new LogoutRequest("valid-refresh-token"))).isEmpty();
            assertThat(validator.validate(new LogoutRequest(""))).hasSize(1);
            assertThat(validator.validate(new LogoutRequest(null))).hasSize(1);
        }
    }
}
