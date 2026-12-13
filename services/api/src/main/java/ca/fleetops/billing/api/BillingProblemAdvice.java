package ca.fleetops.billing.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import ca.fleetops.billing.application.BillingProblem;
import ca.fleetops.billing.application.ChargeService;
import ca.fleetops.billing.application.CustomerService;
import ca.fleetops.billing.domain.ChargeRules;
import ca.fleetops.billing.domain.CustomerProfile;
import ca.fleetops.platform.audit.Refusals;
import jakarta.servlet.http.HttpServletRequest;

/** RFC 9457 answers for the billing module. Fixed text only. */
@RestControllerAdvice(assignableTypes = {BillingController.class, CustomerController.class, OrderTermsController.class, ChargeController.class,
        WorkController.class})
class BillingProblemAdvice {

    @ExceptionHandler(BillingProblem.class)
    ProblemDetail refused(BillingProblem problem, HttpServletRequest request) {
        ProblemDetail answer = switch (problem.kind()) {
            case ORGANIZATION_REQUIRED -> problem(HttpStatus.BAD_REQUEST, "organization-required", "Select an organization first.");
            case NOT_ALLOWED -> problem(HttpStatus.FORBIDDEN, "not-allowed", "You can't see billing in this organization.");
            case INVALID_PAGE -> problem(HttpStatus.BAD_REQUEST, "invalid-page", "Page must be 0 or more, and size 1 to 200.");
            case INVALID_FILTER -> problem(HttpStatus.BAD_REQUEST, "invalid-filter",
                    "Use kind problem, document, charge or customer; priority critical, high or normal; sort priority, age or load; "
                    + "currency as three capital letters; actionable true or false; loadId as an ID; view all, mine, team, unassigned or waiting.");
            case NOT_FOUND -> problem(HttpStatus.NOT_FOUND, "not-found", "Not found.");
            case CUSTOMER_NOT_FOUND -> problem(HttpStatus.NOT_FOUND, "customer-not-found", "Choose a customer of this organization.");
            case REFERENCE_TAKEN -> problem(HttpStatus.CONFLICT, "reference-taken", "Another customer already uses this reference.");
            case CUSTOMER_INACTIVE -> problem(HttpStatus.CONFLICT, "customer-inactive",
                    "This customer is inactive. Make it active first, or choose another customer.");
            case VERSION_REQUIRED -> problem(HttpStatus.BAD_REQUEST, "version-required", "Send the version you opened the profile at.");
            case TERMS_AMENDMENT_REQUIRED -> problem(HttpStatus.CONFLICT, "terms-amendment-required",
                    "This order already has a billing customer. Changing it is an amendment: send the order's current terms version.");
            case INVALID_TERMS_REASON -> problem(HttpStatus.BAD_REQUEST, "invalid-reason",
                    "Choose an allowed reason. For \"other\", write a short explanation (up to 200 characters).");
            case TERMS_UNCHANGED -> problem(HttpStatus.CONFLICT, "terms-unchanged",
                    "The customer's profile already matches this order's terms. Nothing was changed.");
            case BILLING_CUSTOMER_MISSING -> problem(HttpStatus.CONFLICT, "billing-customer-missing",
                    "Choose the order's billing customer first.");
        };
        Refusals.code(request, (String) answer.getProperties().get("code"));
        return answer;
    }

    @ExceptionHandler(CustomerProfile.InvalidCustomer.class)
    ProblemDetail invalid(CustomerProfile.InvalidCustomer invalid, HttpServletRequest request) {
        ProblemDetail answer = problem(HttpStatus.BAD_REQUEST, "invalid-customer", "Some fields need fixing. Nothing was saved.");
        answer.setProperty("errors", invalid.errors());
        Refusals.code(request, "invalid-customer");
        return answer;
    }

    @ExceptionHandler(CustomerService.PossibleDuplicate.class)
    ProblemDetail duplicate(CustomerService.PossibleDuplicate duplicate, HttpServletRequest request) {
        ProblemDetail answer = problem(HttpStatus.CONFLICT, "possible-duplicate",
                "A customer with a similar name or the same billing email exists. Check it, then save again with confirmDuplicate.");
        answer.setProperty("matches", duplicate.matches());
        Refusals.code(request, "possible-duplicate");
        return answer;
    }

    @ExceptionHandler(CustomerService.StaleVersion.class)
    ProblemDetail stale(CustomerService.StaleVersion stale, HttpServletRequest request) {
        ProblemDetail answer = problem(HttpStatus.CONFLICT, "stale-version",
                "Someone else changed this at the same time. Open it again to see the latest version.");
        answer.setProperty("currentVersion", stale.currentVersion());
        Refusals.code(request, "stale-version");
        return answer;
    }

    @ExceptionHandler(ChargeRules.Invalid.class)
    ProblemDetail invalidCharge(ChargeRules.Invalid error, HttpServletRequest request) {
        Refusals.code(request, error.getMessage());
        return problem(HttpStatus.BAD_REQUEST, error.getMessage(), "Check the charge fields, precision and reason.");
    }

    @ExceptionHandler(ChargeService.Conflict.class)
    ProblemDetail chargeConflict(ChargeService.Conflict error, HttpServletRequest request) {
        String code = error.getMessage();
        Refusals.code(request, code);
        String detail = switch (code) {
            case "possible-duplicate" -> "Review the matching charges before confirming a duplicate with a reason.";
            case "independent-approval-required" -> "Ask a different approver to review this charge.";
            case "self-approval-not-allowed" -> "The sole-approver exception is off, or someone else can now approve. Ask another approver.";
            case "sole-approver-required" -> "The exception is only for organizations where you are the only person who can approve charges.";
            case "stale-terms", "terms-required", "currency-mismatch" -> "Review the order terms and billing currency.";
            default -> "Reload the charge and check its version and status.";
        };
        ProblemDetail answer = problem(HttpStatus.CONFLICT, code, detail);
        if (!error.matches().isEmpty()) {
            answer.setProperty("matches", error.matches());
        }
        return answer;
    }

    private static ProblemDetail problem(HttpStatus status, String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(status.getReasonPhrase());
        problem.setProperty("code", code);
        return problem;
    }
}
