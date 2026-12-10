package ca.fleetops.documents.infrastructure;

import java.nio.file.Path;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Document settings (WF-03 slice B, ADR-0020).
 *
 * @param root        the local folder that holds documents (and a quarantine folder inside it); replaced by cloud
 *                    storage at hosting time
 * @param clamdHost   the ClamAV daemon (clamd) that scans every upload before it is stored (DOC-02)
 * @param clamdPort   its TCP port
 * @param scanTimeout how long one scan may take before the upload is answered "scanner unavailable"
 */
@ConfigurationProperties("fleetops.documents")
public record DocumentsProperties(Path root, String clamdHost, Integer clamdPort, Duration scanTimeout) {

    public DocumentsProperties {
        root = root == null ? Path.of(".data", "documents") : root;
        clamdHost = clamdHost == null || clamdHost.isBlank() ? "127.0.0.1" : clamdHost.trim();
        clamdPort = clamdPort == null ? 3310 : clamdPort;
        scanTimeout = scanTimeout == null ? Duration.ofSeconds(30) : scanTimeout;
    }
}
