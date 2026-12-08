package com.dosth.backend.security;

import com.dosth.backend.config.*;
import com.dosth.backend.Controller.CustomerHelperDiscoveryController;
import com.dosth.backend.common.exception.GlobalExceptionHandler;
import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.HelperWorkflowDtos.Event;
import org.assertj.core.api.ThrowingConsumer;
import com.dosth.backend.service.*;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.security.oauth2.resource.servlet.OAuth2ResourceServerAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.autoconfigure.websocket.servlet.WebSocketServletAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.web.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Real loopback HTTP/WebSocket server and JWT validation, with no database or broker configuration. */
class HelperWebSocketHandshakeTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner(
            AnnotationConfigServletWebServerApplicationContext::new)
            .withConfiguration(AutoConfigurations.of(PropertyPlaceholderAutoConfiguration.class, ServletWebServerFactoryAutoConfiguration.class,
                    DispatcherServletAutoConfiguration.class, WebMvcAutoConfiguration.class,
                    WebSocketServletAutoConfiguration.class, JacksonAutoConfiguration.class,
                    HttpMessageConvertersAutoConfiguration.class, SecurityAutoConfiguration.class,
                    OAuth2ResourceServerAutoConfiguration.class))
            .withUserConfiguration(SecurityConfig.class, HelperMobileConfiguration.class,
                    HelperWorkflowConfiguration.class, HelperRealtimeConfiguration.class,
                    HelperRealtimeHandler.class, HelperRequestTraceFilter.class,
                    HelperApiSecurity.class, JwtConfig.class, CustomerHelperDiscoveryController.class,
                    GlobalExceptionHandler.class)
            .withPropertyValues("server.address=127.0.0.1", "server.port=0",
                    "jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                    "jwt.issuer=dosth-backend", "jwt.audience=dosth-admin", "jwt.app-audience=dosth-app",
                    "helper.workflows.enabled=true", "helper.realtime.enabled=true",
                    "helper.workflows.policy-approved=true", "helper.workflows.radius-meters=5000",
                    "helper.workflows.batch-size=10", "helper.workflows.max-attempts=3",
                    "helper.workflows.radius-expansion=2", "helper.workflows.offer-timeout=60s",
                    "helper.workflows.travel-buffer=15m", "helper.workflows.scheduled-lead-time=24h",
                    "helper.workflows.overtime-timeout=5m",
                    "dosth.cors.allowed-origins=https://frontend.example.test")
            .withBean(HelperEarningsAccess.class, () -> mock(HelperEarningsAccess.class))
            .withBean(CustomerHelperDiscoveryService.class, () -> mock(CustomerHelperDiscoveryService.class))
            .withBean(HelperMobileActor.class, () -> {
                var actors = mock(HelperMobileActor.class);
                when(actors.requireOperationalHelper(any(), eq(false))).thenReturn(42L);
                return actors;
            })
            .withBean(HelperNotificationAudience.class, () -> {
                var audience = mock(HelperNotificationAudience.class);
                when(audience.allowed(eq(42L), eq(100L), anyString())).thenReturn(true);
                return audience;
            })
            .withBean(JdbcTemplate.class, () -> {
                var jdbc = mock(JdbcTemplate.class);
                when(jdbc.queryForObject(anyString(), eq(Boolean.class))).thenReturn(true);
                return jdbc;
            });

    @Test
    void authenticatedNativeWebSocketCanUpgradeAndReceiveOwnedEvent() {
        withServer(server -> {
            var listener = new Listener();
            try (var client = HttpClient.newHttpClient()) {
                var socket = connect(client, server, token(server, "HELPER", false), null, "", listener);
                try {
                    var handler = server.context().getBean(HelperRealtimeHandler.class);
                    handler.deliver(new Event(1, 84, 100, "booking.assigned", Instant.now()));
                    assertThat(listener.messages.poll(200, TimeUnit.MILLISECONDS)).isNull();
                    handler.deliver(new Event(3, 42, 100, "booking.assigned", Instant.now()));
                    assertThat(listener.messages.poll(5, TimeUnit.SECONDS)).contains("booking.assigned").contains("\"event_id\":3");
                    verifyNoInteractions(server.context().getBean(CustomerHelperDiscoveryService.class));
                } finally { socket.abort(); }
            }
        });
    }

    @Test
    void sameOriginBrowserCanHandshakeWithoutRelaxingOriginPolicy() {
        withServer(server -> {
            try (var client = HttpClient.newHttpClient()) {
                var socket = connect(client, server, token(server, "HELPER", false),
                        "http://127.0.0.1:" + server.port(), "", new Listener());
                socket.abort();
            }
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"ANONYMOUS", "CUSTOMER", "ADMIN", "EXPIRED", "INVALID"})
    void unauthorizedClientsCannotHandshake(String kind) {
        withServer(server -> {
            String bearer = switch (kind) {
                case "ANONYMOUS" -> null;
                case "INVALID" -> "invalid.jwt";
                case "EXPIRED" -> token(server, "HELPER", true);
                default -> token(server, kind, false);
            };
            try (var client = HttpClient.newHttpClient()) {
                var response = rejected(client, server, bearer, null, "");
                assertThat(response.statusCode()).isEqualTo(List.of("CUSTOMER", "ADMIN").contains(kind) ? 403 : 401);
                verifyNoInteractions(server.context().getBean(HelperMobileActor.class));
            }
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://unapproved.example.test", "https://frontend.example.test"})
    void crossOriginWebSocketsStayForbiddenEvenForAnApprovedRestOrigin(String origin) {
        withServer(server -> {
            try (var client = HttpClient.newHttpClient()) {
                assertThat(rejected(client, server, token(server, "HELPER", false), origin, "").statusCode()).isEqualTo(403);
                verifyNoInteractions(server.context().getBean(HelperMobileActor.class));
            }
        });
    }

    @Test
    void handshakeInterceptorStillRejectsQueryStringCredentials() {
        withServer(server -> {
            try (var client = HttpClient.newHttpClient()) {
                assertThat(rejected(client, server, token(server, "HELPER", false), null,
                        "?access_token=synthetic").statusCode()).isNotEqualTo(101);
                verifyNoInteractions(server.context().getBean(HelperMobileActor.class));
            }
        });
    }

    @Test
    void clientCannotForgeRecipientEvents() {
        withServer(server -> {
            var listener = new Listener();
            try (var client = HttpClient.newHttpClient()) {
                var socket = connect(client, server, token(server, "HELPER", false), null, "", listener);
                try {
                    socket.sendText("{\"recipient_user_id\":84}", true).get(5, TimeUnit.SECONDS);
                    assertThat(listener.closed.get(5, TimeUnit.SECONDS)).isEqualTo(1008);
                    assertThat(listener.messages).isEmpty();
                } finally { socket.abort(); }
            }
        });
    }

    @Test
    void unownedBookingPayloadClosesConnectionWithoutDeliveringIt() {
        withServer(server -> {
            var listener = new Listener();
            try (var client = HttpClient.newHttpClient()) {
                var socket = connect(client, server, token(server, "HELPER", false), null, "", listener);
                try {
                    server.context().getBean(HelperRealtimeHandler.class).deliver(
                            new Event(1, 42, 999, "booking.assigned", Instant.now()));
                    assertThat(listener.closed.get(5, TimeUnit.SECONDS)).isEqualTo(1008);
                    assertThat(listener.messages).isEmpty();
                } finally { socket.abort(); }
            }
        });
    }

    @Test
    void staleAccountCannotReceiveSubsequentEvents() {
        withServer(server -> {
            var listener = new Listener();
            try (var client = HttpClient.newHttpClient()) {
                var socket = connect(client, server, token(server, "HELPER", false), null, "", listener);
                try {
                    when(server.context().getBean(HelperMobileActor.class).requireOperationalHelper(any(), eq(false)))
                            .thenThrow(new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Account is restricted"));
                    server.context().getBean(HelperRealtimeHandler.class).deliver(
                            new Event(1, 42, 100, "booking.assigned", Instant.now()));
                    // Preserve the existing handler's SERVER_ERROR close when the account lookup throws.
                    assertThat(listener.closed.get(5, TimeUnit.SECONDS)).isEqualTo(1011);
                    assertThat(listener.messages).isEmpty();
                } finally { socket.abort(); }
            }
        });
    }

    @Test
    void numericPublicHelperProfileStillUsesItsOriginalRestController() {
        withServer(server -> {
            try (var client = HttpClient.newHttpClient()) {
                var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/api/v1/helpers/42")).GET().build();
                assertThat(client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(200);
                verify(server.context().getBean(CustomerHelperDiscoveryService.class)).getHelperProfile(42L);
            }
        });
    }

    private void withServer(ThrowingConsumer<Server> assertions) {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            int port = ((ServletWebServerApplicationContext) context.getSourceApplicationContext()).getWebServer().getPort();
            assertions.accept(new Server(context, port));
        });
    }

    private record Server(ApplicationContext context, int port) {}

    private static WebSocket connect(HttpClient client, Server server, String bearer, String origin,
            String query, Listener listener) throws Exception {
        var builder = client.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(5));
        if (bearer != null) builder.header("Authorization", "Bearer " + bearer);
        if (origin != null) builder.header("Origin", origin);
        try {
            var socket = builder.buildAsync(URI.create("ws://127.0.0.1:" + server.port() + "/api/v1/helpers/events" + query), listener)
                    .get(10, TimeUnit.SECONDS);
            // The HTTP upgrade can finish before the server's onOpen callback registers the participant.
            socket.sendPing(ByteBuffer.wrap(new byte[]{1})).get(5, TimeUnit.SECONDS);
            listener.ready.get(5, TimeUnit.SECONDS);
            return socket;
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof WebSocketHandshakeException handshake) {
                var response = handshake.getResponse();
                throw new AssertionError("Handshake HTTP " + response.statusCode()
                        + "; headers=" + response.headers().map() + "; body=" + response.body(), failure);
            }
            throw failure;
        }
    }

    private static HttpResponse<?> rejected(HttpClient client, Server server, String bearer, String origin, String query) throws Exception {
        try {
            var socket = connect(client, server, bearer, origin, query, new Listener());
            socket.abort();
            throw new AssertionError("Unauthorized WebSocket unexpectedly connected");
        } catch (AssertionError failure) {
            if (failure.getCause() instanceof ExecutionException execution
                    && execution.getCause() instanceof WebSocketHandshakeException handshake) {
                return handshake.getResponse();
            }
            throw failure;
        }
    }

    private static String token(Server server, String role, boolean expired) {
        Instant now = Instant.now();
        return server.context().getBean(JwtEncoder.class).encode(JwtEncoderParameters.from(
                JwsHeader.with(MacAlgorithm.HS256).build(), JwtClaimsSet.builder()
                        .issuer("dosth-backend").audience(List.of("dosth-app")).subject("42")
                        .issuedAt(now.minusSeconds(300)).expiresAt(expired ? now.minusSeconds(120) : now.plusSeconds(300))
                        .claim("token_type", "access").claim("roles", List.of(role)).build())).getTokenValue();
    }

    private static class Listener implements WebSocket.Listener {
        final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        final CompletableFuture<Integer> closed = new CompletableFuture<>();
        final CompletableFuture<Void> ready = new CompletableFuture<>();
        private final StringBuilder buffer = new StringBuilder();
        public void onOpen(WebSocket socket) { socket.request(1); }
        public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
            buffer.append(data);
            if (last) { messages.add(buffer.toString()); buffer.setLength(0); }
            socket.request(1);
            return null;
        }
        public CompletionStage<?> onClose(WebSocket socket, int code, String reason) {
            closed.complete(code);
            return null;
        }
        public CompletionStage<?> onPong(WebSocket socket, ByteBuffer message) {
            ready.complete(null);
            socket.request(1);
            return null;
        }
    }
}
