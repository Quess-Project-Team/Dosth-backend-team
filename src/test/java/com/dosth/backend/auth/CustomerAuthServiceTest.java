package com.dosth.backend.auth;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.CustomerRegisterRequest;
import com.dosth.backend.dto.UserAuthResponse;
import com.dosth.backend.dto.UserLoginRequest;
import com.dosth.backend.dto.UserSummaryResponse;
import com.dosth.backend.repository.UserAuthRepository;
import com.dosth.backend.repository.UserAuthRepository.LoginAccount;
import com.dosth.backend.repository.UserRegistrationRepository;
import com.dosth.backend.service.CustomerAuthService;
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

class CustomerAuthServiceTest {

    @Mock
    private UserRegistrationRepository userRegistrationRepository;

    @Mock
    private UserAuthRepository userAuthRepository;

    @Mock
    private UserTokenService userTokenService;

    @Mock
    private PasswordEncoder passwordEncoder;

    private CustomerAuthService customerAuthService;

    private static final String DUMMY_HASH = "$2a$12$dummyhashfordosthtestsalt";
    private static final String REAL_HASH = "$2a$12$realpasswordhashed123456";

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        when(passwordEncoder.encode(anyString())).thenReturn(DUMMY_HASH);

        customerAuthService = new CustomerAuthService(
                userRegistrationRepository,
                userAuthRepository,
                userTokenService,
                passwordEncoder
        );
    }

    @Test
    @DisplayName("1. Successful customer register hashes password and inserts records in correct order")
    void testSuccessfulRegister() {
        CustomerRegisterRequest request = new CustomerRegisterRequest(
                "Cust_User",
                "Alice Smith",
                "+919876543210",
                "Alice@Example.com",
                "Secure@Pass123"
        );

        when(userRegistrationRepository.existsUsername("cust_user")).thenReturn(false);
        when(userRegistrationRepository.existsPhone("+919876543210")).thenReturn(false);
        when(passwordEncoder.encode("Secure@Pass123")).thenReturn(REAL_HASH);
        when(userRegistrationRepository.insertUser("+919876543210", "CUSTOMER")).thenReturn(101L);

        UserSummaryResponse response = customerAuthService.register(request);

        assertThat(response).isNotNull();
        assertThat(response.userId()).isEqualTo(101L);
        assertThat(response.username()).isEqualTo("cust_user");
        assertThat(response.role()).isEqualTo("CUSTOMER");
        assertThat(response.name()).isEqualTo("Alice Smith");
        assertThat(response.phone()).isEqualTo("+919876543210");
        assertThat(response.email()).isEqualTo("alice@example.com");
        assertThat(response.approvalStatus()).isNull();

        InOrder inOrder = inOrder(userRegistrationRepository);
        inOrder.verify(userRegistrationRepository).insertUser("+919876543210", "CUSTOMER");
        inOrder.verify(userRegistrationRepository).insertCustomerProfile(101L, "Alice Smith", "alice@example.com");
        inOrder.verify(userRegistrationRepository).insertCredentials(101L, "cust_user", REAL_HASH);

        verify(userRegistrationRepository, never()).insertCredentials(eq(101L), eq("cust_user"), eq("Secure@Pass123"));
    }

    @Test
    @DisplayName("2. Register with username taken throws 409 USERNAME_TAKEN")
    void testRegisterUsernameTaken() {
        CustomerRegisterRequest request = new CustomerRegisterRequest(
                "existing_user",
                "Alice Smith",
                "+919876543210",
                "alice@example.com",
                "Secure@Pass123"
        );

        when(userRegistrationRepository.existsUsername("existing_user")).thenReturn(true);

        assertThatThrownBy(() -> customerAuthService.register(request))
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
        CustomerRegisterRequest request = new CustomerRegisterRequest(
                "new_user",
                "Alice Smith",
                "+919876543210",
                "alice@example.com",
                "Secure@Pass123"
        );

        when(userRegistrationRepository.existsUsername("new_user")).thenReturn(false);
        when(userRegistrationRepository.existsPhone("+919876543210")).thenReturn(true);

        assertThatThrownBy(() -> customerAuthService.register(request))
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
        CustomerRegisterRequest request = new CustomerRegisterRequest(
                "new_user",
                "Alice Smith",
                "+919876543210",
                "alice@example.com",
                "Secure@Pass123"
        );

        when(userRegistrationRepository.existsUsername("new_user")).thenReturn(false);
        when(userRegistrationRepository.existsPhone("+919876543210")).thenReturn(false);
        when(passwordEncoder.encode(anyString())).thenReturn(REAL_HASH);
        when(userRegistrationRepository.insertUser(any(), any())).thenThrow(
                new DuplicateKeyException("duplicate key value violates unique constraint \"uq_user_credentials_username\"")
        );

        assertThatThrownBy(() -> customerAuthService.register(request))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo("USERNAME_TAKEN"));
    }

    @Test
    @DisplayName("4b. Register DuplicateKeyException on phone race maps to 409 PHONE_ALREADY_REGISTERED")
    void testRegisterDuplicatePhoneRace() {
        CustomerRegisterRequest request = new CustomerRegisterRequest(
                "new_user",
                "Alice Smith",
                "+919876543210",
                "alice@example.com",
                "Secure@Pass123"
        );

        when(userRegistrationRepository.existsUsername("new_user")).thenReturn(false);
        when(userRegistrationRepository.existsPhone("+919876543210")).thenReturn(false);
        when(passwordEncoder.encode(anyString())).thenReturn(REAL_HASH);
        when(userRegistrationRepository.insertUser(any(), any())).thenThrow(
                new DuplicateKeyException("duplicate key value violates unique constraint \"users_phone_key\"")
        );

        assertThatThrownBy(() -> customerAuthService.register(request))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo("PHONE_ALREADY_REGISTERED"));
    }

    @Test
    @DisplayName("3b. Register with email taken throws 409 EMAIL_ALREADY_REGISTERED")
    void testRegisterEmailTaken() {
        CustomerRegisterRequest request = new CustomerRegisterRequest(
                "new_user",
                "Alice Smith",
                "+919876543210",
                "Alice@Example.com",
                "Secure@Pass123"
        );

        when(userRegistrationRepository.existsUsername("new_user")).thenReturn(false);
        when(userRegistrationRepository.existsPhone("+919876543210")).thenReturn(false);
        when(userRegistrationRepository.existsEmail("alice@example.com")).thenReturn(true);

        assertThatThrownBy(() -> customerAuthService.register(request))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException apiEx = (ApiException) ex;
                    assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(apiEx.getCode()).isEqualTo("EMAIL_ALREADY_REGISTERED");
                });

        verify(userRegistrationRepository, never()).insertUser(any(), any());
    }

    @Test
    @DisplayName("4d. Register DuplicateKeyException on email race maps to 409 EMAIL_ALREADY_REGISTERED")
    void testRegisterDuplicateEmailRace() {
        CustomerRegisterRequest request = new CustomerRegisterRequest(
                "new_user",
                "Alice Smith",
                "+919876543210",
                "alice@example.com",
                "Secure@Pass123"
        );

        when(userRegistrationRepository.existsUsername("new_user")).thenReturn(false);
        when(userRegistrationRepository.existsPhone("+919876543210")).thenReturn(false);
        when(userRegistrationRepository.existsEmail("alice@example.com")).thenReturn(false);
        when(passwordEncoder.encode(anyString())).thenReturn(REAL_HASH);
        when(userRegistrationRepository.insertUser(any(), any())).thenThrow(
                new DuplicateKeyException("duplicate key value violates unique constraint \"uq_customer_profiles_email_lower\"")
        );

        assertThatThrownBy(() -> customerAuthService.register(request))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException apiEx = (ApiException) ex;
                    assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(apiEx.getCode()).isEqualTo("EMAIL_ALREADY_REGISTERED");
                });
    }

    @Test
    @DisplayName("4c. Register DuplicateKeyException on unknown constraint throws IllegalStateException without exposing details")
    void testRegisterUnknownConstraintThrowsIllegalStateException() {
        CustomerRegisterRequest request = new CustomerRegisterRequest(
                "new_user",
                "Alice Smith",
                "+919876543210",
                "alice@example.com",
                "Secure@Pass123"
        );

        when(userRegistrationRepository.existsUsername("new_user")).thenReturn(false);
        when(userRegistrationRepository.existsPhone("+919876543210")).thenReturn(false);
        when(passwordEncoder.encode(anyString())).thenReturn(REAL_HASH);
        when(userRegistrationRepository.insertUser(any(), any())).thenThrow(
                new DuplicateKeyException("duplicate key value violates unique constraint \"users_pkey\"")
        );

        assertThatThrownBy(() -> customerAuthService.register(request))
                .isInstanceOf(IllegalStateException.class)
                .satisfies(ex -> {
                    assertThat(ex.getMessage()).isEqualTo("Registration failed because of an unexpected database constraint");
                    assertThat(ex.getMessage()).doesNotContain("users_pkey");
                    assertThat(ex.getCause()).isNull();
                });
    }

    @Test
    @DisplayName("5. Successful customer login delegates to UserTokenService and returns tokens")
    void testSuccessfulLogin() {
        UserLoginRequest request = new UserLoginRequest("cust_user", "Secure@Pass123");
        LoginAccount account = new LoginAccount(
                101L,
                "cust_user",
                REAL_HASH,
                "CUSTOMER",
                "ACTIVE",
                "+919876543210",
                "Alice Smith",
                "alice@example.com",
                null
        );

        when(userAuthRepository.findLoginAccount("cust_user")).thenReturn(Optional.of(account));
        when(passwordEncoder.matches("Secure@Pass123", REAL_HASH)).thenReturn(true);

        UserSummaryResponse summary = new UserSummaryResponse(
                101L, "cust_user", "CUSTOMER", "Alice Smith", "+919876543210", "alice@example.com", null
        );
        UserAuthResponse tokenResponse = new UserAuthResponse("access.jwt", "refresh.raw", "Bearer", 900, summary);
        when(userTokenService.issueTokens(101L)).thenReturn(tokenResponse);

        UserAuthResponse response = customerAuthService.login(request);

        assertThat(response).isNotNull();
        assertThat(response.accessToken()).isEqualTo("access.jwt");
        assertThat(response.user().role()).isEqualTo("CUSTOMER");
        verify(userTokenService).issueTokens(101L);
    }

    @Test
    @DisplayName("6. Unknown username throws uniform 401 and executes dummy hash comparison")
    void testLoginUnknownUsername() {
        UserLoginRequest request = new UserLoginRequest("unknown_user", "Secure@Pass123");

        when(userAuthRepository.findLoginAccount("unknown_user")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> customerAuthService.login(request))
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
    @DisplayName("7. Wrong password throws uniform 401")
    void testLoginWrongPassword() {
        UserLoginRequest request = new UserLoginRequest("cust_user", "Wrong@Pass123");
        LoginAccount account = new LoginAccount(
                101L, "cust_user", REAL_HASH, "CUSTOMER", "ACTIVE", "+919876543210", "Alice Smith", "alice@example.com", null
        );

        when(userAuthRepository.findLoginAccount("cust_user")).thenReturn(Optional.of(account));
        when(passwordEncoder.matches("Wrong@Pass123", REAL_HASH)).thenReturn(false);

        assertThatThrownBy(() -> customerAuthService.login(request))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException apiEx = (ApiException) ex;
                    assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
                    assertThat(apiEx.getCode()).isEqualTo("AUTHENTICATION_FAILED");
                    assertThat(apiEx.getMessage()).isEqualTo("Invalid username or password");
                });

        verify(userTokenService, never()).issueTokens(any());
    }

    @Test
    @DisplayName("8. Non-customer role (e.g. HELPER) on customer login endpoint throws uniform 401 with dummy comparison")
    void testLoginWrongRoleUniform401() {
        UserLoginRequest request = new UserLoginRequest("helper_user", "Secure@Pass123");
        LoginAccount account = new LoginAccount(
                102L, "helper_user", REAL_HASH, "HELPER", "ACTIVE", "+919876543210", "Bob Helper", null, "APPROVED"
        );

        when(userAuthRepository.findLoginAccount("helper_user")).thenReturn(Optional.of(account));

        assertThatThrownBy(() -> customerAuthService.login(request))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException apiEx = (ApiException) ex;
                    assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
                    assertThat(apiEx.getCode()).isEqualTo("AUTHENTICATION_FAILED");
                });

        verify(passwordEncoder).matches(eq("Secure@Pass123"), eq(DUMMY_HASH));
        verify(passwordEncoder, never()).matches(eq("Secure@Pass123"), eq(REAL_HASH));
    }

    @Test
    @DisplayName("9. Password over 72 bytes throws uniform 401 without querying database or real hash")
    void testLoginPasswordOver72Bytes() {
        String longPassword = "A".repeat(73);
        UserLoginRequest request = new UserLoginRequest("cust_user", longPassword);

        assertThatThrownBy(() -> customerAuthService.login(request))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException apiEx = (ApiException) ex;
                    assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
                    assertThat(apiEx.getCode()).isEqualTo("AUTHENTICATION_FAILED");
                });

        verify(passwordEncoder).matches(eq("dummy"), eq(DUMMY_HASH));
        verify(userAuthRepository, never()).findLoginAccount(any());
    }

    @Test
    @DisplayName("10. Inactive customer account (SUSPENDED or DEACTIVATED) throws 403 ACCOUNT_NOT_ACTIVE")
    void testLoginInactiveAccountThrows403() {
        UserLoginRequest request = new UserLoginRequest("cust_user", "Secure@Pass123");
        LoginAccount account = new LoginAccount(
                101L, "cust_user", REAL_HASH, "CUSTOMER", "SUSPENDED", "+919876543210", "Alice Smith", "alice@example.com", null
        );

        when(userAuthRepository.findLoginAccount("cust_user")).thenReturn(Optional.of(account));
        when(passwordEncoder.matches("Secure@Pass123", REAL_HASH)).thenReturn(true);

        assertThatThrownBy(() -> customerAuthService.login(request))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException apiEx = (ApiException) ex;
                    assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(apiEx.getCode()).isEqualTo("ACCOUNT_NOT_ACTIVE");
                });

        verify(userTokenService, never()).issueTokens(any());
    }
}
