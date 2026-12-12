package ca.fleetops.billing.api;

import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import ca.fleetops.billing.application.ChargeService;
import ca.fleetops.billing.application.ChargeService.Action;
import ca.fleetops.billing.application.ChargeService.Decision;
import ca.fleetops.billing.application.ChargeService.Proposal;
import ca.fleetops.platform.authorization.Access;
import ca.fleetops.platform.authorization.AccessLevel;
import ca.fleetops.platform.authorization.Permission;
import ca.fleetops.shared.idempotency.IdempotentCommands;

@RestController
public class ChargeController {
    private final ChargeService charges;
    private final IdempotentCommands commands;

    public ChargeController(ChargeService charges, IdempotentCommands commands) {
        this.charges = charges;
        this.commands = commands;
    }

    @PostMapping("/api/v1/loads/{id}/charges")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.CHARGES_PROPOSE)
    public ResponseEntity<String> propose(@PathVariable("id") UUID load,
            @RequestBody Proposal request,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String key) {
        return commands.run("charge.propose", key, request,
                Map.of("id", load.toString()), HttpStatus.CREATED,
                () -> charges.require(Permission.CHARGES_PROPOSE),
                () -> charges.propose(load, null, request));
    }

    @PutMapping("/api/v1/loads/{id}/charges/{chargeId}")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.CHARGES_PROPOSE)
    public ResponseEntity<String> update(@PathVariable("id") UUID load, @PathVariable("chargeId") UUID charge,
            @RequestBody Proposal request,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String key) {
        return commands.run("charge.update", key, request,
                Map.of("id", load.toString(), "chargeId", charge.toString()), HttpStatus.OK,
                () -> charges.require(Permission.CHARGES_PROPOSE),
                () -> charges.propose(load, charge, request));
    }

    @PostMapping("/api/v1/loads/{id}/charges/{chargeId}/approve")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.CHARGES_APPROVE)
    public ResponseEntity<String> approve(@PathVariable("id") UUID load, @PathVariable("chargeId") UUID charge,
            @RequestBody Decision request,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String key) {
        return commands.run("charge.approve", key, request,
                Map.of("id", load.toString(), "chargeId", charge.toString()), HttpStatus.OK,
                () -> charges.require(Permission.CHARGES_APPROVE),
                () -> charges.decide(load, charge, request, Action.APPROVE));
    }

    @PostMapping("/api/v1/loads/{id}/charges/{chargeId}/reject")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.CHARGES_APPROVE)
    public ResponseEntity<String> reject(@PathVariable("id") UUID load, @PathVariable("chargeId") UUID charge,
            @RequestBody Decision request,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String key) {
        return commands.run("charge.reject", key, request,
                Map.of("id", load.toString(), "chargeId", charge.toString()), HttpStatus.OK,
                () -> charges.require(Permission.CHARGES_APPROVE),
                () -> charges.decide(load, charge, request, Action.REJECT));
    }

    @PostMapping("/api/v1/loads/{id}/charges/{chargeId}/void")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.CHARGES_APPROVE)
    public ResponseEntity<String> voidCharge(@PathVariable("id") UUID load, @PathVariable("chargeId") UUID charge,
            @RequestBody Decision request,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String key) {
        return commands.run("charge.void", key, request,
                Map.of("id", load.toString(), "chargeId", charge.toString()), HttpStatus.OK,
                () -> charges.require(Permission.CHARGES_APPROVE),
                () -> charges.decide(load, charge, request, Action.VOID));
    }

    @PostMapping("/api/v1/loads/{id}/charges/{chargeId}/withdraw")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.CHARGES_PROPOSE)
    public ResponseEntity<String> withdraw(@PathVariable("id") UUID load, @PathVariable("chargeId") UUID charge,
            @RequestBody Decision request,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String key) {
        return commands.run("charge.withdraw", key, request,
                Map.of("id", load.toString(), "chargeId", charge.toString()), HttpStatus.OK,
                () -> charges.require(Permission.CHARGES_PROPOSE),
                () -> charges.decide(load, charge, request, Action.WITHDRAW));
    }

    /** A load's charges with totals per currency (WF-04 A3a follow-up). */
    @org.springframework.web.bind.annotation.GetMapping("/api/v1/loads/{id}/charges")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.CHARGES_PROPOSE)
    public ChargeService.LoadCharges list(@PathVariable("id") UUID load) {
        return charges.list(load);
    }

    /** One charge with its history. */
    @org.springframework.web.bind.annotation.GetMapping("/api/v1/loads/{id}/charges/{chargeId}")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.CHARGES_PROPOSE)
    public ChargeService.Detail detail(@PathVariable("id") UUID load, @PathVariable("chargeId") UUID charge) {
        return charges.detail(load, charge);
    }

    public record PolicyRequest(Boolean selfApprovalEnabled, String reason, Integer expectedVersion) {
    }

    /** The sole-approver exception (#121): off by default. */
    @org.springframework.web.bind.annotation.GetMapping("/api/v1/billing/policy")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.CHARGES_APPROVE)
    public ChargeService.Policy policy() {
        return charges.policy();
    }

    /** Owner only. Turning it on needs a reason and exactly one possible approver (the owner). Idempotent. */
    @PutMapping("/api/v1/billing/policy")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.BILLING_POLICY)
    public ResponseEntity<String> setPolicy(@RequestBody PolicyRequest request,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String key) {
        return commands.run("billing.policy", key, request, Map.of(), HttpStatus.OK,
                () -> charges.require(Permission.BILLING_POLICY),
                () -> charges.setPolicy(Boolean.TRUE.equals(request.selfApprovalEnabled()), request.reason(), request.expectedVersion()));
    }
}
