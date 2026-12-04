package com.dosth.backend.helpers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.dosth.backend.Controller.AdminHelperController;
import com.dosth.backend.entity.User;
import com.dosth.backend.entity.UserRole;
import com.dosth.backend.entity.UserStatus;
import com.dosth.backend.repository.HelperManagementRepository;
import com.dosth.backend.repository.UserRepository;
import com.dosth.backend.service.HelperDirectoryService;
import com.dosth.backend.service.HelperManagementService;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;

/** Boundary checks supplement the separate real-JWT/database integration suite. */
@ExtendWith(MockitoExtension.class)
class AdminHelperCurrentAccountAuthorizationTest {
    @Mock private HelperManagementRepository helpers;
    @Mock private HelperDirectoryService directory;
    @Mock private UserRepository users;
    @InjectMocks private HelperManagementService management;

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "test-user", "0", "-1", "9223372036854775808"})
    void invalidIdentityIsDeniedBeforeDirectoryOrAccountLookup(String subject) {
        assertDenied(() -> management.requireActiveAdmin(subject));
        verifyNoInteractions(users, directory, helpers);
    }

    @Test
    void missingDatabaseAccountIsDenied() {
        when(users.findById(42L)).thenReturn(Optional.empty());
        assertDenied(() -> management.requireActiveAdmin("42"));
        verifyNoInteractions(directory, helpers);
    }

    @Test
    void onlyCurrentActiveAdminIsAccepted() {
        User account = mock(User.class);
        when(users.findById(42L)).thenReturn(Optional.of(account));
        when(account.getRole()).thenReturn(UserRole.ADMIN);
        when(account.getStatus()).thenReturn(UserStatus.ACTIVE);
        assertThat(management.requireActiveAdmin("42")).isEqualTo(42L);
        when(account.getStatus()).thenReturn(UserStatus.SUSPENDED, UserStatus.DEACTIVATED);
        assertDenied(() -> management.requireActiveAdmin("42"));
        assertDenied(() -> management.requireActiveAdmin("42"));
        when(account.getRole()).thenReturn(UserRole.CUSTOMER, UserRole.HELPER);
        assertDenied(() -> management.requireActiveAdmin("42"));
        assertDenied(() -> management.requireActiveAdmin("42"));
        verifyNoInteractions(directory, helpers);
    }

    @Test
    void deniedAdministratorCannotTriggerDirectoryLookupOrHelperIdParsing() {
        var controller = new AdminHelperController(directory, management);
        Jwt jwt = Jwt.withTokenValue("synthetic-unit-token").header("alg", "HS256").subject("42").build();
        when(users.findById(42L)).thenReturn(Optional.empty());
        assertDenied(() -> controller.listHelpers(jwt));
        assertDenied(() -> controller.getHelper("not-a-number", jwt));
        assertDenied(() -> controller.listHelpers(null));
        assertDenied(() -> controller.getHelper("42", null));
        verifyNoInteractions(directory, helpers);
    }

    private void assertDenied(org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOfSatisfying(ResponseStatusException.class, failure -> {
            assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(failure.getReason()).isEqualTo("Admin account is unavailable");
        });
    }
}
