package ca.fleetops.dispatch.api;

import java.util.List;
import java.util.Map;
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

import ca.fleetops.dispatch.application.ProblemService;
import ca.fleetops.dispatch.application.ProblemService.Change;
import ca.fleetops.dispatch.application.ProblemService.Closing;
import ca.fleetops.dispatch.application.ProblemService.Detail;
import ca.fleetops.dispatch.application.ProblemService.Opening;
import ca.fleetops.dispatch.application.ProblemService.ProblemView;
import ca.fleetops.platform.audit.Refusals;
import ca.fleetops.platform.authorization.Access;
import ca.fleetops.platform.authorization.AccessLevel;
import ca.fleetops.platform.authorization.Permission;
import ca.fleetops.shared.idempotency.IdempotentCommands;
import jakarta.servlet.http.HttpServletRequest;

/** Problems, disputes and billing holds on a load (WF-04 A4, #142). Every write is idempotent (CR-14) and versioned. */
@RestController
public class ProblemController {
    private final ProblemService problems;
    private final IdempotentCommands commands;

    public ProblemController(ProblemService problems, IdempotentCommands commands) {
        this.problems = problems;
        this.commands = commands;
    }

    @PostMapping("/api/v1/loads/{id}/problems")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.PROBLEMS_MANAGE)
    public ResponseEntity<String> open(@PathVariable("id") UUID load, @RequestBody Opening request,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String key) {
        return commands.run("problem.open", key, request, Map.of("id", load.toString()), HttpStatus.CREATED,
                () -> problems.require(Permission.PROBLEMS_MANAGE), () -> problems.open(load, request));
    }

    @PutMapping("/api/v1/loads/{id}/problems/{problemId}")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.PROBLEMS_MANAGE)
    public ResponseEntity<String> update(@PathVariable("id") UUID load, @PathVariable("problemId") UUID problem,
            @RequestBody Change request, @RequestHeader(value = IdempotentCommands.HEADER, required = false) String key) {
        return commands.run("problem.update", key, request, Map.of("id", load.toString(), "problemId", problem.toString()),
                HttpStatus.OK, () -> problems.require(Permission.PROBLEMS_MANAGE), () -> problems.update(load, problem, request));
    }

    @PostMapping("/api/v1/loads/{id}/problems/{problemId}/resolve")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.PROBLEMS_MANAGE)
    public ResponseEntity<String> resolve(@PathVariable("id") UUID load, @PathVariable("problemId") UUID problem,
            @RequestBody Closing request, @RequestHeader(value = IdempotentCommands.HEADER, required = false) String key) {
        return commands.run("problem.resolve", key, request, Map.of("id", load.toString(), "problemId", problem.toString()),
                HttpStatus.OK, () -> problems.require(Permission.PROBLEMS_MANAGE), () -> problems.resolve(load, problem, request));
    }

    @PostMapping("/api/v1/loads/{id}/problems/{problemId}/cancel")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.PROBLEMS_MANAGE)
    public ResponseEntity<String> cancel(@PathVariable("id") UUID load, @PathVariable("problemId") UUID problem,
            @RequestBody Closing request, @RequestHeader(value = IdempotentCommands.HEADER, required = false) String key) {
        return commands.run("problem.cancel", key, request, Map.of("id", load.toString(), "problemId", problem.toString()),
                HttpStatus.OK, () -> problems.require(Permission.PROBLEMS_MANAGE), () -> problems.cancel(load, problem, request));
    }

    @PostMapping("/api/v1/loads/{id}/problems/{problemId}/release-hold")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.BILLING_HOLD_RELEASE)
    public ResponseEntity<String> releaseHold(@PathVariable("id") UUID load, @PathVariable("problemId") UUID problem,
            @RequestBody Closing request, @RequestHeader(value = IdempotentCommands.HEADER, required = false) String key) {
        return commands.run("problem.release_hold", key, request, Map.of("id", load.toString(), "problemId", problem.toString()),
                HttpStatus.OK, () -> problems.require(Permission.BILLING_HOLD_RELEASE), () -> problems.releaseHold(load, problem, request));
    }

    @GetMapping("/api/v1/loads/{id}/problems")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.LOADS_VIEW)
    public List<ProblemView> list(@PathVariable("id") UUID load) {
        return problems.list(load);
    }

    @GetMapping("/api/v1/loads/{id}/problems/{problemId}")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.LOADS_VIEW)
    public Detail detail(@PathVariable("id") UUID load, @PathVariable("problemId") UUID problem) {
        return problems.detail(load, problem);
    }

    /** RFC 9457 answers with fixed text only. */
    @ExceptionHandler(ProblemService.Refusal.class)
    ProblemDetail refused(ProblemService.Refusal refusal, HttpServletRequest request) {
        String code = refusal.getMessage();
        String detail = switch (code) {
            case "organization-required" -> "Select an organization first.";
            case "not-allowed" -> "You can't do this in this organization.";
            case "not-found" -> "Not found.";
            case "invalid-problem" -> "Choose a type, a priority (critical, high or normal), a billing impact (hold or none) and write a short summary.";
            case "invalid-responsible" -> "Choose an active member of this organization as the responsible person.";
            case "invalid-resolution" -> "Write how the problem was resolved (up to 300 characters).";
            case "invalid-reason" -> "Write a short reason (up to 300 characters).";
            case "stale-version" -> "Someone else changed this problem at the same time. Open it again to see the latest version.";
            case "invalid-transition" -> "This problem is already closed.";
            case "use-release-hold" -> "Releasing a billing hold needs its own action with a reason.";
            case "no-billing-hold" -> "This problem doesn't hold billing.";
            case "independent-release-required" -> "You set this billing hold, so another owner or manager must release it.";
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
