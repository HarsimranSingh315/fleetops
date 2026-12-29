package ca.fleetops.documents.application;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import ca.fleetops.dispatch.application.LoadBoard;
import ca.fleetops.dispatch.domain.ShownTime;
import ca.fleetops.documents.domain.FileKind;
import ca.fleetops.documents.domain.FileNames;
import ca.fleetops.documents.domain.InvalidUpload;
import ca.fleetops.platform.authorization.CurrentPermissions;
import ca.fleetops.platform.authorization.Permission;
import ca.fleetops.platform.tenancy.application.TenantContext;

/**
 * Proof of delivery for a delivered load (WF-03 slice B, #91; DOC-01, DOC-02, DOC-04, DOC-05 POD only;
 * ADR-0020). An upload goes through these steps, and nothing is stored unless every step passes:
 * <ol>
 *   <li>{@link #receive}: the bytes go to a quarantine file, at most 20 MB, with a SHA-256 checksum; the type is
 *       read from the content.</li>
 *   <li>{@link #scan}: ClamAV scans every received file, whatever its type, so a test file such as EICAR is
 *       blocked and recorded (DOC-02). A finding deletes it, records {@code document.blocked} and answers 422;
 *       an unreachable scanner deletes it and answers 503.</li>
 *   <li>{@link #requireAllowedType}: only a PDF, JPEG or PNG by its content goes on (DOC-01).</li>
 *   <li>{@link #store}, inside the idempotent command: permission, a delivered load of this organization, the
 *       next version number, the row (audited by the database), then the file moves from quarantine to the
 *       store.</li>
 * </ol>
 */
@Service
public class DocumentService {

    /** Document types a load can hold (#138); the same codes as a customer's required documents. */
    public static final java.util.Set<String> TYPES = java.util.Set.of("pod", "bol", "rate_confirmation", "lumper_receipt",
            "scale_ticket", "other_receipt");

    /**
     * Financial documents accounting may upload with {@code documents.upload_receipts} (A4.2, #147): receipts, and rate
     * confirmations (founder, 12 Dec 2026, #152). Uploading a rate confirmation never changes the order's terms.
     */
    public static final java.util.Set<String> RECEIPT_TYPES = java.util.Set.of("rate_confirmation", "lumper_receipt", "scale_ticket",
            "other_receipt");

    /**
     * ADR-0028 step 1: a financial document's file (rate confirmation or receipt) needs {@code documents.financial.read};
     * other documents need only {@code loads.view}. Without it, the list still shows that the document exists (type,
     * version, time) so readiness makes sense, but not its file name, fingerprint, content or who uploaded it.
     */
    public static boolean mayReadFile(String documentType, boolean financialRead) {
        return financialRead || !RECEIPT_TYPES.contains(documentType);
    }

    /** DOC-01: at most 20 MB per file. */
    public static final long MAX_BYTES = 20L * 1024 * 1024;

    private static final Logger log = LoggerFactory.getLogger(DocumentService.class);

    /**
     * A file in quarantine, not yet scanned. {@code kind} and {@code fileName} are null when the content is not
     * an allowed type. Delete it with {@link #discard} when done.
     */
    public record Received(Path file, FileKind kind, long size, String sha256, String fileName) {
    }

    /** One stored document, as lists show it. */
    public record DocumentView(UUID documentId, UUID loadId, String documentType, int version, String fileName,
            String contentType, long sizeBytes, String sha256, Instant uploadedAt, String uploaded, Uploader uploadedBy) {

        /**
         * What someone who may not read this file still sees (ADR-0028 step 1): that it exists, its type, version and
         * time. Not its name, size or fingerprint, nor who uploaded it (founder, 29 Dec 2026).
         */
        public DocumentView withoutFileDetails() {
            return new DocumentView(documentId, loadId, documentType, version, null, null, 0, null, uploadedAt, uploaded, null);
        }
    }

    /**
     * DOC-04: who uploaded this version. Read from the version's own row (never changed later), so a replacement
     * never moves the name onto earlier versions; {@code active} is false once that person has left the company, and
     * then {@code displayName} is null (their account is no longer readable under row-level security).
     * Roles are not recorded per upload, so none is shown (a role today could differ from the role then).
     */
    public record Uploader(UUID membershipId, String displayName, boolean active) {
    }

    /** The columns {@link #view} reads, in order; {@code d} is the document, joined to who uploaded it. */
    private static final String VIEW_COLUMNS = """
            d.id, d.load_id, d.document_type, d.version, d.file_name, d.content_type, d.size_bytes, d.sha256, d.uploaded_at,
            d.uploaded_by_membership, u.display_name, m.status = 'active'
            """;
    private static final String VIEW_JOIN = """
            LEFT JOIN fleetops.membership m ON m.organization_id = d.organization_id AND m.id = d.uploaded_by_membership
            LEFT JOIN fleetops.user_account u ON u.id = m.user_id
            """;

    /** A document's bytes for download. */
    public record Content(String fileName, String contentType, byte[] bytes) {
    }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final CurrentPermissions permissions;
    private final LoadBoard loads;
    private final VirusScanner scanner;
    private final DocumentStore store;

    public DocumentService(JdbcTemplate jdbc, TransactionTemplate transactions, CurrentPermissions permissions, LoadBoard loads,
            VirusScanner scanner, DocumentStore store) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.permissions = permissions;
        this.loads = loads;
        this.scanner = scanner;
        this.store = store;
    }

    /** Step 1: copies the upload into quarantine, checking its size and reading its type from its content. */
    public Received receive(InputStream upload, String originalName) {
        Path file;
        try {
            file = Files.createTempFile(store.quarantine(), "upload-", ".bin");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            byte[] head = new byte[16];
            int headLength = 0;
            long size = 0;
            try (InputStream in = new DigestInputStream(upload, sha); OutputStream out = Files.newOutputStream(file)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) > 0) {
                    if (headLength < head.length) {
                        int take = Math.min(read, head.length - headLength);
                        System.arraycopy(buffer, 0, head, headLength, take);
                        headLength += take;
                    }
                    size += read;
                    if (size > MAX_BYTES) {
                        throw new InvalidUpload(InvalidUpload.Problem.TOO_LARGE);
                    }
                    out.write(buffer, 0, read);
                }
            }
            if (size == 0) {
                throw new InvalidUpload(InvalidUpload.Problem.EMPTY);
            }
            FileKind kind = FileKind.sniff(head, headLength);
            return new Received(file, kind, size, HexFormat.of().formatHex(sha.digest()),
                    kind == null ? null : FileNames.clean(originalName, kind));
        } catch (IOException e) {
            discard(file);
            throw new UncheckedIOException(e);
        } catch (RuntimeException e) {
            discard(file);
            throw e;
        } catch (NoSuchAlgorithmException e) {
            discard(file);
            throw new IllegalStateException(e);
        }
    }

    /**
     * Step 2: the virus scan (DOC-02). A finding is recorded for the load (IDs only), logged with the
     * marker DOCUMENT_BLOCKED, and refused; the quarantine file is deleted either way when refused.
     */
    public void scan(UUID loadId, Received received) {
        scan(loadId, received, Permission.LOADS_DISPATCH);
    }

    /** {@link #scan(UUID, Received)} for an upload made under {@code permission} (dispatch or receipts). */
    public void scan(UUID loadId, Received received, Permission permission) {
        VirusScanner.Result result;
        try {
            result = scanner.scan(received.file());
        } catch (VirusScanner.Unavailable e) {
            discard(received.file());
            log.warn("DOCUMENT_SCANNER_UNAVAILABLE load={} reason={}", loadId, e.getMessage());
            throw new DocumentProblem(DocumentProblem.Kind.SCANNER_UNAVAILABLE);
        }
        if (!result.clean()) {
            discard(received.file());
            transactions.executeWithoutResult(status -> {
                requireMayUpload(permission);
                if (loads.currentStatus(loadId).isEmpty()) {
                    throw new DocumentProblem(DocumentProblem.Kind.NOT_FOUND);
                }
                jdbc.queryForList("SELECT fleetops.record_blocked_upload(?)", loadId);
            });
            log.warn("DOCUMENT_BLOCKED load={} finding={} sha256={}", loadId, result.finding(), received.sha256());
            throw new DocumentProblem(DocumentProblem.Kind.BLOCKED);
        }
    }

    /** Step 3 (DOC-01): after a clean scan, only a PDF, JPEG or PNG by its content goes on. */
    public void requireAllowedType(Received received) {
        if (received.kind() == null) {
            discard(received.file());
            throw new InvalidUpload(InvalidUpload.Problem.TYPE);
        }
    }

    /** The permission check against CURRENT roles, inside the transaction that uses it. */
    public void requireMayUpload() {
        requireMayUpload(Permission.LOADS_DISPATCH);
    }

    /** The same check for an upload made under {@code permission} (dispatch or receipts). */
    public void requireMayUpload(Permission permission) {
        if (TenantContext.current().organization().isEmpty()) {
            throw new DocumentProblem(DocumentProblem.Kind.ORGANIZATION_REQUIRED);
        }
        if (!permissions.allow(permission)) {
            throw new DocumentProblem(DocumentProblem.Kind.NOT_ALLOWED);
        }
    }

    /**
     * Step 4, inside the idempotent command's transaction: records the next version of this document type for the
     * load and stores the file. Only files that passed the virus scan reach this step, so every row is clean.
     */
    public DocumentView store(UUID loadId, String documentType, Received received) {
        return store(loadId, documentType, received, Permission.LOADS_DISPATCH);
    }

    /**
     * {@link #store(UUID, String, Received)} under {@code permission}: with {@code documents.upload_receipts} only the
     * receipt types are accepted.
     */
    public DocumentView store(UUID loadId, String documentType, Received received, Permission permission) {
        if (documentType == null || !TYPES.contains(documentType)
                || (permission == Permission.DOCUMENTS_UPLOAD_RECEIPTS && !RECEIPT_TYPES.contains(documentType))) {
            throw new InvalidUpload(InvalidUpload.Problem.DOCUMENT_TYPE);
        }
        UUID user = TenantContext.current().user()
                .orElseThrow(() -> new DocumentProblem(DocumentProblem.Kind.NOT_ALLOWED)).value();
        return transactions.execute(status -> {
            requireMayUpload(permission);
            UUID organization = TenantContext.current().organization().orElseThrow().value();
            String loadStatus = loads.lockedStatus(loadId).orElseThrow(() -> new DocumentProblem(DocumentProblem.Kind.NOT_FOUND));
            if (!"delivered".equals(loadStatus)) {
                throw new DocumentProblem(DocumentProblem.Kind.NOT_DELIVERED);
            }
            List<UUID> membership = jdbc.queryForList(
                    "SELECT id FROM fleetops.membership WHERE user_id = ? AND status = 'active'", UUID.class, user);
            if (membership.size() != 1) {
                throw new DocumentProblem(DocumentProblem.Kind.NOT_ALLOWED);
            }
            // Versions are numbered per load; the unique key settles two uploads at the same moment.
            Integer version = jdbc.queryForObject("""
                    SELECT coalesce(max(version), 0) + 1 FROM fleetops.document WHERE load_id = ? AND document_type = ?""",
                    Integer.class, loadId, documentType);
            UUID documentId = UUID.randomUUID();
            String key = organization + "/" + loadId + "/" + documentId;
            jdbc.update("""
                    INSERT INTO fleetops.document (id, organization_id, load_id, document_type, version, content_type, size_bytes,
                                                   sha256, file_name, storage_key, uploaded_by_membership)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                    documentId, organization, loadId, documentType, version, received.kind().contentType(), received.size(), received.sha256(),
                    received.fileName(), key, membership.get(0));
            store.put(key, received.file());
            return list(loadId).stream().filter(d -> d.documentId().equals(documentId)).findFirst().orElseThrow();
        });
    }

    /** Every version of a load's documents, newest first (DOC-04). */
    public List<DocumentView> documents(UUID loadId) {
        return transactions.execute(status -> {
            requireMayView();
            if (loads.currentStatus(loadId).isEmpty()) {
                throw new DocumentProblem(DocumentProblem.Kind.NOT_FOUND);
            }
            boolean financialRead = permissions.allow(Permission.DOCUMENTS_FINANCIAL_READ);
            return list(loadId).stream().map(d -> mayReadFile(d.documentType(), financialRead) ? d : d.withoutFileDetails()).toList();
        });
    }

    /** The latest POD of each load of the selected organization (DOC-05, POD only), for the board. */
    public List<DocumentView> latestPods() {
        return transactions.execute(status -> {
            requireMayView();
            ZoneId zone = zone();
            return jdbc.query("SELECT DISTINCT ON (d.load_id) " + VIEW_COLUMNS + " FROM fleetops.document d " + VIEW_JOIN
                    + " WHERE d.document_type = 'pod' ORDER BY d.load_id, d.version DESC", (rs, n) -> view(rs, zone));
        });
    }

    /**
     * For other modules (WF-04 billing), inside their own transaction (they check their own permission): the
     * latest POD version of each of these loads that has one.
     */
    public java.util.Map<UUID, Integer> latestPodVersions(java.util.Collection<UUID> loadIds) {
        java.util.Map<UUID, Integer> versions = new java.util.HashMap<>();
        if (loadIds.isEmpty()) {
            return versions;
        }
        String ids = "{" + String.join(",", loadIds.stream().map(UUID::toString).toList()) + "}";
        jdbc.query("SELECT load_id, max(version) FROM fleetops.document WHERE document_type = 'pod' AND load_id = ANY (?::uuid[]) GROUP BY load_id",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> versions.put(rs.getObject(1, UUID.class), rs.getInt(2)), ids);
        return versions;
    }

    /** A stored document as other modules need it: which load, which type. */
    public record Stored(UUID documentId, UUID loadId, String documentType, int version) {
    }

    /**
     * For other modules (WF-04 billing), inside their own transaction (they check their own permission): every stored
     * document of these loads. Every row passed the virus scan (blocked files never get one); RLS keeps it to the
     * selected organization.
     */
    public java.util.Map<UUID, List<Stored>> storedDocuments(java.util.Collection<UUID> loadIds) {
        java.util.Map<UUID, List<Stored>> found = new java.util.HashMap<>();
        if (loadIds.isEmpty()) {
            return found;
        }
        String ids = "{" + String.join(",", loadIds.stream().map(UUID::toString).toList()) + "}";
        jdbc.query("SELECT id, load_id, document_type, version FROM fleetops.document WHERE load_id = ANY (?::uuid[]) ORDER BY load_id, document_type, version",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> found.computeIfAbsent(rs.getObject(2, UUID.class),
                        k -> new java.util.ArrayList<>()).add(new Stored(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getInt(4))), ids);
        return found;
    }

    /** One document's bytes, for a person who may see the load (404 for another organization's). */
    public Content content(UUID loadId, UUID documentId) {
        String[] found = transactions.execute(status -> {
            requireMayView();
            List<String[]> rows = jdbc.query(
                    "SELECT file_name, content_type, storage_key, document_type FROM fleetops.document WHERE id = ? AND load_id = ?",
                    (rs, n) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)}, documentId, loadId);
            if (rows.isEmpty()) {
                throw new DocumentProblem(DocumentProblem.Kind.NOT_FOUND);
            }
            if (!mayReadFile(rows.get(0)[3], permissions.allow(Permission.DOCUMENTS_FINANCIAL_READ))) {
                throw new DocumentProblem(DocumentProblem.Kind.NOT_ALLOWED);
            }
            return rows.get(0);
        });
        return new Content(found[0], found[1], store.read(found[2]));
    }

    /** Deletes a quarantine file if it is still there (after a refusal, or after a replayed upload). */
    public void discard(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            log.warn("DOCUMENT_QUARANTINE_CLEANUP_FAILED file={}", file.getFileName());
        }
    }

    private List<DocumentView> list(UUID loadId) {
        ZoneId zone = zone();
        return jdbc.query("SELECT " + VIEW_COLUMNS + " FROM fleetops.document d " + VIEW_JOIN
                + " WHERE d.load_id = ? ORDER BY d.document_type, d.version DESC", (rs, n) -> view(rs, zone), loadId);
    }

    private static DocumentView view(java.sql.ResultSet rs, ZoneId zone) throws java.sql.SQLException {
        Instant uploadedAt = rs.getTimestamp(9).toInstant();
        return new DocumentView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getInt(4),
                rs.getString(5), rs.getString(6), rs.getLong(7), rs.getString(8), uploadedAt, ShownTime.at(uploadedAt, zone),
                new Uploader(rs.getObject(10, UUID.class), rs.getString(11), rs.getBoolean(12)));
    }

    private ZoneId zone() {
        return ZoneId.of(jdbc.queryForObject("SELECT time_zone FROM fleetops.organization WHERE id = fleetops.current_org_id()",
                String.class));
    }

    private void requireMayView() {
        if (TenantContext.current().organization().isEmpty()) {
            throw new DocumentProblem(DocumentProblem.Kind.ORGANIZATION_REQUIRED);
        }
        if (!permissions.allow(Permission.LOADS_VIEW)) {
            throw new DocumentProblem(DocumentProblem.Kind.NOT_ALLOWED);
        }
    }
}
