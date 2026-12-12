package ca.fleetops.documents.api;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import ca.fleetops.documents.application.DocumentService;
import ca.fleetops.documents.application.DocumentService.DocumentView;
import ca.fleetops.documents.domain.InvalidUpload;
import ca.fleetops.platform.authorization.Access;
import ca.fleetops.platform.authorization.AccessLevel;
import ca.fleetops.platform.authorization.Permission;
import ca.fleetops.shared.idempotency.IdempotentCommands;

/** Proof of delivery (WF-03 slice B, #91; DOC-01, DOC-02, DOC-04, DOC-05 POD only; ADR-0020). */
@RestController
public class DocumentController {

    /** The API's policy for every answer (SecurityConfiguration), plus a sandbox for opened files. */
    static final String DOWNLOAD_CONTENT_SECURITY_POLICY =
            "default-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'; sandbox";

    private final DocumentService documents;
    private final IdempotentCommands commands;

    public DocumentController(DocumentService documents, IdempotentCommands commands) {
        this.documents = documents;
        this.commands = commands;
    }

    /**
     * Uploads a document for a delivered load: multipart field {@code file}, and {@code documentType} (pod, bol,
     * rate_confirmation, lumper_receipt, scale_ticket or other_receipt; #138). The file is
     * virus-scanned and checked (type from its content, at most 20 MB) before anything is stored. Idempotent
     * (CR-14): the fingerprint is the file's checksum, size and name, so a retry of the same file with the same
     * key gets the first answer and a different file with that key gets 422. A new upload makes a new version;
     * nothing is replaced. Answers 201 with the stored document.
     */
    @PostMapping(path = "/api/v1/loads/{id}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Access(value = AccessLevel.PERMISSION, permission = Permission.LOADS_DISPATCH)
    public ResponseEntity<String> upload(@PathVariable("id") UUID id, @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "documentType", required = false) String documentType,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String idempotencyKey) {
        if (documentType == null || !DocumentService.TYPES.contains(documentType)) {
            throw new InvalidUpload(InvalidUpload.Problem.DOCUMENT_TYPE);
        }
        if (file == null || file.isEmpty()) {
            throw new InvalidUpload(InvalidUpload.Problem.EMPTY);
        }
        DocumentService.Received received;
        try {
            received = documents.receive(file.getInputStream(), file.getOriginalFilename());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        try {
            documents.scan(id, received);
            documents.requireAllowedType(received);
            Map<String, Object> fingerprint = Map.of("documentType", documentType, "sha256", received.sha256(), "sizeBytes",
                    received.size(), "fileName", received.fileName());
            return commands.run("document.upload", idempotencyKey, fingerprint, Map.of("id", id.toString()), HttpStatus.CREATED,
                    documents::requireMayUpload, () -> documents.store(id, documentType, received));
        } finally {
            // Gone already when stored or refused; still here after a replay or a failure.
            documents.discard(received.file());
        }
    }

    /** Every version of a load's documents, newest first. */
    @GetMapping("/api/v1/loads/{id}/documents")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.LOADS_VIEW)
    public List<DocumentView> list(@PathVariable("id") UUID id) {
        return documents.documents(id);
    }

    /** The latest POD of each load, for the board (DOC-05). */
    @GetMapping("/api/v1/documents/pods")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.LOADS_VIEW)
    public List<DocumentView> latestPods() {
        return documents.latestPods();
    }

    /**
     * A document's bytes, always as a download (never shown inside FleetOps' own pages), with its checked type,
     * no type guessing by the browser (nosniff), and a sandbox so a PDF can't run anything on FleetOps' address.
     */
    @GetMapping("/api/v1/loads/{id}/documents/{documentId}/content")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.LOADS_VIEW)
    public ResponseEntity<byte[]> content(@PathVariable("id") UUID id, @PathVariable("documentId") UUID documentId) {
        DocumentService.Content content = documents.content(id, documentId);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(content.contentType()));
        headers.setContentDisposition(ContentDisposition.attachment().filename(content.fileName(), StandardCharsets.UTF_8).build());
        // nosniff comes from the security headers on every answer; the policy here is that same policy plus a sandbox.
        headers.set("Content-Security-Policy", DOWNLOAD_CONTENT_SECURITY_POLICY);
        headers.setCacheControl("private, no-store");
        return ResponseEntity.ok().headers(headers).body(content.bytes());
    }
}
