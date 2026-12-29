package ca.fleetops.platform.authorization;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import ca.fleetops.documents.application.DocumentService;

/**
 * ADR-0028 step 1 (founder approval, 14 Dec 2026): reading money and reading financial documents are separate
 * permissions, granted to exactly the roles that could read the same data before. Nobody's access changed.
 */
class FinancialReadPermissionsTest {

    @Test
    void SEC07_financialReadPermissionsAreGrantedExactlyAsTodaysAccess() {
        for (Map.Entry<String, Set<Permission>> role : RolePermissions.matrix().entrySet()) {
            List<String> roles = List.of(role.getKey());
            assertThat(RolePermissions.allows(roles, Permission.CHARGES_READ))
                    .as("charges.read for %s equals charges.propose (who could read charges before)", role.getKey())
                    .isEqualTo(RolePermissions.allows(roles, Permission.CHARGES_PROPOSE));
            assertThat(RolePermissions.allows(roles, Permission.DOCUMENTS_FINANCIAL_READ))
                    .as("documents.financial.read for %s equals loads.view (who could open documents before)", role.getKey())
                    .isEqualTo(RolePermissions.allows(roles, Permission.LOADS_VIEW));
        }
        // The unchanged result in words: managers and support still read no charges; drivers read nothing.
        assertThat(RolePermissions.allows(List.of("manager"), Permission.CHARGES_READ)).isFalse();
        assertThat(RolePermissions.allows(List.of("support"), Permission.CHARGES_READ)).isFalse();
        assertThat(RolePermissions.allows(List.of("driver"), Permission.DOCUMENTS_FINANCIAL_READ)).isFalse();
    }

    @Test
    void SEC07_aFinancialDocumentFileNeedsFinancialReadAndOtherDocumentsDoNot() {
        for (String financial : List.of("rate_confirmation", "lumper_receipt", "scale_ticket", "other_receipt")) {
            assertThat(DocumentService.mayReadFile(financial, false)).as(financial).isFalse();
            assertThat(DocumentService.mayReadFile(financial, true)).as(financial).isTrue();
        }
        for (String operational : List.of("pod", "bol")) {
            assertThat(DocumentService.mayReadFile(operational, false)).as(operational).isTrue();
        }
    }

    /** DOC-04, #196: without documents.financial.read a document is listed, but not its file or who uploaded it. */
    @Test
    void DOC04_aHiddenFinancialDocumentShowsNeitherItsFileNorWhoUploadedIt() {
        UUID document = UUID.randomUUID();
        UUID load = UUID.randomUUID();
        Instant uploadedAt = Instant.parse("2026-12-20T09:00:00Z");
        DocumentService.DocumentView hidden = new DocumentService.DocumentView(document, load, "rate_confirmation", 2, "rate.pdf",
                "application/pdf", 2048, "a".repeat(64), uploadedAt, "Dec 20, 02:00 (UTC-07:00)",
                new DocumentService.Uploader(UUID.randomUUID(), "Synthetic Person", true)).withoutFileDetails();
        assertThat(hidden).isEqualTo(new DocumentService.DocumentView(document, load, "rate_confirmation", 2, null, null, 0, null,
                uploadedAt, "Dec 20, 02:00 (UTC-07:00)", null));
    }
}
