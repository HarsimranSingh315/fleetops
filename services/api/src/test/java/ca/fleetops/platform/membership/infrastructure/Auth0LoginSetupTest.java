package ca.fleetops.platform.membership.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import ca.fleetops.platform.membership.application.MembershipProblem;

/**
 * ID-3b: the Auth0 Management API calls, against a small fake of the endpoints verified in step 0 (#17).
 * Synthetic addresses only.
 */
class Auth0LoginSetupTest {

    private HttpServer fake;
    private final AtomicInteger tokenRequests = new AtomicInteger();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final Map<String, String> bodies = new ConcurrentHashMap<>();
    private volatile String existingUsers = "[]";
    private volatile int ticketStatus = 201;
    private Auth0LoginSetup logins;

    @BeforeEach
    void start() throws IOException {
        fake = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        fake.createContext("/", this::answer);
        fake.start();
        IdentityAdminProperties settings = new IdentityAdminProperties("tenant.example.test",
                "http://127.0.0.1:" + fake.getAddress().getPort(), "m2m-client", "m2m-secret-test-only", "web-client", null);
        logins = new Auth0LoginSetup(settings, Clock.systemUTC());
    }

    @AfterEach
    void stop() {
        fake.stop(0);
    }

    @Test
    void PLT04_newEmailGetsALoginAndAOneHourSetPasswordLinkThatVerifiesTheEmail() {
        assertThat(logins.setPasswordLink("new@example.test")).contains("https://tenant.example.test/u/reset-verify?ticket=t1#");
        assertThat(requests).containsExactly("POST /oauth/token", "GET /api/v2/users-by-email", "POST /api/v2/users",
                "POST /api/v2/tickets/password-change");
        assertThat(bodies.get("/oauth/token")).contains("\"grant_type\":\"client_credentials\"")
                .contains("\"audience\":\"https://tenant.example.test/api/v2/\"");
        assertThat(bodies.get("/api/v2/users")).contains("\"email\":\"new@example.test\"")
                .contains("\"connection\":\"Username-Password-Authentication\"").contains("\"email_verified\":false");
        assertThat(bodies.get("/api/v2/tickets/password-change")).contains("\"user_id\":\"auth0|created\"")
                .contains("\"ttl_sec\":3600").contains("\"mark_email_as_verified\":true").contains("\"client_id\":\"web-client\"");
    }

    @Test
    void PLT04_anUnusedLoginFromAnEarlierAttemptGetsANewLinkInsteadOfASecondLogin() {
        existingUsers = "[{\"user_id\":\"auth0|earlier\",\"logins_count\":0,"
                + "\"identities\":[{\"connection\":\"Username-Password-Authentication\"}]}]";
        assertThat(logins.setPasswordLink("again@example.test")).isPresent();
        assertThat(requests).doesNotContain("POST /api/v2/users");
        assertThat(bodies.get("/api/v2/tickets/password-change")).contains("\"user_id\":\"auth0|earlier\"");
    }

    @Test
    void PLT04_anEmailThatAlreadySignsInGetsNoLink() {
        existingUsers = "[{\"user_id\":\"auth0|used\",\"logins_count\":3,"
                + "\"identities\":[{\"connection\":\"Username-Password-Authentication\"}]}]";
        assertThat(logins.setPasswordLink("used@example.test")).isEmpty();
        existingUsers = "[{\"user_id\":\"google-oauth2|1\",\"logins_count\":0,\"identities\":[{\"connection\":\"google-oauth2\"}]}]";
        assertThat(logins.setPasswordLink("social@example.test")).isEmpty();
        assertThat(requests).doesNotContain("POST /api/v2/users", "POST /api/v2/tickets/password-change");
    }

    @Test
    void PLT04_theManagementTokenIsReusedUntilItExpires() {
        logins.setPasswordLink("one@example.test");
        logins.setPasswordLink("two@example.test");
        assertThat(tokenRequests).hasValue(1);
    }

    @Test
    void PLT04_auth0FailuresAnswerUnavailable() {
        ticketStatus = 500;
        MembershipProblem problem = assertThrows(MembershipProblem.class, () -> logins.setPasswordLink("x@example.test"));
        assertThat(problem.kind()).isEqualTo(MembershipProblem.Kind.LOGIN_SETUP_UNAVAILABLE);
    }

    @Test
    void SEC09_theSecretIsNeverPrinted() {
        IdentityAdminProperties settings = new IdentityAdminProperties("t", null, "id", "m2m-secret-test-only", null, null);
        assertThat(settings.toString()).doesNotContain("m2m-secret-test-only");
    }

    private void answer(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        requests.add(exchange.getRequestMethod() + " " + path);
        bodies.put(path, new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        switch (path) {
            case "/oauth/token" -> {
                tokenRequests.incrementAndGet();
                send(exchange, 200, "{\"access_token\":\"mgmt-token\",\"expires_in\":86400,\"token_type\":\"Bearer\"}");
            }
            case "/api/v2/users-by-email" -> send(exchange, "Bearer mgmt-token".equals(auth) ? 200 : 401, existingUsers);
            case "/api/v2/users" -> send(exchange, 201, "{\"user_id\":\"auth0|created\"}");
            case "/api/v2/tickets/password-change" -> send(exchange, ticketStatus,
                    ticketStatus == 201 ? "{\"ticket\":\"https://tenant.example.test/u/reset-verify?ticket=t1#\"}" : "{}");
            default -> send(exchange, 404, "{}");
        }
    }

    private static void send(HttpExchange exchange, int status, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }
}
