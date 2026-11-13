package com.dosth.backend.auth;

import com.dosth.backend.service.AdminCredentialProvisioningService;
import java.io.ByteArrayOutputStream;
import java.io.Console;
import java.io.PrintStream;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.mockito.MockitoAnnotations;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.boot.web.server.WebServer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;

class AdminCredentialProvisioningRunnerTest {

    @Mock
    private AdminCredentialProvisioningService provisioningService;

    @Mock
    private ApplicationArguments applicationArguments;

    @Mock
    private ConfigurableApplicationContext applicationContext;

    private AdminCredentialProvisioningRunner runner;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);

        when(applicationArguments.containsOption("user-id")).thenReturn(true);
        when(applicationArguments.getOptionValues("user-id")).thenReturn(List.of("10001"));
        when(applicationContext.isActive()).thenReturn(true);

        runner = new AdminCredentialProvisioningRunner(
                provisioningService,
                applicationArguments,
                applicationContext
        );
    }

    @Test
    @DisplayName("1. Runner exits with code 1 if WebServerApplicationContext is running (rejects web context)")
    void testRunnerRejectsWebContext() {
        WebServerApplicationContext webContext = mock(WebServerApplicationContext.class);
        when(webContext.getWebServer()).thenReturn(mock(WebServer.class));

        ReflectionTestUtils.setField(runner, "webServerContext", webContext);

        AtomicInteger exitCode = new AtomicInteger(-1);
        runner.setExitHandler(exitCode::set);

        runner.run();

        assertThat(exitCode.get()).isEqualTo(1);
        verify(applicationContext).close();
        verify(provisioningService, never()).provision(any(), any(), any());
    }

    @Test
    @DisplayName("2. Runner exits safely with code 1 if System.console() is null without requesting password")
    void testRunnerRejectsWhenConsoleIsNull() {
        AdminCredentialProvisioningRunner runnerWithNullConsole = new AdminCredentialProvisioningRunner(
                provisioningService,
                applicationArguments,
                applicationContext
        ) {
            @Override
            protected Console getConsole() {
                return null;
            }
        };

        AtomicInteger exitCode = new AtomicInteger(-1);
        runnerWithNullConsole.setExitHandler(exitCode::set);

        runnerWithNullConsole.run();

        assertThat(exitCode.get()).isEqualTo(1);
        verify(applicationContext).close();
        verify(provisioningService, never()).provision(any(), any(), any());
    }

    @Test
    @DisplayName("3. Runner wipes password arrays before exit handling and exits with code 1 on mismatch")
    void testRunnerPasswordConfirmationMismatchWipesArrays() {
        Console mockConsole = mock(Console.class);
        when(mockConsole.readLine("Enter Admin username: ")).thenReturn("super_admin");

        char[] password = "Password123!".toCharArray();
        char[] mismatchedConfirm = "DifferentPassword123!".toCharArray();

        when(mockConsole.readPassword("Enter initial Admin password: ")).thenReturn(password);
        when(mockConsole.readPassword("Confirm initial Admin password: ")).thenReturn(mismatchedConfirm);

        ByteArrayOutputStream errContent = new ByteArrayOutputStream();
        PrintStream originalErr = System.err;
        System.setErr(new PrintStream(errContent));

        AtomicInteger exitCode = new AtomicInteger(-1);

        try {
            AdminCredentialProvisioningRunner runnerWithConsole = new AdminCredentialProvisioningRunner(
                    provisioningService,
                    applicationArguments,
                    applicationContext
            ) {
                @Override
                protected Console getConsole() {
                    return mockConsole;
                }
            };

            // Assert every character is '\0' inside the exit handler itself
            runnerWithConsole.setExitHandler(code -> {
                exitCode.set(code);
                for (char c : password) {
                    assertThat(c).isEqualTo('\0');
                }
                for (char c : mismatchedConfirm) {
                    assertThat(c).isEqualTo('\0');
                }
            });

            runnerWithConsole.run();

            assertThat(exitCode.get()).isEqualTo(1);
            assertThat(errContent.toString()).contains("Password confirmation does not match");
            verify(provisioningService, never()).provision(any(), any(), any());
            verify(applicationContext).close();

            // Also assert after runner returns
            for (char c : password) {
                assertThat(c).isEqualTo('\0');
            }
            for (char c : mismatchedConfirm) {
                assertThat(c).isEqualTo('\0');
            }
        } finally {
            System.setErr(originalErr);
        }
    }

    @Test
    @DisplayName("4. Database uniqueness constraint violation prints generic error and wipes passwords before exit")
    void testRunnerDatabaseConstraintViolationPrintsGenericError() {
        Console mockConsole = mock(Console.class);
        when(mockConsole.readLine("Enter Admin username: ")).thenReturn("super_admin");

        char[] password = "Password123!".toCharArray();
        char[] confirm = "Password123!".toCharArray();

        when(mockConsole.readPassword("Enter initial Admin password: ")).thenReturn(password);
        when(mockConsole.readPassword("Confirm initial Admin password: ")).thenReturn(confirm);

        when(provisioningService.provision(eq(10001L), eq("super_admin"), any(char[].class)))
                .thenThrow(new DataIntegrityViolationException("Table constraint unique key violation raw SQL"));

        ByteArrayOutputStream errContent = new ByteArrayOutputStream();
        PrintStream originalErr = System.err;
        System.setErr(new PrintStream(errContent));

        AtomicInteger exitCode = new AtomicInteger(-1);

        try {
            AdminCredentialProvisioningRunner runnerWithConsole = new AdminCredentialProvisioningRunner(
                    provisioningService,
                    applicationArguments,
                    applicationContext
            ) {
                @Override
                protected Console getConsole() {
                    return mockConsole;
                }
            };

            // Assert every character is '\0' inside the exit handler itself
            runnerWithConsole.setExitHandler(code -> {
                exitCode.set(code);
                for (char c : password) {
                    assertThat(c).isEqualTo('\0');
                }
                for (char c : confirm) {
                    assertThat(c).isEqualTo('\0');
                }
            });

            runnerWithConsole.run();

            assertThat(exitCode.get()).isEqualTo(1);
            // Verify raw exception details (SQL, constraint names) are NOT printed
            assertThat(errContent.toString()).doesNotContain("Table constraint");
            assertThat(errContent.toString()).doesNotContain("raw SQL");
            assertThat(errContent.toString()).contains("database uniqueness conflict. Existing credentials were not modified.");
            verify(applicationContext).close();

            // Also assert after runner returns
            for (char c : password) {
                assertThat(c).isEqualTo('\0');
            }
            for (char c : confirm) {
                assertThat(c).isEqualTo('\0');
            }
        } finally {
            System.setErr(originalErr);
        }
    }

    @Test
    @DisplayName("5. Successful provisioning exits with code 0 and wipes passwords before exit")
    void testRunnerSuccessfulExecutionWipesPasswordArrays() {
        Console mockConsole = mock(Console.class);
        when(mockConsole.readLine("Enter Admin username: ")).thenReturn("super_admin");

        char[] password = "Password123!".toCharArray();
        char[] confirm = "Password123!".toCharArray();

        when(mockConsole.readPassword("Enter initial Admin password: ")).thenReturn(password);
        when(mockConsole.readPassword("Confirm initial Admin password: ")).thenReturn(confirm);

        ByteArrayOutputStream outContent = new ByteArrayOutputStream();
        PrintStream originalOut = System.out;
        System.setOut(new PrintStream(outContent));

        AtomicInteger exitCode = new AtomicInteger(-1);

        try {
            AdminCredentialProvisioningRunner runnerWithConsole = new AdminCredentialProvisioningRunner(
                    provisioningService,
                    applicationArguments,
                    applicationContext
            ) {
                @Override
                protected Console getConsole() {
                    return mockConsole;
                }
            };

            // Assert every character is '\0' inside the exit handler itself
            runnerWithConsole.setExitHandler(code -> {
                exitCode.set(code);
                for (char c : password) {
                    assertThat(c).isEqualTo('\0');
                }
                for (char c : confirm) {
                    assertThat(c).isEqualTo('\0');
                }
            });

            runnerWithConsole.run();

            assertThat(exitCode.get()).isEqualTo(0);
            assertThat(outContent.toString()).contains("SUCCESS: Admin credential provisioned successfully for User ID 10001.");
            verify(provisioningService).provision(eq(10001L), eq("super_admin"), any(char[].class));
            verify(applicationContext).close();

            // Also assert after runner returns
            for (char c : password) {
                assertThat(c).isEqualTo('\0');
            }
            for (char c : confirm) {
                assertThat(c).isEqualTo('\0');
            }
        } finally {
            System.setOut(originalOut);
        }
    }

    @Test
    @DisplayName("6. Unexpected service exception prints generic system error and wipes password arrays before exit")
    void testRunnerUnexpectedServiceExceptionPrintsGenericErrorAndWipesPasswordsBeforeExit() {
        Console mockConsole = mock(Console.class);
        when(mockConsole.readLine("Enter Admin username: ")).thenReturn("super_admin");

        char[] password = "Password123!".toCharArray();
        char[] confirm = "Password123!".toCharArray();

        when(mockConsole.readPassword("Enter initial Admin password: ")).thenReturn(password);
        when(mockConsole.readPassword("Confirm initial Admin password: ")).thenReturn(confirm);

        String secretInternalDetail = "Internal DB cluster at 10.0.0.5:5432 timed out with credentials leaked_hash_xyz";
        when(provisioningService.provision(eq(10001L), eq("super_admin"), any(char[].class)))
                .thenThrow(new RuntimeException(secretInternalDetail));

        ByteArrayOutputStream errContent = new ByteArrayOutputStream();
        PrintStream originalErr = System.err;
        System.setErr(new PrintStream(errContent));

        AtomicInteger exitCode = new AtomicInteger(-1);

        try {
            AdminCredentialProvisioningRunner runnerWithConsole = new AdminCredentialProvisioningRunner(
                    provisioningService,
                    applicationArguments,
                    applicationContext
            ) {
                @Override
                protected Console getConsole() {
                    return mockConsole;
                }
            };

            // Assert every character is '\0' inside the exit handler itself
            runnerWithConsole.setExitHandler(code -> {
                exitCode.set(code);
                for (char c : password) {
                    assertThat(c).isEqualTo('\0');
                }
                for (char c : confirm) {
                    assertThat(c).isEqualTo('\0');
                }
            });

            runnerWithConsole.run();

            assertThat(exitCode.get()).isEqualTo(1);
            assertThat(errContent.toString()).contains("ERROR: Provisioning failed due to an unexpected system error. Existing credentials were not modified.");
            // Verify no sensitive details, exception message, stack trace, password, or hash is printed
            assertThat(errContent.toString()).doesNotContain("Internal DB cluster");
            assertThat(errContent.toString()).doesNotContain("10.0.0.5");
            assertThat(errContent.toString()).doesNotContain("leaked_hash_xyz");
            assertThat(errContent.toString()).doesNotContain("RuntimeException");
            assertThat(errContent.toString()).doesNotContain("Password123!");

            verify(applicationContext).close();

            // Also assert after runner returns
            for (char c : password) {
                assertThat(c).isEqualTo('\0');
            }
            for (char c : confirm) {
                assertThat(c).isEqualTo('\0');
            }
        } finally {
            System.setErr(originalErr);
        }
    }

    @Test
    @DisplayName("7. Runner bean is not registered in ApplicationContext when admin.provision.enabled is absent or false")
    void testRunnerBeanConditionalOnProperty() {
        ApplicationContextRunner contextRunner = new ApplicationContextRunner()
                .withUserConfiguration(AdminCredentialProvisioningRunner.class)
                .withBean(AdminCredentialProvisioningService.class, () -> provisioningService)
                .withBean(ApplicationArguments.class, () -> applicationArguments)
                .withBean(ConfigurableApplicationContext.class, () -> applicationContext);

        // When absent
        contextRunner.run(context -> {
            assertThat(context).doesNotHaveBean(AdminCredentialProvisioningRunner.class);
        });

        // When false
        contextRunner.withPropertyValues("admin.provision.enabled=false").run(context -> {
            assertThat(context).doesNotHaveBean(AdminCredentialProvisioningRunner.class);
        });

        // When true
        contextRunner.withPropertyValues("admin.provision.enabled=true").run(context -> {
            assertThat(context).hasSingleBean(AdminCredentialProvisioningRunner.class);
        });
    }
}
