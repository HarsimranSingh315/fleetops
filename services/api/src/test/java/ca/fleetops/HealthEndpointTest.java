package ca.fleetops;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

import ca.fleetops.testsupport.PostgresIntegrationTest;
import io.restassured.RestAssured;

/**
 * FND-03 acceptance: the API starts against a real PostgreSQL (Testcontainers) and reports healthy,
 * connected as the {@code fleetops_app} role since FND-07.
 * Requirement IDs for later tests follow the {@code <REQ>_<behaviour>} convention; this skeleton test
 * covers ADR-001/ADR-013 and has no SRS requirement of its own.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("dev")
class HealthEndpointTest extends PostgresIntegrationTest {

    @LocalServerPort
    int port;

    @BeforeEach
    void setUp() {
        RestAssured.port = port;
    }

    @Test
    void healthIsUpWithDatabase() {
        given()
            .when().get("/actuator/health")
            .then()
            .statusCode(200)
            .body("status", equalTo("UP"))
            .body("components.db.status", equalTo("UP"));
    }

    @Test
    void unknownPathReturnsProblemDetailsWithoutInternals() {
        // Since ID-1 every route is denied by default; without a token the answer is 401, not 404.
        given()
            .when().get("/api/v1/does-not-exist")
            .then()
            .statusCode(401)
            .contentType("application/problem+json")
            .body(not(containsString("Exception")))
            .body(not(containsString("at ca.fleetops")));
    }
}
