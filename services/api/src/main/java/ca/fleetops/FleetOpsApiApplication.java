package ca.fleetops;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * FleetOps API: one modular monolith (ADR-001). Business modules live in their own packages under
 * {@code ca.fleetops} ({@code platform}, {@code shared}, and later {@code dispatch}, {@code billing} …).
 */
@SpringBootApplication
public class FleetOpsApiApplication {

    public static void main(String[] args) {
        SpringApplication.run(FleetOpsApiApplication.class, args);
    }
}
