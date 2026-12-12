package ca.fleetops.billing.domain;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A customer billing profile as entered (WF-04 A2, #113), checked and tidied. Only the legal name is
 * required: an incomplete profile can be saved, and what's missing becomes a readiness blocker. The database
 * checks the same rules again.
 */
public record CustomerProfile(String legalName, String operatingName, String reference, String customerType,
        String billingEmail, String apContactName, String apContactPhone, String addressLine1, String addressLine2,
        String city, String region, String postalCode, String country, String billingCurrency, Integer paymentTermsDays,
        List<String> requiredDocuments, String billingInstructions, String status) {

    public static final List<String> TYPES = List.of("shipper", "broker", "freight_forwarder", "other");
    public static final List<String> DOCUMENTS = List.of("pod", "bol", "rate_confirmation", "lumper_receipt", "scale_ticket",
            "other_receipt");
    private static final Pattern CONTROL = Pattern.compile("\\p{Cntrl}");
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s\\p{Cntrl}]+@[^@\\s\\p{Cntrl}]+\\.[^@\\s\\p{Cntrl}]+$");
    private static final Pattern PHONE = Pattern.compile("^\\+?[0-9 ().-]{7,25}$");
    private static final Pattern REGION = Pattern.compile("^[A-Z]{2}$");
    private static final Pattern POSTAL = Pattern.compile("^[A-Za-z0-9 -]{3,12}$");

    /** One problem with one field, for the API's error answer. */
    public record FieldError(String field, String code) {
    }

    public static CustomerProfile of(String legalName, String operatingName, String reference, String customerType,
            String billingEmail, String apContactName, String apContactPhone, String addressLine1, String addressLine2,
            String city, String region, String postalCode, String country, String billingCurrency, Integer paymentTermsDays,
            List<String> requiredDocuments, String billingInstructions, String status) {
        List<FieldError> errors = new ArrayList<>();
        String name = text("legalName", legalName, 200, true, errors);
        String operating = text("operatingName", operatingName, 200, false, errors);
        String ref = text("reference", reference, 40, false, errors);
        String type = customerType == null || customerType.isBlank() ? "other" : customerType.trim();
        if (!TYPES.contains(type)) {
            errors.add(new FieldError("customerType", "invalid-value"));
        }
        String email = text("billingEmail", billingEmail, 254, false, errors);
        if (email != null && !EMAIL.matcher(email).matches()) {
            errors.add(new FieldError("billingEmail", "invalid-format"));
        }
        String apName = text("apContactName", apContactName, 120, false, errors);
        String phone = text("apContactPhone", apContactPhone, 25, false, errors);
        if (phone != null && !PHONE.matcher(phone).matches()) {
            errors.add(new FieldError("apContactPhone", "invalid-format"));
        }
        String line1 = text("addressLine1", addressLine1, 120, false, errors);
        String line2 = text("addressLine2", addressLine2, 120, false, errors);
        String cityText = text("city", city, 80, false, errors);
        String regionCode = text("region", region, 2, false, errors);
        if (regionCode != null) {
            regionCode = regionCode.toUpperCase(Locale.ROOT);
            if (!REGION.matcher(regionCode).matches()) {
                errors.add(new FieldError("region", "invalid-format"));
            }
        }
        String postal = text("postalCode", postalCode, 12, false, errors);
        if (postal != null && !POSTAL.matcher(postal).matches()) {
            errors.add(new FieldError("postalCode", "invalid-format"));
        }
        String countryCode = text("country", country, 2, false, errors);
        if (countryCode != null) {
            countryCode = countryCode.toUpperCase(Locale.ROOT);
            if (!countryCode.equals("CA") && !countryCode.equals("US")) {
                errors.add(new FieldError("country", "invalid-value"));
            }
        }
        String currency = text("billingCurrency", billingCurrency, 3, false, errors);
        if (currency != null) {
            currency = currency.toUpperCase(Locale.ROOT);
            if (!currency.equals("CAD") && !currency.equals("USD")) {
                errors.add(new FieldError("billingCurrency", "invalid-value"));
            }
        }
        if (paymentTermsDays != null && (paymentTermsDays < 0 || paymentTermsDays > 180)) {
            errors.add(new FieldError("paymentTermsDays", "invalid-value"));
        }
        Set<String> documents = new LinkedHashSet<>();
        if (requiredDocuments == null) {
            documents.add("pod");
        } else {
            for (String d : requiredDocuments) {
                String code = d == null ? "" : d.trim();
                if (!DOCUMENTS.contains(code)) {
                    errors.add(new FieldError("requiredDocuments", "invalid-value"));
                } else {
                    documents.add(code);
                }
            }
        }
        String instructions = billingInstructions == null || billingInstructions.isBlank() ? null : billingInstructions.strip();
        if (instructions != null && instructions.length() > 1000) {
            errors.add(new FieldError("billingInstructions", "too-long"));
        }
        String state = status == null || status.isBlank() ? "active" : status.trim();
        if (!state.equals("active") && !state.equals("inactive")) {
            errors.add(new FieldError("status", "invalid-value"));
        }
        if (!errors.isEmpty()) {
            throw new InvalidCustomer(errors);
        }
        return new CustomerProfile(name, operating, ref, type, email, apName, phone, line1, line2, cityText, regionCode, postal,
                countryCode, currency, paymentTermsDays, List.copyOf(documents), instructions, state);
    }

    /** Fields a customer needs before its loads can be billed (readiness, #115), by API field name. */
    public static List<String> missingForBilling(String billingEmail, String addressLine1, String city, String region,
            String postalCode, String country) {
        List<String> missing = new ArrayList<>();
        if (billingEmail == null) {
            missing.add("billingEmail");
        }
        if (addressLine1 == null) {
            missing.add("addressLine1");
        }
        if (city == null) {
            missing.add("city");
        }
        if (region == null) {
            missing.add("region");
        }
        if (postalCode == null) {
            missing.add("postalCode");
        }
        if (country == null) {
            missing.add("country");
        }
        return missing;
    }

    private static String text(String field, String value, int max, boolean required, List<FieldError> errors) {
        String v = value == null ? null : value.strip();
        if (v == null || v.isEmpty()) {
            if (required) {
                errors.add(new FieldError(field, "required"));
            }
            return null;
        }
        if (CONTROL.matcher(v).find()) {
            errors.add(new FieldError(field, "invalid-format"));
            return null;
        }
        if (v.length() > max) {
            errors.add(new FieldError(field, "too-long"));
            return null;
        }
        return v;
    }

    /** The entered profile has problems; nothing was saved. */
    public static class InvalidCustomer extends RuntimeException {
        private final List<FieldError> errors;

        public InvalidCustomer(List<FieldError> errors) {
            super("Invalid customer");
            this.errors = List.copyOf(errors);
        }

        public List<FieldError> errors() {
            return errors;
        }
    }
}
