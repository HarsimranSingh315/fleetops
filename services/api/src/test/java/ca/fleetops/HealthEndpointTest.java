package ca.fleetops;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import io.restassured.RestAssured;

/**
 * FND-03 acceptance: the API starts against a real PostgreSQL (Testcontainers) and reports healthy.
 * Requirement IDs for later tests follow the {@code <REQ>_<behaviour>} convention; this skeleton test
 * covers ADR-001/ADR-013 and has no SRS requirement of its own.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("dev")
class HealthEndpointTest {

    // Same major version locally (compose) and in tests; see ADR-003.
    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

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
        given()
            .when().get("/api/v1/does-not-exist")
            .then()
            .statusCode(404)
            .body(not(containsString("Exception")))
            .body(not(containsString("at ca.fleetops")));
    }
}
