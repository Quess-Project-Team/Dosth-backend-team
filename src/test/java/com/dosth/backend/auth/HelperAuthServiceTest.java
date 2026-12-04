package com.dosth.backend.auth;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.HelperRegisterRequest;
import com.dosth.backend.dto.UserAuthResponse;
import com.dosth.backend.dto.UserLoginRequest;
import com.dosth.backend.dto.UserSummaryResponse;
import com.dosth.backend.repository.UserAuthRepository;
import com.dosth.backend.repository.UserAuthRepository.LoginAccount;
import com.dosth.backend.repository.UserRegistrationRepository;
import com.dosth.backend.service.HelperAuthService;
import com.dosth.backend.service.UserTokenService;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class HelperAuthServiceTest {

    @Mock
    private UserRegistrationRepository userRegistrationRepository;

    @Mock
    private UserAuthRepository userAuthRepository;

    @Mock
    private UserTokenService userTokenService;

    @Mock
    private PasswordEncoder passwordEncoder;

    private HelperAuthService helperAuthService;

    private static final String DUMMY_HASH = "$2a$12$dummyhashfordosthtestsalt";
    private static final String REAL_HASH = "$2a$12$realpasswordhashed123456";

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        when(passwordEncoder.encode(anyString())).thenReturn(DUMMY_HASH);

        helperAuthService = new HelperAuthService(
                userRegistrationRepository,
                userAuthRepository,
                userTokenService,
                passwordEncoder
        );
    }

    @Test
    @DisplayName("1. Successful helper register hashes password, inserts records in order, sets PENDING_APPROVAL and NO category interaction")
    void testSuccessfulRegister() {
        HelperRegisterRequest request = new HelperRegisterRequest(
                "Helper_Bob",
                "Bob Builder",
                "+919876543210",
                "Secure@Pass123"
        );

        when(userRegistrationRepository.existsUsername("helper_bob")).thenReturn(false);
        when(userRegistrationRepository.existsPhone("+919876543210")).thenReturn(false);
        when(passwordEncoder.encode("Secure@Pass123")).thenReturn(REAL_HASH);
        when(userRegistrationRepository.insertUser("+919876543210", "HELPER")).thenReturn(201L);

        UserSummaryResponse response = helperAuthService.register(request);

        assertThat(response).isNotNull();
        assertThat(response.userId()).isEqualTo(201L);
        assertThat(response.username()).isEqualTo("helper_bob");
        assertThat(response.role()).isEqualTo("HELPER");
        assertThat(response.name()).isEqualTo("Bob Builder");
        assertThat(response.phone()).isEqualTo("+919876543210");
        assertThat(response.email()).isNull();
        assertThat(response.approvalStatus()).isEqualTo("PENDING_APPROVAL");

        InOrder inOrder = inOrder(userRegistrationRepository);
        inOrder.verify(userRegistrationRepository).insertUser("+919876543210", "HELPER");
        inOrder.verify(userRegistrationRepository).insertHelperProfile(201L, "Bob Builder");
        inOrder.verify(userRegistrationRepository).insertCredentials(201L, "helper_bob", REAL_HASH);

        verify(userRegistrationRepository, never()).insertCredentials(eq(201L), eq("helper_bob"), eq("Secure@Pass123"));
    }

    @Test
    @DisplayName("2. Register with username taken throws 409 USERNAME_TAKEN")
    void testRegisterUsernameTaken() {
        HelperRegisterRequest request = new HelperRegisterRequest(
                "existing_helper",
                "Bob Builder",
                "+919876543210",
                "Secure@Pass123"
        );

        when(userRegistrationRepository.existsUsername("existing_helper")).thenReturn(true);

        assertThatThrownBy(() -> helperAuthService.register(request))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException apiEx = (ApiException) ex;
                    assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(apiEx.getCode()).isEqualTo("USERNAME_TAKEN");
                });

        verify(userRegistrationRepository, never()).insertUser(any(), any());
    }

    @Test
    @DisplayName("3. Register with phone taken throws 409 PHONE_ALREADY_REGISTERED")
    void testRegisterPhoneTaken() {
        HelperRegisterRequest request = new HelperRegisterRequest(
                "new_helper",
                "Bob Builder",
                "+919876543210",
                "Secure@Pass123"
        );

        when(userRegistrationRepository.existsUsername("new_helper")).thenReturn(false);
        when(userRegistrationRepository.existsPhone("+919876543210")).thenReturn(true);

        assertThatThrownBy(() -> helperAuthService.register(request))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException apiEx = (ApiException) ex;
                    assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(apiEx.getCode()).isEqualTo("PHONE_ALREADY_REGISTERED");
                });

        verify(userRegistrationRepository, never()).insertUser(any(), any());
    }

    @Test
    @DisplayName("4a. Register DuplicateKeyException on username race maps to 409 USERNAME_TAKEN")
    void testRegisterDuplicateUsernameRace() {
        HelperRegisterRequest request = new HelperRegisterRequest(
                "new_helper",
                "Bob Builder",
                "+919876543210",
                "Secure@Pass123"
        );

        when(userRegistrationRepository.existsUsername("new_helper")).thenReturn(false);
        when(userRegistrationRepository.existsPhone("+919876543210")).thenReturn(false);
        when(passwordEncoder.encode(anyString())).thenReturn(REAL_HASH);
        when(userRegistrationRepository.insertUser(any(), any())).thenThrow(
                new DuplicateKeyException("duplicate key value violates unique constraint \"uq_user_credentials_username\"")
        );

        assertThatThrownBy(() -> helperAuthService.register(request))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo("USERNAME_TAKEN"));
    }

    @Test
    @DisplayName("4b. Register DuplicateKeyException on phone race maps to 409 PHONE_ALREADY_REGISTERED")
    void testRegisterDuplicatePhoneRace() {
        HelperRegisterRequest request = new HelperRegisterRequest(
                "new_helper",
                "Bob Builder",
                "+919876543210",
                "Secure@Pass123"
        );

        when(userRegistrationRepository.existsUsername("new_helper")).thenReturn(false);
        when(userRegistrationRepository.existsPhone("+919876543210")).thenReturn(false);
        when(passwordEncoder.encode(anyString())).thenReturn(REAL_HASH);
        when(userRegistrationRepository.insertUser(any(), any())).thenThrow(
                new DuplicateKeyException("duplicate key value violates unique constraint \"users_phone_key\"")
        );

        assertThatThrownBy(() -> helperAuthService.register(request))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo("PHONE_ALREADY_REGISTERED"));
    }

    @Test
    @DisplayName("4c. Register DuplicateKeyException on unknown constraint throws IllegalStateException without exposing details")
    void testRegisterUnknownConstraintThrowsIllegalStateException() {
        HelperRegisterRequest request = new HelperRegisterRequest(
                "new_helper",
                "Bob Builder",
                "+919876543210",
                "Secure@Pass123"
        );

        when(userRegistrationRepository.existsUsername("new_helper")).thenReturn(false);
        when(userRegistrationRepository.existsPhone("+919876543210")).thenReturn(false);
        when(passwordEncoder.encode(anyString())).thenReturn(REAL_HASH);
        when(userRegistrationRepository.insertUser(any(), any())).thenThrow(
                new DuplicateKeyException("duplicate key value violates unique constraint \"users_pkey\"")
        );

        assertThatThrownBy(() -> helperAuthService.register(request))
                .isInstanceOf(IllegalStateException.class)
                .satisfies(ex -> {
                    assertThat(ex.getMessage()).isEqualTo("Registration failed because of an unexpected database constraint");
                    assertThat(ex.getMessage()).doesNotContain("users_pkey");
                    assertThat(ex.getCause()).isNull();
                });
    }

    @Test
    @DisplayName("5. Successful helper login with PENDING_APPROVAL returns tokens")
    void testSuccessfulLoginPendingApproval() {
        UserLoginRequest request = new UserLoginRequest("helper_bob", "Secure@Pass123");
        LoginAccount account = new LoginAccount(
                201L, "helper_bob", REAL_HASH, "HELPER", "ACTIVE", "+919876543210", "Bob Builder", null, "PENDING_APPROVAL"
        );

        when(userAuthRepository.findLoginAccount("helper_bob")).thenReturn(Optional.of(account));
        when(passwordEncoder.matches("Secure@Pass123", REAL_HASH)).thenReturn(true);

        UserSummaryResponse summary = new UserSummaryResponse(
                201L, "helper_bob", "HELPER", "Bob Builder", "+919876543210", null, "PENDING_APPROVAL"
        );
        UserAuthResponse tokenResponse = new UserAuthResponse("access.jwt", "refresh.raw", "Bearer", 900, summary);
        when(userTokenService.issueTokens(201L)).thenReturn(tokenResponse);

        UserAuthResponse response = helperAuthService.login(request);

        assertThat(response).isNotNull();
        assertThat(response.user().approvalStatus()).isEqualTo("PENDING_APPROVAL");
        verify(userTokenService).issueTokens(201L);
    }

    @Test
    @DisplayName("6. Successful helper login with APPROVED returns tokens")
    void testSuccessfulLoginApproved() {
        UserLoginRequest request = new UserLoginRequest("helper_bob", "Secure@Pass123");
        LoginAccount account = new LoginAccount(
                201L, "helper_bob", REAL_HASH, "HELPER", "ACTIVE", "+919876543210", "Bob Builder", null, "APPROVED"
        );

        when(userAuthRepository.findLoginAccount("helper_bob")).thenReturn(Optional.of(account));
        when(passwordEncoder.matches("Secure@Pass123", REAL_HASH)).thenReturn(true);

        UserSummaryResponse summary = new UserSummaryResponse(
                201L, "helper_bob", "HELPER", "Bob Builder", "+919876543210", null, "APPROVED"
        );
        UserAuthResponse tokenResponse = new UserAuthResponse("access.jwt", "refresh.raw", "Bearer", 900, summary);
        when(userTokenService.issueTokens(201L)).thenReturn(tokenResponse);

        UserAuthResponse response = helperAuthService.login(request);

        assertThat(response).isNotNull();
        assertThat(response.user().approvalStatus()).isEqualTo("APPROVED");
        verify(userTokenService).issueTokens(201L);
    }

    @Test
    @DisplayName("7. Helper login allows REJECTED (for KYC resubmission) and throws 403 HELPER_ACCOUNT_BLOCKED for SUSPENDED")
    void testLoginBlockedApprovalStatus() {
        UserLoginRequest request = new UserLoginRequest("helper_bob", "Secure@Pass123");

        // REJECTED -> login allowed so helper can access KYC resubmission
        LoginAccount rejected = new LoginAccount(
                201L, "helper_bob", REAL_HASH, "HELPER", "ACTIVE", "+919876543210", "Bob", null, "REJECTED"
        );
        UserSummaryResponse rejectedSummary = new UserSummaryResponse(
                201L, "helper_bob", "HELPER", "Bob", "+919876543210", null, "REJECTED"
        );
        UserAuthResponse rejectedTokenResponse = new UserAuthResponse(
                "access.jwt", "refresh.raw", "Bearer", 900, rejectedSummary
        );
        when(userAuthRepository.findLoginAccount("helper_bob")).thenReturn(Optional.of(rejected));
        when(passwordEncoder.matches("Secure@Pass123", REAL_HASH)).thenReturn(true);
        when(userTokenService.issueTokens(201L)).thenReturn(rejectedTokenResponse);

        UserAuthResponse rejectedResponse = helperAuthService.login(request);
        assertThat(rejectedResponse.user().approvalStatus()).isEqualTo("REJECTED");
        verify(userTokenService, times(1)).issueTokens(201L);

        // SUSPENDED -> still blocked with 403 HELPER_ACCOUNT_BLOCKED
        LoginAccount suspended = new LoginAccount(
                201L, "helper_bob", REAL_HASH, "HELPER", "ACTIVE", "+919876543210", "Bob", null, "SUSPENDED"
        );
        when(userAuthRepository.findLoginAccount("helper_bob")).thenReturn(Optional.of(suspended));

        assertThatThrownBy(() -> helperAuthService.login(request))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException apiEx = (ApiException) ex;
                    assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(apiEx.getCode()).isEqualTo("HELPER_ACCOUNT_BLOCKED");
                });

        verify(userTokenService, times(1)).issueTokens(201L);
    }

    @Test
    @DisplayName("8. Unknown username on helper login throws uniform 401 and executes dummy hash comparison")
    void testLoginUnknownUsername() {
        UserLoginRequest request = new UserLoginRequest("unknown_helper", "Secure@Pass123");
        when(userAuthRepository.findLoginAccount("unknown_helper")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> helperAuthService.login(request))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException apiEx = (ApiException) ex;
                    assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
                    assertThat(apiEx.getCode()).isEqualTo("AUTHENTICATION_FAILED");
                    assertThat(apiEx.getMessage()).isEqualTo("Invalid username or password");
                });

        verify(passwordEncoder, times(1)).matches(eq("Secure@Pass123"), eq(DUMMY_HASH));
        verify(userTokenService, never()).issueTokens(any());
    }

    @Test
    @DisplayName("9. Wrong password on helper login throws uniform 401")
    void testLoginWrongPassword() {
        UserLoginRequest request = new UserLoginRequest("helper_bob", "Wrong@Pass123");
        LoginAccount account = new LoginAccount(
                201L, "helper_bob", REAL_HASH, "HELPER", "ACTIVE", "+919876543210", "Bob", null, "PENDING_APPROVAL"
        );

        when(userAuthRepository.findLoginAccount("helper_bob")).thenReturn(Optional.of(account));
        when(passwordEncoder.matches("Wrong@Pass123", REAL_HASH)).thenReturn(false);

        assertThatThrownBy(() -> helperAuthService.login(request))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException apiEx = (ApiException) ex;
                    assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
                    assertThat(apiEx.getCode()).isEqualTo("AUTHENTICATION_FAILED");
                });

        verify(userTokenService, never()).issueTokens(any());
    }

    @Test
    @DisplayName("10. Non-helper role (e.g. CUSTOMER) on helper login endpoint throws uniform 401 with dummy comparison")
    void testLoginWrongRoleUniform401() {
        UserLoginRequest request = new UserLoginRequest("customer_alice", "Secure@Pass123");
        LoginAccount account = new LoginAccount(
                101L, "customer_alice", REAL_HASH, "CUSTOMER", "ACTIVE", "+919876543210", "Alice", "alice@test.com", null
        );

        when(userAuthRepository.findLoginAccount("customer_alice")).thenReturn(Optional.of(account));

        assertThatThrownBy(() -> helperAuthService.login(request))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException apiEx = (ApiException) ex;
                    assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
                    assertThat(apiEx.getCode()).isEqualTo("AUTHENTICATION_FAILED");
                });

        verify(passwordEncoder).matches(eq("Secure@Pass123"), eq(DUMMY_HASH));
    }

    @Test
    @DisplayName("11. Inactive helper user status throws 403 ACCOUNT_NOT_ACTIVE")
    void testLoginInactiveAccountThrows403() {
        UserLoginRequest request = new UserLoginRequest("helper_bob", "Secure@Pass123");
        LoginAccount account = new LoginAccount(
                201L, "helper_bob", REAL_HASH, "HELPER", "DEACTIVATED", "+919876543210", "Bob", null, "PENDING_APPROVAL"
        );

        when(userAuthRepository.findLoginAccount("helper_bob")).thenReturn(Optional.of(account));
        when(passwordEncoder.matches("Secure@Pass123", REAL_HASH)).thenReturn(true);

        assertThatThrownBy(() -> helperAuthService.login(request))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException apiEx = (ApiException) ex;
                    assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(apiEx.getCode()).isEqualTo("ACCOUNT_NOT_ACTIVE");
                });

        verify(userTokenService, never()).issueTokens(any());
    }
}
