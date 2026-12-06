package ca.fleetops.shared.idempotency;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import ca.fleetops.platform.tenancy.application.TenantContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The one idempotency mechanism for critical commands (FND-11, CR-14, ADR-0007). A command runs through
 * {@link #run}; in ONE database transaction it:
 * <ol>
 *   <li>re-checks the caller's current permission ({@code permission}), before anything else, so a
 *       stored response is never returned to someone who lost the right to it;</li>
 *   <li>validates the {@value #HEADER} header (a UUID v4);</li>
 *   <li>claims the key for (organization, person, operation). A second request with the same key waits
 *       for the first (at most 5 s, then 409 {@code REQUEST_IN_PROGRESS}). A key older than 7 days is
 *       taken over, as if new;</li>
 *   <li>if the key was already used: the same request gets the stored response again with
 *       {@value #REPLAY_HEADER}: true, and nothing runs; a different request gets 422
 *       {@code IDEMPOTENCY_KEY_REUSED};</li>
 *   <li>otherwise runs the command and stores its response with the key. Both commit together: if the
 *       command fails, no key is stored and a retry runs normally.</li>
 * </ol>
 * Limit: work outside the database (for example an email handed to the mail server) can't be rolled
 * back. If the database rolls back after it, a retry repeats it. Reliable delivery is a separate issue.
 */
@Component
public class IdempotentCommands {

    public static final String HEADER = "Idempotency-Key";
    public static final String REPLAY_HEADER = "Idempotent-Replay";

    private static final Pattern OPERATION = Pattern.compile("^[a-z]+(\\.[a-z_]+)+$");
    private static final String LOCK_NOT_AVAILABLE = "55P03";
    private static final String CLAIM = """
            INSERT INTO fleetops.idempotency_key (organization_id, user_id, operation, idempotency_key, fingerprint)
            VALUES (?, ?, ?, ?, ?)
            ON CONFLICT (organization_id, user_id, operation, idempotency_key) DO UPDATE
                SET fingerprint = EXCLUDED.fingerprint, created_at = now(), response_status = NULL, response_body = NULL
                WHERE fleetops.idempotency_key.created_at < now() - interval '7 days'
            RETURNING id""";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final JsonMapper json;

    public IdempotentCommands(JdbcTemplate jdbc, TransactionTemplate transactions, JsonMapper json) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.json = json;
    }

    /**
     * Runs {@code command} at most once per key. {@code request} and {@code pathParameters} make the
     * fingerprint; {@code status} is the success status (for example 201).
     */
    public ResponseEntity<String> run(String operation, String keyHeader, Object request, Map<String, String> pathParameters,
            HttpStatus status, Runnable permission, Supplier<?> command) {
        if (!OPERATION.matcher(operation).matches()) {
            throw new IllegalArgumentException("Operation names look like 'invitation.create'");
        }
        TenantContext.Current current = TenantContext.current();
        if (current.organization().isEmpty() || current.user().isEmpty()) {
            throw new IllegalStateException("Idempotent commands run for a person in an organization");
        }
        UUID organization = current.organization().get().value();
        UUID user = current.user().get().value();
        String fingerprint = fingerprint(request, pathParameters);
        return transactions.execute(tx -> {
            permission.run();
            UUID key = parse(keyHeader);
            UUID claimed = claim(organization, user, operation, key, fingerprint);
            if (claimed == null) {
                return replay(organization, user, operation, key, fingerprint);
            }
            String body = json.writeValueAsString(command.get());
            jdbc.update("UPDATE fleetops.idempotency_key SET response_status = ?, response_body = ? WHERE id = ?",
                    status.value(), body, claimed);
            return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(body);
        });
    }

    /** The claimed row's id, or null if the key is already used (and not expired). */
    private UUID claim(UUID organization, UUID user, String operation, UUID key, String fingerprint) {
        String previous = jdbc.queryForObject("SELECT current_setting('lock_timeout')", String.class);
        jdbc.queryForObject("SELECT set_config('lock_timeout', '5s', true)", String.class);
        List<UUID> claimed;
        try {
            claimed = jdbc.queryForList(CLAIM, UUID.class, organization, user, operation, key, fingerprint);
        } catch (DataAccessException e) {
            if (LOCK_NOT_AVAILABLE.equals(sqlState(e))) {
                throw new IdempotencyProblem(IdempotencyProblem.Kind.IN_PROGRESS);
            }
            throw e;
        }
        jdbc.queryForObject("SELECT set_config('lock_timeout', ?, true)", String.class, previous);
        return claimed.isEmpty() ? null : claimed.get(0);
    }

    private ResponseEntity<String> replay(UUID organization, UUID user, String operation, UUID key, String fingerprint) {
        record Stored(String fingerprint, int status, String body) {
        }
        Stored stored = jdbc.queryForObject("""
                SELECT fingerprint, response_status, response_body FROM fleetops.idempotency_key
                WHERE organization_id = ? AND user_id = ? AND operation = ? AND idempotency_key = ?""",
                (rs, n) -> new Stored(rs.getString(1), rs.getInt(2), rs.getString(3)),
                organization, user, operation, key);
        if (stored == null || !MessageDigest.isEqual(stored.fingerprint().getBytes(StandardCharsets.US_ASCII),
                fingerprint.getBytes(StandardCharsets.US_ASCII))) {
            throw new IdempotencyProblem(IdempotencyProblem.Kind.KEY_REUSED);
        }
        return ResponseEntity.status(stored.status()).contentType(MediaType.APPLICATION_JSON)
                .header(REPLAY_HEADER, "true").body(stored.body());
    }

    /**
     * SHA-256 of the canonical request body and path parameters. Canonical means object fields are sorted
     * by name at every level, so the same request with its fields in another order (a map-backed or
     * nested body, or a client that orders keys differently) gets the same fingerprint and replays,
     * instead of a false 422. Array order and values still count (review of PR #76).
     */
    String fingerprint(Object request, Map<String, String> pathParameters) {
        StringBuilder canonical = new StringBuilder();
        canonical(json.valueToTree(request), canonical);
        canonical.append('\n');
        canonical(json.valueToTree(new TreeMap<>(pathParameters == null ? Map.of() : pathParameters)), canonical);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /** Writes {@code node} as JSON with every object's fields sorted by name. */
    private void canonical(JsonNode node, StringBuilder out) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            out.append("null");
        } else if (node.isObject()) {
            TreeMap<String, JsonNode> fields = new TreeMap<>();
            node.properties().forEach(field -> fields.put(field.getKey(), field.getValue()));
            out.append('{');
            boolean first = true;
            for (Map.Entry<String, JsonNode> field : fields.entrySet()) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                out.append(json.writeValueAsString(field.getKey())).append(':');
                canonical(field.getValue(), out);
            }
            out.append('}');
        } else if (node.isArray()) {
            out.append('[');
            boolean first = true;
            for (JsonNode item : node) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                canonical(item, out);
            }
            out.append(']');
        } else {
            out.append(json.writeValueAsString(node));
        }
    }

    /** A UUID v4 (RFC 9562), or 400. */
    static UUID parse(String header) {
        if (header == null) {
            throw new IdempotencyProblem(IdempotencyProblem.Kind.KEY_REQUIRED);
        }
        try {
            String text = header.trim();
            UUID key = UUID.fromString(text);
            if (text.length() != 36 || key.version() != 4 || key.variant() != 2) {
                throw new IdempotencyProblem(IdempotencyProblem.Kind.KEY_REQUIRED);
            }
            return key;
        } catch (IllegalArgumentException e) {
            throw new IdempotencyProblem(IdempotencyProblem.Kind.KEY_REQUIRED);
        }
    }

    private static String sqlState(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
        }
        return null;
    }
}
