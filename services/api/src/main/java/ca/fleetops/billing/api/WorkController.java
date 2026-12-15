package ca.fleetops.billing.api;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import ca.fleetops.billing.application.ActionRequired;
import ca.fleetops.billing.application.BillingProblem;
import ca.fleetops.platform.authorization.Access;
import ca.fleetops.platform.authorization.AccessLevel;
import ca.fleetops.platform.authorization.Permission;

/** G-1 (#155): the action-required list across the organization's loads. Read-only. */
@RestController
public class WorkController {
    private final ActionRequired actions;

    public WorkController(ActionRequired actions) {
        this.actions = actions;
    }

    /**
     * Paged, filtered and sorted on the server. {@code code} takes one or more codes, comma-separated. Amounts and
     * financial blockers only for callers with {@code billing.read}.
     */
    @GetMapping("/api/v1/work/action-required")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.LOADS_VIEW)
    public ActionRequired.Page actionRequired(@RequestParam(value = "page", defaultValue = "0") String page,
            @RequestParam(value = "size", defaultValue = "" + ActionRequired.DEFAULT_SIZE) String size,
            @RequestParam(value = "code", required = false) String code,
            @RequestParam(value = "kind", required = false) String kind,
            @RequestParam(value = "priority", required = false) String priority,
            @RequestParam(value = "loadId", required = false) String loadId,
            @RequestParam(value = "actionable", required = false) String actionable,
            @RequestParam(value = "currency", required = false) String currency,
            @RequestParam(value = "view", required = false) String view,
            @RequestParam(value = "sort", defaultValue = "priority") String sort,
            @RequestParam(value = "q", required = false) String q) {
        return actions.page(number(page), number(size), new ActionRequired.Filter(codes(code), enumOf(ActionRequired.Kind.class, kind),
                priority(priority), uuid(loadId), bool(actionable), currency(currency), enumOf(ActionRequired.View.class, view), query(q)),
                enumOf(ActionRequired.Sort.class, sort));
    }

    private static int number(String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            throw new BillingProblem(BillingProblem.Kind.INVALID_PAGE);
        }
    }

    private static Set<String> codes(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        Set<String> codes = Arrays.stream(value.split(",")).map(String::trim).filter(c -> !c.isEmpty()).collect(Collectors.toSet());
        if (codes.isEmpty() || codes.size() > 20 || codes.stream().anyMatch(c -> !c.matches("[A-Z_]{3,40}"))) {
            throw new BillingProblem(BillingProblem.Kind.INVALID_FILTER);
        }
        return codes;
    }

    private static <E extends Enum<E>> E enumOf(Class<E> type, String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Enum.valueOf(type, value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new BillingProblem(BillingProblem.Kind.INVALID_FILTER);
        }
    }

    private static String priority(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        if (!Set.of("critical", "high", "normal").contains(value.trim())) {
            throw new BillingProblem(BillingProblem.Kind.INVALID_FILTER);
        }
        return value.trim();
    }

    private static UUID uuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException e) {
            throw new BillingProblem(BillingProblem.Kind.INVALID_FILTER);
        }
    }

    private static Boolean bool(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return switch (value.trim()) {
            case "true" -> Boolean.TRUE;
            case "false" -> Boolean.FALSE;
            default -> throw new BillingProblem(BillingProblem.Kind.INVALID_FILTER);
        };
    }

    /** G-6: 2 to 100 characters after trimming, no control characters; never logged (it may hold a customer name). */
    private static String query(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String q = value.strip();
        if (q.length() < 2 || q.length() > 100 || q.chars().anyMatch(Character::isISOControl)) {
            throw new BillingProblem(BillingProblem.Kind.INVALID_FILTER);
        }
        return q;
    }

    private static String currency(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        if (!value.trim().matches("[A-Z]{3}")) {
            throw new BillingProblem(BillingProblem.Kind.INVALID_FILTER);
        }
        return value.trim();
    }
}
