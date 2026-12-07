package com.dosth.backend.auth;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.service.AuthInputNormalizer;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AuthInputNormalizerTest {

    @Nested
    @DisplayName("Username normalization and validation")
    class UsernameTests {

        @Test
        @DisplayName("Valid username is lowercased")
        void testValidUsernameTrimmedAndLowercased() {
            String result = AuthInputNormalizer.normalizeUsername("John_Doe.99");
            assertThat(result).isEqualTo("john_doe.99");
        }

        @Test
        @DisplayName("Untrimmed username with leading or trailing spaces is rejected")
        void testUntrimmedUsernameIsRejected() {
            assertThatThrownBy(() -> AuthInputNormalizer.normalizeUsername("  John_Doe.99  "))
                    .isInstanceOf(ApiException.class)
                    .satisfies(ex -> {
                        ApiException apiEx = (ApiException) ex;
                        assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                        assertThat(apiEx.getFieldErrors()).anyMatch(fe -> fe.field().equals("username"));
                    });
        }

        @Test
        @DisplayName("Username minimum 4 characters is accepted")
        void testMinLengthUsernameAccepted() {
            String result = AuthInputNormalizer.normalizeUsername("abcd");
            assertThat(result).isEqualTo("abcd");
        }

        @Test
        @DisplayName("Username maximum 30 characters is accepted")
        void testMaxLengthUsernameAccepted() {
            String username = "a" + "b".repeat(29);
            String result = AuthInputNormalizer.normalizeUsername(username);
            assertThat(result).isEqualTo(username.toLowerCase());
        }

        @Test
        @DisplayName("Reject null, blank or empty username")
        void testRejectNullOrBlank() {
            assertThatThrownBy(() -> AuthInputNormalizer.normalizeUsername(null))
                    .isInstanceOf(ApiException.class)
                    .satisfies(ex -> assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));

            assertThatThrownBy(() -> AuthInputNormalizer.normalizeUsername(""))
                    .isInstanceOf(ApiException.class);

            assertThatThrownBy(() -> AuthInputNormalizer.normalizeUsername("   "))
                    .isInstanceOf(ApiException.class);
        }

        @Test
        @DisplayName("Reject username starting with a digit or symbol")
        void testRejectStartingWithNonLetter() {
            assertThatThrownBy(() -> AuthInputNormalizer.normalizeUsername("1abcde"))
                    .isInstanceOf(ApiException.class);

            assertThatThrownBy(() -> AuthInputNormalizer.normalizeUsername("_abcde"))
                    .isInstanceOf(ApiException.class);

            assertThatThrownBy(() -> AuthInputNormalizer.normalizeUsername(".abcde"))
                    .isInstanceOf(ApiException.class);
        }

        @Test
        @DisplayName("Reject username too short (3 chars) or too long (31 chars)")
        void testRejectInvalidLengths() {
            assertThatThrownBy(() -> AuthInputNormalizer.normalizeUsername("abc"))
                    .isInstanceOf(ApiException.class);

            assertThatThrownBy(() -> AuthInputNormalizer.normalizeUsername("a" + "b".repeat(30)))
                    .isInstanceOf(ApiException.class);
        }

        @Test
        @DisplayName("Reject illegal characters in username")
        void testRejectIllegalCharacters() {
            assertThatThrownBy(() -> AuthInputNormalizer.normalizeUsername("user@name"))
                    .isInstanceOf(ApiException.class);

            assertThatThrownBy(() -> AuthInputNormalizer.normalizeUsername("user-name"))
                    .isInstanceOf(ApiException.class);

            assertThatThrownBy(() -> AuthInputNormalizer.normalizeUsername("user name"))
                    .isInstanceOf(ApiException.class);

            assertThatThrownBy(() -> AuthInputNormalizer.normalizeUsername("user#name"))
                    .isInstanceOf(ApiException.class);
        }
    }

    @Nested
    @DisplayName("Name normalization and validation")
    class NameTests {

        @Test
        @DisplayName("Valid name trims and collapses whitespace")
        void testValidNameTrimsAndCollapsesSpaces() {
            String result = AuthInputNormalizer.normalizeName("  John   William   Doe  ");
            assertThat(result).isEqualTo("John William Doe");
        }

        @Test
        @DisplayName("Valid name with hyphens, dots and apostrophes")
        void testValidNameWithSpecialAllowedChars() {
            String result = AuthInputNormalizer.normalizeName("Mary-Jane O'Connor Jr.");
            assertThat(result).isEqualTo("Mary-Jane O'Connor Jr.");
        }

        @Test
        @DisplayName("Reject null, blank or empty name")
        void testRejectNullOrBlankName() {
            assertThatThrownBy(() -> AuthInputNormalizer.normalizeName(null))
                    .isInstanceOf(ApiException.class);

            assertThatThrownBy(() -> AuthInputNormalizer.normalizeName("   "))
                    .isInstanceOf(ApiException.class);
        }

        @Test
        @DisplayName("Reject name containing digits or disallowed symbols")
        void testRejectDigitsAndSymbolsInName() {
            assertThatThrownBy(() -> AuthInputNormalizer.normalizeName("John 2nd"))
                    .isInstanceOf(ApiException.class);

            assertThatThrownBy(() -> AuthInputNormalizer.normalizeName("John @Doe"))
                    .isInstanceOf(ApiException.class);

            assertThatThrownBy(() -> AuthInputNormalizer.normalizeName("John_Doe"))
                    .isInstanceOf(ApiException.class);
        }

        @Test
        @DisplayName("Reject name shorter than 2 characters")
        void testRejectSingleCharName() {
            assertThatThrownBy(() -> AuthInputNormalizer.normalizeName("A"))
                    .isInstanceOf(ApiException.class);
        }
    }

    @Nested
    @DisplayName("Phone normalization and validation")
    class PhoneTests {

        @Test
        @DisplayName("10-digit Indian phone starting with 6-9 is prefixed with +91")
        void testIndian10DigitPrefixedWithPlus91() {
            assertThat(AuthInputNormalizer.normalizePhone("9876543210")).isEqualTo("+919876543210");
            assertThat(AuthInputNormalizer.normalizePhone("8876543210")).isEqualTo("+918876543210");
            assertThat(AuthInputNormalizer.normalizePhone("7876543210")).isEqualTo("+917876543210");
            assertThat(AuthInputNormalizer.normalizePhone("6876543210")).isEqualTo("+916876543210");
        }

        @Test
        @DisplayName("Indian phone with spaces and hyphens cleaned and converted to +91")
        void testIndianPhoneWithFormattingCleaned() {
            assertThat(AuthInputNormalizer.normalizePhone(" 98765-43210 ")).isEqualTo("+919876543210");
            assertThat(AuthInputNormalizer.normalizePhone("9876 543 210")).isEqualTo("+919876543210");
        }

        @Test
        @DisplayName("Already formatted E.164 phone is preserved")
        void testE164PhonePreserved() {
            assertThat(AuthInputNormalizer.normalizePhone("+919876543210")).isEqualTo("+919876543210");
            assertThat(AuthInputNormalizer.normalizePhone("+14155552671")).isEqualTo("+14155552671");
            assertThat(AuthInputNormalizer.normalizePhone("+442071838750")).isEqualTo("+442071838750");
        }

        @Test
        @DisplayName("Reject null, blank or empty phone")
        void testRejectNullOrBlankPhone() {
            assertThatThrownBy(() -> AuthInputNormalizer.normalizePhone(null))
                    .isInstanceOf(ApiException.class);

            assertThatThrownBy(() -> AuthInputNormalizer.normalizePhone("   "))
                    .isInstanceOf(ApiException.class);
        }

        @Test
        @DisplayName("Reject phone with letters, invalid digits or too short")
        void testRejectInvalidPhone() {
            assertThatThrownBy(() -> AuthInputNormalizer.normalizePhone("98765abcde"))
                    .isInstanceOf(ApiException.class);

            assertThatThrownBy(() -> AuthInputNormalizer.normalizePhone("12345"))
                    .isInstanceOf(ApiException.class);

            // 10-digit Indian phone starting with 5 (not 6-9 and not starting with +)
            assertThatThrownBy(() -> AuthInputNormalizer.normalizePhone("5123456789"))
                    .isInstanceOf(ApiException.class);
        }
    }

    @Nested
    @DisplayName("Email normalization and validation")
    class EmailTests {

        @Test
        @DisplayName("Valid email is trimmed and lowercased")
        void testValidEmailTrimmedAndLowercased() {
            assertThat(AuthInputNormalizer.normalizeEmail("  User.Test@Example.COM  "))
                    .isEqualTo("user.test@example.com");
        }

        @Test
        @DisplayName("Optional email trims, lowercases, and converts blank or null to null")
        void testOptionalEmailNormalizesAndBlankToNull() {
            assertThat(AuthInputNormalizer.normalizeOptionalEmail("  User.Test@Example.COM  "))
                    .isEqualTo("user.test@example.com");
            assertThat(AuthInputNormalizer.normalizeOptionalEmail(null)).isNull();
            assertThat(AuthInputNormalizer.normalizeOptionalEmail("")).isNull();
            assertThat(AuthInputNormalizer.normalizeOptionalEmail("   ")).isNull();
        }

        @Test
        @DisplayName("Reject null, blank or empty email")
        void testRejectNullOrBlankEmail() {
            assertThatThrownBy(() -> AuthInputNormalizer.normalizeEmail(null))
                    .isInstanceOf(ApiException.class);

            assertThatThrownBy(() -> AuthInputNormalizer.normalizeEmail("   "))
                    .isInstanceOf(ApiException.class);
        }

        @Test
        @DisplayName("Reject invalid email forms")
        void testRejectInvalidEmailForms() {
            assertThatThrownBy(() -> AuthInputNormalizer.normalizeEmail("plainaddress"))
                    .isInstanceOf(ApiException.class);

            assertThatThrownBy(() -> AuthInputNormalizer.normalizeEmail("@missinguser.com"))
                    .isInstanceOf(ApiException.class);

            assertThatThrownBy(() -> AuthInputNormalizer.normalizeEmail("missingdomain@.com"))
                    .isInstanceOf(ApiException.class);

            assertThatThrownBy(() -> AuthInputNormalizer.normalizeEmail("user@example"))
                    .isInstanceOf(ApiException.class);
        }
    }

    @Nested
    @DisplayName("Password validation")
    class PasswordTests {

        @Test
        @DisplayName("Valid strong password passes validation")
        void testValidPasswordPasses() {
            assertThatCode(() -> AuthInputNormalizer.validatePassword("Secure#Pass123", "johndoe"))
                    .doesNotThrowAnyException();
        }

        @Test
        @DisplayName("Reject password missing uppercase letter")
        void testRejectMissingUppercase() {
            assertThatThrownBy(() -> AuthInputNormalizer.validatePassword("secure#pass123", "johndoe"))
                    .isInstanceOf(ApiException.class);
        }

        @Test
        @DisplayName("Reject password missing lowercase letter")
        void testRejectMissingLowercase() {
            assertThatThrownBy(() -> AuthInputNormalizer.validatePassword("SECURE#PASS123", "johndoe"))
                    .isInstanceOf(ApiException.class);
        }

        @Test
        @DisplayName("Reject password missing digit")
        void testRejectMissingDigit() {
            assertThatThrownBy(() -> AuthInputNormalizer.validatePassword("Secure#Password", "johndoe"))
                    .isInstanceOf(ApiException.class);
        }

        @Test
        @DisplayName("Reject password missing special character")
        void testRejectMissingSpecialChar() {
            assertThatThrownBy(() -> AuthInputNormalizer.validatePassword("SecurePass123", "johndoe"))
                    .isInstanceOf(ApiException.class);
        }

        @Test
        @DisplayName("Reject password containing spaces")
        void testRejectPasswordWithSpaces() {
            assertThatThrownBy(() -> AuthInputNormalizer.validatePassword("Secure #Pass123", "johndoe"))
                    .isInstanceOf(ApiException.class);
        }

        @Test
        @DisplayName("Reject password shorter than 8 characters")
        void testRejectPasswordTooShort() {
            assertThatThrownBy(() -> AuthInputNormalizer.validatePassword("Sec#1a", "johndoe"))
                    .isInstanceOf(ApiException.class);
        }

        @Test
        @DisplayName("Reject password exceeding 72 bytes")
        void testRejectPasswordExceeding72Bytes() {
            // 73 ASCII characters
            String longPw = "Secure#Pass1" + "a".repeat(61);
            assertThat(longPw.getBytes(StandardCharsets.UTF_8).length).isGreaterThan(72);
            assertThatThrownBy(() -> AuthInputNormalizer.validatePassword(longPw, "johndoe"))
                    .isInstanceOf(ApiException.class);
        }

        @Test
        @DisplayName("Reject password with multi-byte characters whose char count is <=72 but UTF-8 byte length > 72")
        void testRejectPasswordMultiByteExceeding72Bytes() {
            // "Ab1#" is 4 chars, 4 bytes. 25 euro symbols "€" is 25 chars, 75 bytes. Total = 29 chars, 79 bytes.
            String multiBytePw = "Ab1#" + "€".repeat(25);
            assertThat(multiBytePw.length()).isLessThanOrEqualTo(72);
            assertThat(multiBytePw.getBytes(StandardCharsets.UTF_8).length).isGreaterThan(72);

            assertThatThrownBy(() -> AuthInputNormalizer.validatePassword(multiBytePw, "johndoe"))
                    .isInstanceOf(ApiException.class)
                    .satisfies(ex -> {
                        ApiException apiEx = (ApiException) ex;
                        assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                        assertThat(apiEx.getFieldErrors()).anyMatch(fe ->
                                fe.field().equals("password") &&
                                fe.message().equals("Password exceeds maximum byte length of 72 bytes")
                        );
                    });
        }

        @Test
        @DisplayName("Reject password containing normalized username case-insensitively")
        void testRejectPasswordContainingUsername() {
            assertThatThrownBy(() -> AuthInputNormalizer.validatePassword("MyJohnDoePass#123", "johndoe"))
                    .isInstanceOf(ApiException.class)
                    .hasMessageContaining("Request validation failed");

            assertThatThrownBy(() -> AuthInputNormalizer.validatePassword("MyJOHNDOEPass#123", "johndoe"))
                    .isInstanceOf(ApiException.class);
        }
    }
}
