package ca.fleetops.billing.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import ca.fleetops.billing.application.BillingProblem;
import ca.fleetops.billing.application.ChargeService;
import ca.fleetops.platform.authorization.Access;
import ca.fleetops.platform.authorization.AccessLevel;
import ca.fleetops.platform.authorization.Permission;
import ca.fleetops.shared.idempotency.IdempotentCommands;

/** WF-04 A3a (#122): charge lines on a load, their decisions, and the sole-approver exception. */
@RestController
public class ChargeController {

    /**
     * A charge as entered. {@code quantity} and {@code unitAmount} are exact decimals (JSON numbers or strings such as
     * "187.50"). {@code version} is required to change a proposed charge.
     */
    public record ChargeRequest(String type, String description, UUID stopId, Instant periodStart, Instant periodEnd, BigDecimal quantity,
            BigDecimal unitAmount, String currency, Boolean taxable, String externalReference, String evidenceNote, UUID revisesChargeId,
            Boolean confirmDuplicate, String duplicateReason, Integer version) {

        ChargeService.Draft draft() {
            return new ChargeService.Draft(type, description, stopId, periodStart, periodEnd, quantity, unitAmount, currency, taxable,
                    externalReference, evidenceNote, revisesChargeId, Boolean.TRUE.equals(confirmDuplicate), duplicateReason);
        }
    }

    /** A decision on a charge: the version it was read at, plus a reason where one is needed. */
    public record DecisionRequest(Integer version, String reason, String explanation, String selfApprovalReason) {
    }

    public record PolicyRequest(Boolean selfApprovalEnabled, String reason, Integer version) {
    }

    private final ChargeService charges;
    private final IdempotentCommands commands;

    public ChargeController(ChargeService charges, IdempotentCommands commands) {
        this.charges = charges;
        this.commands = commands;
    }

    @GetMapping("/api/v1/loads/{id}/charges")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.CHARGES_PROPOSE)
    public ChargeService.LoadCharges list(@PathVariable("id") UUID loadId) {
        return charges.list(loadId);
    }

    /** Proposes a charge. Idempotent; a possible duplicate answers 409 with the matches unless confirmed with a reason. */
    @PostMapping("/api/v1/loads/{id}/charges")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.CHARGES_PROPOSE)
    public ResponseEntity<String> propose(@PathVariable("id") UUID loadId, @RequestBody ChargeRequest request,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String idempotencyKey) {
        ChargeService.Draft draft = request.draft();
        return commands.run("charge.propose", idempotencyKey, request, Map.of("id", loadId.toString()), HttpStatus.CREATED,
                charges::requireMayPropose, () -> charges.propose(loadId, draft));
    }

    @GetMapping("/api/v1/charges/{id}")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.CHARGES_PROPOSE)
    public ChargeService.ChargeDetail get(@PathVariable("id") UUID chargeId) {
        return charges.get(chargeId);
    }

    /** Changes a proposed charge. Needs {@code version}. Idempotent. */
    @PutMapping("/api/v1/charges/{id}")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.CHARGES_PROPOSE)
    public ResponseEntity<String> update(@PathVariable("id") UUID chargeId, @RequestBody ChargeRequest request,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String idempotencyKey) {
        int version = version(request.version());
        ChargeService.Draft draft = request.draft();
        return commands.run("charge.update", idempotencyKey, request, Map.of("id", chargeId.toString()), HttpStatus.OK,
                charges::requireMayPropose, () -> charges.update(chargeId, draft, version));
    }

    @PostMapping("/api/v1/charges/{id}/approve")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.CHARGES_APPROVE)
    public ResponseEntity<String> approve(@PathVariable("id") UUID chargeId, @RequestBody DecisionRequest request,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String idempotencyKey) {
        int version = version(request.version());
        return commands.run("charge.approve", idempotencyKey, request, Map.of("id", chargeId.toString()), HttpStatus.OK,
                charges::requireMayApprove, () -> charges.approve(chargeId, version, request.selfApprovalReason()));
    }

    @PostMapping("/api/v1/charges/{id}/reject")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.CHARGES_APPROVE)
    public ResponseEntity<String> reject(@PathVariable("id") UUID chargeId, @RequestBody DecisionRequest request,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String idempotencyKey) {
        int version = version(request.version());
        return commands.run("charge.reject", idempotencyKey, request, Map.of("id", chargeId.toString()), HttpStatus.OK,
                charges::requireMayApprove, () -> charges.reject(chargeId, version, request.reason(), request.explanation()));
    }

    @PostMapping("/api/v1/charges/{id}/void")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.CHARGES_APPROVE)
    public ResponseEntity<String> voidCharge(@PathVariable("id") UUID chargeId, @RequestBody DecisionRequest request,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String idempotencyKey) {
        int version = version(request.version());
        return commands.run("charge.void", idempotencyKey, request, Map.of("id", chargeId.toString()), HttpStatus.OK,
                charges::requireMayApprove, () -> charges.voidCharge(chargeId, version, request.reason(), request.explanation()));
    }

    @GetMapping("/api/v1/billing/policy")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.CHARGES_APPROVE)
    public ChargeService.Policy policy() {
        return charges.policy();
    }

    /** Turns the sole-approver exception on (with a reason) or off. Owner only. Idempotent. */
    @PutMapping("/api/v1/billing/policy")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.BILLING_POLICY)
    public ResponseEntity<String> setPolicy(@RequestBody PolicyRequest request,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String idempotencyKey) {
        int version = version(request.version());
        boolean enabled = Boolean.TRUE.equals(request.selfApprovalEnabled());
        return commands.run("billing.policy", idempotencyKey, request, Map.of(), HttpStatus.OK, charges::requireMaySetPolicy,
                () -> charges.setPolicy(enabled, request.reason(), version));
    }

    private static int version(Integer version) {
        if (version == null) {
            throw new BillingProblem(BillingProblem.Kind.VERSION_REQUIRED);
        }
        return version;
    }
}
