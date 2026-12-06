package ca.fleetops.platform.authorization;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Required on every FleetOps endpoint (ID-4, deny by default). The API refuses to start if an endpoint has
 * none ({@link AccessInventory}); {@link AccessInterceptor} applies it before the controller runs; the
 * service re-checks the caller's current permissions inside the transaction that writes.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Access {

    AccessLevel value();

    /** Exactly one permission when {@link #value()} is {@link AccessLevel#PERMISSION}; otherwise none. */
    Permission[] permission() default {};
}
