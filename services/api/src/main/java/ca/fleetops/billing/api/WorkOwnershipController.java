package ca.fleetops.billing.api;

import java.util.Map;
import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import ca.fleetops.billing.application.WorkOwnership;
import ca.fleetops.platform.audit.Refusals;
import ca.fleetops.platform.authorization.Access;
import ca.fleetops.platform.authorization.AccessLevel;
import ca.fleetops.platform.authorization.Permission;
import ca.fleetops.shared.idempotency.IdempotentCommands;
import jakarta.servlet.http.HttpServletRequest;

/** #153: default load owners and action-required item assignments. Writes are idempotent (CR-14) and versioned. */
@RestController
public class WorkOwnershipController {
    private final WorkOwnership ownership;
    private final IdempotentCommands commands;

    public WorkOwnershipController(WorkOwnership ownership, IdempotentCommands commands) {
        this.ownership = ownership;
        this.commands = commands;
    }

    @PutMapping("/api/v1/loads/{id}/owner")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.WORK_LOAD_OWNER)
    public ResponseEntity<String> setOwner(@PathVariable("id") UUID load, @RequestBody WorkOwnership.OwnerChange request,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String key) {
        return commands.run("work.load_owner", key, request, Map.of("id", load.toString()), HttpStatus.OK,
                () -> ownership.require(Permission.WORK_LOAD_OWNER), () -> ownership.setLoadOwner(load, request));
    }

    @GetMapping("/api/v1/loads/{id}/owner")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.LOADS_VIEW)
    public WorkOwnership.Ownership owner(@PathVariable("id") UUID load) {
        return ownership.loadOwner(load);
    }

    @PostMapping("/api/v1/work/items/{itemId}/assign")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.WORK_ASSIGN)
    public ResponseEntity<String> assign(@PathVariable("itemId") String item, @RequestBody WorkOwnership.AssignChange request,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String key) {
        return commands.run("work.assign", key, request, Map.of("itemId", item), HttpStatus.OK,
                () -> ownership.require(Permission.WORK_ASSIGN), () -> ownership.assign(item, request));
    }

    @PostMapping("/api/v1/work/items/{itemId}/claim")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.WORK_CLAIM)
    public ResponseEntity<String> claim(@PathVariable("itemId") String item, @RequestBody WorkOwnership.VersionOnly request,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String key) {
        return commands.run("work.claim", key, request, Map.of("itemId", item), HttpStatus.OK,
                () -> ownership.require(Permission.WORK_CLAIM), () -> ownership.claim(item, request));
    }

    @PostMapping("/api/v1/work/items/{itemId}/release")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.WORK_CLAIM)
    public ResponseEntity<String> release(@PathVariable("itemId") String item, @RequestBody WorkOwnership.VersionOnly request,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String key) {
        return commands.run("work.release", key, request, Map.of("itemId", item), HttpStatus.OK,
                () -> ownership.require(Permission.WORK_CLAIM), () -> ownership.release(item, request));
    }

    /** G-5: who can take this item now, and why not; for the assign dialog (assign still decides). */
    @GetMapping("/api/v1/work/items/{itemId}/eligible-assignees")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.WORK_ASSIGN)
    public WorkOwnership.EligibleAssignees eligibleAssignees(@PathVariable("itemId") String item) {
        return ownership.eligibleAssignees(item);
    }

    /** G-5: names for the membership IDs the work list returns (names and status only). */
    @GetMapping("/api/v1/work/people")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.LOADS_VIEW)
    public List<WorkOwnership.PersonName> people() {
        return ownership.people();
    }

    @GetMapping("/api/v1/work/items/{itemId}/assignment")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.LOADS_VIEW)
    public WorkOwnership.Ownership assignment(@PathVariable("itemId") String item) {
        return ownership.assignment(item);
    }

    @ExceptionHandler(WorkOwnership.Refusal.class)
    ProblemDetail refused(WorkOwnership.Refusal refusal, HttpServletRequest request) {
        String code = refusal.getMessage();
        String detail = switch (code) {
            case "organization-required" -> "Select an organization first.";
            case "not-allowed" -> "You can't do this in this organization.";
            case "not-found" -> "Not found. The item may already be resolved.";
            case "stale-version" -> "Someone else changed this at the same time. Reload and try again.";
            case "invalid-person" -> "Choose an active member of this organization.";
            case "assignee-cannot-act" -> "That person's role can't resolve this item. Choose someone who can.";
            case "cannot-act" -> "You can't act on this item, so you can't claim it.";
            case "already-assigned" -> "Someone else already has this item.";
            case "already-yours" -> "This item is already yours.";
            case "not-yours" -> "Only the person who has this item can give it back.";
            case "change-problem-responsible" -> "You're responsible through the problem itself. Change the problem's responsible person instead.";
            case "not-assigned" -> "Nobody has this item.";
            case "invalid-reason" -> "Write a short reason (up to 300 characters).";
            case "too-many-members" -> "This organization has too many members to list here.";
            default -> "The request was refused.";
        };
        Refusals.code(request, code);
        HttpStatus status = HttpStatus.valueOf(refusal.status());
        ProblemDetail answer = ProblemDetail.forStatusAndDetail(status, detail);
        answer.setTitle(status.getReasonPhrase());
        answer.setProperty("code", code);
        return answer;
    }
}
