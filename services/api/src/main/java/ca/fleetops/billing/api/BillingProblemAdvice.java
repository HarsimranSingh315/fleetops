package ca.fleetops.billing.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import ca.fleetops.billing.application.BillingProblem;
import ca.fleetops.billing.application.CustomerService;
import ca.fleetops.billing.domain.CustomerProfile;
import ca.fleetops.platform.audit.Refusals;
import jakarta.servlet.http.HttpServletRequest;

/** RFC 9457 answers for the billing module. Fixed text only. */
@RestControllerAdvice(assignableTypes = {BillingController.class, CustomerController.class, OrderTermsController.class, ChargeController.class})
class BillingProblemAdvice {

    @ExceptionHandler(BillingProblem.class)
    ProblemDetail refused(BillingProblem problem, HttpServletRequest request) {
        ProblemDetail answer = switch (problem.kind()) {
            case ORGANIZATION_REQUIRED -> problem(HttpStatus.BAD_REQUEST, "organization-required", "Select an organization first.");
            case NOT_ALLOWED -> problem(HttpStatus.FORBIDDEN, "not-allowed", "You can't see billing in this organization.");
            case INVALID_PAGE -> problem(HttpStatus.BAD_REQUEST, "invalid-page", "Page must be 0 or more, and size 1 to 200.");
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
            case CHARGE_NOT_PROPOSED -> problem(HttpStatus.CONFLICT, "charge-not-proposed",
                    "This charge has already been decided. Only a proposed charge can be changed, approved or rejected.");
            case CHARGE_NOT_APPROVED -> problem(HttpStatus.CONFLICT, "charge-not-approved", "Only an approved charge can be voided.");
            case CHARGE_NOT_REVISABLE -> problem(HttpStatus.CONFLICT, "charge-not-revisable",
                    "Only a rejected charge of the same load can be revised.");
            case CHARGE_ALREADY_REVISED -> problem(HttpStatus.CONFLICT, "charge-already-revised",
                    "This rejected charge already has a revision. Change that one instead.");
            case CURRENCY_MISMATCH -> problem(HttpStatus.CONFLICT, "currency-mismatch",
                    "The charge's currency is not the currency in the order's terms. One invoice has one currency.");
            case ORDER_TERMS_REQUIRED -> problem(HttpStatus.CONFLICT, "order-terms-required",
                    "The order needs commercial terms with a billing currency before charges are approved.");
            case SELF_APPROVAL_NOT_ALLOWED -> problem(HttpStatus.FORBIDDEN, "self-approval-not-allowed",
                    "You proposed this charge, so another person must approve it.");
            case SELF_APPROVAL_REASON_REQUIRED -> problem(HttpStatus.BAD_REQUEST, "self-approval-reason-required",
                    "You are approving your own charge under the sole-approver exception. Write a short reason.");
            case SOLE_APPROVER_REQUIRED -> problem(HttpStatus.CONFLICT, "sole-approver-required",
                    "This exception is only for organizations where you are the only person who can approve charges.");
            case INVALID_DECISION_REASON -> problem(HttpStatus.BAD_REQUEST, "invalid-reason",
                    "Choose an allowed reason. For \"other\", write a short explanation (up to 200 characters).");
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

    @ExceptionHandler(ca.fleetops.billing.application.ChargeService.InvalidCharge.class)
    ProblemDetail invalidCharge(ca.fleetops.billing.application.ChargeService.InvalidCharge invalid, HttpServletRequest request) {
        ProblemDetail answer = problem(HttpStatus.BAD_REQUEST, "invalid-charge", "Some fields need fixing. Nothing was saved.");
        answer.setProperty("errors", invalid.errors());
        Refusals.code(request, "invalid-charge");
        return answer;
    }

    @ExceptionHandler(ca.fleetops.billing.application.ChargeService.PossibleDuplicate.class)
    ProblemDetail duplicateCharge(ca.fleetops.billing.application.ChargeService.PossibleDuplicate duplicate, HttpServletRequest request) {
        ProblemDetail answer = problem(HttpStatus.CONFLICT, "possible-duplicate",
                "This looks like a charge that already exists. Check it, then send again with confirmDuplicate and a reason.");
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

    private static ProblemDetail problem(HttpStatus status, String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(status.getReasonPhrase());
        problem.setProperty("code", code);
        return problem;
    }
}
