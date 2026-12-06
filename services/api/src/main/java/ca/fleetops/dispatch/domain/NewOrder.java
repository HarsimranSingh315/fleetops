package ca.fleetops.dispatch.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * A freight order as a dispatcher enters it, checked against the WF-01 rules (ADR-0009, Accepted 6 Dec 2026):
 * a reference, and the load's stops in order. The database checks the same rules again
 * (V202612061400); these give the person a clear answer first.
 * <ul>
 *   <li>reference: 1-40 characters after trimming, no control characters;</li>
 *   <li>2-20 stops; the first a pickup, the last a delivery (so at least one of each);</li>
 *   <li>each stop's location label: 1-80 characters after trimming, no control characters.</li>
 * </ul>
 */
public record NewOrder(String reference, List<NewStop> stops) {

    public static final int MAX_REFERENCE = 40;
    public static final int MAX_LABEL = 80;
    public static final int MAX_STOPS = 20;
    // Unicode control characters (category Cc, also U+0080-U+009F), like the database's [[:cntrl:]] check.
    private static final Pattern CONTROL = Pattern.compile("\\p{Cntrl}", Pattern.UNICODE_CHARACTER_CLASS);

    /** One stop; its sequence is its position in {@link NewOrder#stops()}, starting at 1. */
    public record NewStop(StopType type, String locationLabel) {
    }

    public NewOrder {
        stops = List.copyOf(stops);
    }

    /** Checks and trims what was entered; throws {@link InvalidOrder} naming the first problem. */
    public static NewOrder of(String reference, List<String> types, List<String> labels) {
        String ref = text(reference, MAX_REFERENCE);
        if (ref == null) {
            throw new InvalidOrder(InvalidOrder.Problem.REFERENCE);
        }
        if (types == null || labels == null || types.size() != labels.size() || types.size() < 2
                || types.size() > MAX_STOPS) {
            throw new InvalidOrder(InvalidOrder.Problem.STOPS);
        }
        List<NewStop> stops = new ArrayList<>();
        for (int i = 0; i < types.size(); i++) {
            StopType type = StopType.fromCode(types.get(i));
            String label = text(labels.get(i), MAX_LABEL);
            if (type == null) {
                throw new InvalidOrder(InvalidOrder.Problem.STOPS);
            }
            if (label == null) {
                throw new InvalidOrder(InvalidOrder.Problem.LOCATION);
            }
            stops.add(new NewStop(type, label));
        }
        if (stops.get(0).type() != StopType.PICKUP || stops.get(stops.size() - 1).type() != StopType.DELIVERY) {
            throw new InvalidOrder(InvalidOrder.Problem.STOPS);
        }
        return new NewOrder(ref, stops);
    }

    /** The trimmed text, or null when it is empty, too long or has control characters. */
    private static String text(String value, int max) {
        if (value == null) {
            return null;
        }
        String trimmed = value.strip();
        if (trimmed.isEmpty() || trimmed.length() > max || CONTROL.matcher(trimmed).find()) {
            return null;
        }
        return trimmed;
    }
}
