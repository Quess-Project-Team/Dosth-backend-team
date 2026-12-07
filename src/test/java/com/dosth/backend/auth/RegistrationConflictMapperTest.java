package com.dosth.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.service.RegistrationConflictMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;

class RegistrationConflictMapperTest {

    @Test
    @DisplayName("1. Username constraint from message maps to 409 USERNAME_TAKEN")
    void testUsernameConstraintFromMessageMapsToUsernameTaken() {
        String msg = "ERROR: duplicate key value violates unique constraint \"uq_user_credentials_username\"";
        DuplicateKeyException ex = new DuplicateKeyException(msg);

        ApiException apiEx = RegistrationConflictMapper.toApiException(ex);

        assertThat(apiEx).isNotNull();
        assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(apiEx.getCode()).isEqualTo("USERNAME_TAKEN");
        assertThat(apiEx.getMessage()).isEqualTo("Username is already taken");
        assertThat(apiEx.getMessage()).doesNotContain("uq_user_credentials_username");
    }

    @Test
    @DisplayName("2. Phone constraint users_phone_key from message maps to 409 PHONE_ALREADY_REGISTERED")
    void testPhoneConstraintUsersPhoneKeyMapsToPhoneAlreadyRegistered() {
        String msg = "ERROR: duplicate key value violates unique constraint \"users_phone_key\"";
        DuplicateKeyException ex = new DuplicateKeyException(msg);

        ApiException apiEx = RegistrationConflictMapper.toApiException(ex);

        assertThat(apiEx).isNotNull();
        assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(apiEx.getCode()).isEqualTo("PHONE_ALREADY_REGISTERED");
        assertThat(apiEx.getMessage()).isEqualTo("Phone number is already registered");
        assertThat(apiEx.getMessage()).doesNotContain("users_phone_key");
    }

    @Test
    @DisplayName("3. Alternate phone constraint uq_users_phone maps to 409 PHONE_ALREADY_REGISTERED")
    void testAlternatePhoneConstraintMapsToPhoneAlreadyRegistered() {
        String msg = "ERROR: duplicate key value violates unique constraint \"uq_users_phone\"";
        DuplicateKeyException ex = new DuplicateKeyException(msg);

        ApiException apiEx = RegistrationConflictMapper.toApiException(ex);

        assertThat(apiEx).isNotNull();
        assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(apiEx.getCode()).isEqualTo("PHONE_ALREADY_REGISTERED");
    }

    @Test
    @DisplayName("4. Case insensitive matching on constraint names")
    void testCaseInsensitiveConstraintMatching() {
        String msg = "ERROR: duplicate key value violates unique constraint \"UQ_USER_CREDENTIALS_USERNAME\"";
        DuplicateKeyException ex = new DuplicateKeyException(msg);

        ApiException apiEx = RegistrationConflictMapper.toApiException(ex);

        assertThat(apiEx).isNotNull();
        assertThat(apiEx.getCode()).isEqualTo("USERNAME_TAKEN");
    }

    @Test
    @DisplayName("5. SQL text containing phone does not match when constraint is not phone constraint")
    void testSqlTextContainingPhoneDoesNotMatchIfConstraintIsUnknown() {
        String msg = "PreparedStatementCallback; SQL [INSERT INTO users (phone, role) VALUES (?, ?)]; "
                + "ERROR: duplicate key value violates unique constraint \"users_pkey\"";
        DuplicateKeyException ex = new DuplicateKeyException(msg);

        ApiException apiEx = RegistrationConflictMapper.toApiException(ex);

        assertThat(apiEx).isNull();
        assertThat(RegistrationConflictMapper.extractConstraint(ex)).isEqualTo("users_pkey");
    }

    @Test
    @DisplayName("6. Unknown constraint returns null")
    void testUnknownConstraintReturnsNull() {
        String msg = "ERROR: duplicate key value violates unique constraint \"some_unknown_constraint\"";
        DuplicateKeyException ex = new DuplicateKeyException(msg);

        ApiException apiEx = RegistrationConflictMapper.toApiException(ex);

        assertThat(apiEx).isNull();
        assertThat(RegistrationConflictMapper.extractConstraint(ex)).isEqualTo("some_unknown_constraint");
    }

    @Test
    @DisplayName("7. Message without constraint pattern returns null")
    void testNoConstraintPatternInMessageReturnsNull() {
        String msg = "General database error without constraint info";
        DuplicateKeyException ex = new DuplicateKeyException(msg);

        ApiException apiEx = RegistrationConflictMapper.toApiException(ex);

        assertThat(apiEx).isNull();
        assertThat(RegistrationConflictMapper.extractConstraint(ex)).isNull();
    }

    @Test
    @DisplayName("8. Null exception returns null")
    void testNullInputReturnsNull() {
        assertThat(RegistrationConflictMapper.toApiException(null)).isNull();
        assertThat(RegistrationConflictMapper.extractConstraint(null)).isNull();
    }

    @Test
    @DisplayName("9. PSQLException cause with mock ServerErrorMessage maps username constraint")
    void testPsqlExceptionCauseWithMockServerErrorMessageUsername() {
        ServerErrorMessage serverErrorMessage = mock(ServerErrorMessage.class);
        when(serverErrorMessage.getConstraint()).thenReturn("uq_user_credentials_username");

        PSQLException psqlException = mock(PSQLException.class);
        when(psqlException.getServerErrorMessage()).thenReturn(serverErrorMessage);

        DuplicateKeyException ex = new DuplicateKeyException("Wrapped execution failure", psqlException);

        ApiException apiEx = RegistrationConflictMapper.toApiException(ex);

        assertThat(apiEx).isNotNull();
        assertThat(apiEx.getCode()).isEqualTo("USERNAME_TAKEN");
        assertThat(RegistrationConflictMapper.extractConstraint(ex)).isEqualTo("uq_user_credentials_username");
    }

    @Test
    @DisplayName("10. PSQLException cause with mock ServerErrorMessage maps phone constraint")
    void testPsqlExceptionCauseWithMockServerErrorMessagePhone() {
        ServerErrorMessage serverErrorMessage = mock(ServerErrorMessage.class);
        when(serverErrorMessage.getConstraint()).thenReturn("users_phone_key");

        PSQLException psqlException = mock(PSQLException.class);
        when(psqlException.getServerErrorMessage()).thenReturn(serverErrorMessage);

        DuplicateKeyException ex = new DuplicateKeyException("Wrapped execution failure", psqlException);

        ApiException apiEx = RegistrationConflictMapper.toApiException(ex);

        assertThat(apiEx).isNotNull();
        assertThat(apiEx.getCode()).isEqualTo("PHONE_ALREADY_REGISTERED");
        assertThat(RegistrationConflictMapper.extractConstraint(ex)).isEqualTo("users_phone_key");
    }

    @Test
    @DisplayName("11. Returned ApiException does not contain sensitive details from input exception")
    void testReturnedApiExceptionDoesNotContainExceptionDetailsOrInputText() {
        String sensitiveDetail = "Key (phone)=(+919876543210) already exists.";
        String msg = "PreparedStatementCallback; " + sensitiveDetail
                + " ERROR: duplicate key value violates unique constraint \"users_phone_key\"";
        DuplicateKeyException ex = new DuplicateKeyException(msg);

        ApiException apiEx = RegistrationConflictMapper.toApiException(ex);

        assertThat(apiEx).isNotNull();
        assertThat(apiEx.getMessage()).doesNotContain("+919876543210");
        assertThat(apiEx.getMessage()).doesNotContain(sensitiveDetail);
        assertThat(apiEx.getMessage()).doesNotContain("users_phone_key");
    }

    @Test
    @DisplayName("12. Email constraint uq_customer_profiles_email_lower maps to 409 EMAIL_ALREADY_REGISTERED without leaking email")
    void testEmailConstraintMapsToEmailAlreadyRegistered() {
        String sensitiveDetail = "Key (lower(email))=(alice@example.com) already exists.";
        String msg = "ERROR: duplicate key value violates unique constraint \"uq_customer_profiles_email_lower\" Detail: "
                + sensitiveDetail;
        DuplicateKeyException ex = new DuplicateKeyException(msg);

        ApiException apiEx = RegistrationConflictMapper.toApiException(ex);

        assertThat(apiEx).isNotNull();
        assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(apiEx.getCode()).isEqualTo("EMAIL_ALREADY_REGISTERED");
        assertThat(apiEx.getMessage()).isEqualTo("Email address is already registered");
        assertThat(apiEx.getMessage()).doesNotContain("alice@example.com");
        assertThat(apiEx.getMessage()).doesNotContain("uq_customer_profiles_email_lower");
    }

    @Test
    @DisplayName("13. PSQLException cause with mock ServerErrorMessage maps email constraint")
    void testPsqlExceptionCauseWithMockServerErrorMessageEmail() {
        ServerErrorMessage serverErrorMessage = mock(ServerErrorMessage.class);
        when(serverErrorMessage.getConstraint()).thenReturn("uq_customer_profiles_email_lower");

        PSQLException psqlException = mock(PSQLException.class);
        when(psqlException.getServerErrorMessage()).thenReturn(serverErrorMessage);

        DuplicateKeyException ex = new DuplicateKeyException("Wrapped execution failure", psqlException);

        ApiException apiEx = RegistrationConflictMapper.toApiException(ex);

        assertThat(apiEx).isNotNull();
        assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(apiEx.getCode()).isEqualTo("EMAIL_ALREADY_REGISTERED");
        assertThat(RegistrationConflictMapper.extractConstraint(ex)).isEqualTo("uq_customer_profiles_email_lower");
    }
}
