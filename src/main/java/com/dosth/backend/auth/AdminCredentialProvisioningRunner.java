package com.dosth.backend.auth;

import com.dosth.backend.service.AdminCredentialProvisioningService;
import java.io.Console;
import java.util.Arrays;
import java.util.function.Consumer;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

/**
 * Command-line runner for secure one-time Admin credential provisioning.
 *
 * <p>Activated strictly when {@code admin.provision.enabled=true} is passed as a startup argument.
 * Requires an interactive {@link Console} and must be executed in a non-web application context
 * ({@code --spring.main.web-application-type=none}).</p>
 */
@Component
@ConditionalOnProperty(name = "admin.provision.enabled", havingValue = "true")
public class AdminCredentialProvisioningRunner implements CommandLineRunner {

    private final AdminCredentialProvisioningService provisioningService;
    private final ApplicationArguments applicationArguments;
    private final ConfigurableApplicationContext applicationContext;

    @Autowired(required = false)
    private WebServerApplicationContext webServerContext;

    private Consumer<Integer> exitHandler = System::exit;

    public AdminCredentialProvisioningRunner(
            AdminCredentialProvisioningService provisioningService,
            ApplicationArguments applicationArguments,
            ConfigurableApplicationContext applicationContext
    ) {
        this.provisioningService = provisioningService;
        this.applicationArguments = applicationArguments;
        this.applicationContext = applicationContext;
    }

    public void setExitHandler(Consumer<Integer> exitHandler) {
        this.exitHandler = exitHandler;
    }

    @Override
    public void run(String... args) {
        // Enforce non-web application context
        if (webServerContext != null && webServerContext.getWebServer() != null) {
            System.err.println("ERROR: Admin credential provisioning must be executed in a non-web application context.");
            System.err.println("Please run with --spring.main.web-application-type=none");
            shutdown(1);
            return;
        }

        Console console = getConsole();
        if (console == null) {
            System.err.println("ERROR: Secure provisioning requires an interactive system console (System.console() returned null).");
            System.err.println("Execution aborted. Plaintext passwords will not be accepted through standard input fallbacks or arguments.");
            shutdown(1);
            return;
        }

        Long userId = resolveUserId(console);
        if (userId == null) {
            System.err.println("ERROR: A valid numeric User ID is required.");
            shutdown(1);
            return;
        }

        String rawUsername = console.readLine("Enter Admin username: ");
        if (rawUsername == null || rawUsername.isBlank()) {
            System.err.println("ERROR: Username cannot be blank.");
            shutdown(1);
            return;
        }

        int exitCode = 1;
        char[] password = null;
        char[] confirmPassword = null;

        try {
            password = console.readPassword("Enter initial Admin password: ");
            if (password == null || password.length == 0) {
                throw new IllegalArgumentException("Password cannot be blank.");
            }

            confirmPassword = console.readPassword("Confirm initial Admin password: ");
            if (!Arrays.equals(password, confirmPassword)) {
                throw new IllegalArgumentException("Password confirmation does not match.");
            }

            provisioningService.provision(userId, rawUsername, password);

            System.out.println("SUCCESS: Admin credential provisioned successfully for User ID " + userId + ".");
            exitCode = 0;

        } catch (IllegalArgumentException | IllegalStateException ex) {
            // Print safe domain/validation error without leaking internal details
            System.err.println("ERROR: Provisioning failed: " + ex.getMessage());
            exitCode = 1;
        } catch (DataIntegrityViolationException ex) {
            // Print safe generic message without leaking SQL, table, or constraint names
            System.err.println("ERROR: Provisioning failed due to a database uniqueness conflict. Existing credentials were not modified.");
            exitCode = 1;
        } catch (Exception ex) {
            // Print safe generic message for any unexpected failure
            System.err.println("ERROR: Provisioning failed due to an unexpected system error. Existing credentials were not modified.");
            exitCode = 1;
        } finally {
            // Guaranteed cleanup of password arrays prior to any exit or shutdown handling
            if (password != null) {
                Arrays.fill(password, '\0');
            }
            if (confirmPassword != null) {
                Arrays.fill(confirmPassword, '\0');
            }
        }

        shutdown(exitCode);
    }

    protected Console getConsole() {
        return System.console();
    }

    private void shutdown(int exitCode) {
        if (applicationContext != null && applicationContext.isActive()) {
            SpringApplication.exit(applicationContext, () -> exitCode);
        }
        exitHandler.accept(exitCode);
    }

    private Long resolveUserId(Console console) {
        if (applicationArguments.containsOption("user-id")) {
            var values = applicationArguments.getOptionValues("user-id");
            if (values != null && !values.isEmpty()) {
                try {
                    return Long.valueOf(values.get(0).trim());
                } catch (NumberFormatException e) {
                    return null;
                }
            }
        }

        String input = console.readLine("Enter target Admin User ID: ");
        if (input == null || input.isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(input.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
