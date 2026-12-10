package ca.fleetops.documents.infrastructure;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import ca.fleetops.documents.application.DocumentStore;

/**
 * Documents in a local folder (ADR-0020): {@code <root>/store/<org>/<load>/<document>}, and unscanned uploads
 * in {@code <root>/quarantine}. Keys are checked to be IDs only, so no key can point outside the folder.
 */
@Component
class LocalDiskDocumentStore implements DocumentStore {

    private static final Pattern KEY = Pattern.compile("^[0-9a-f-]{36}/[0-9a-f-]{36}/[0-9a-f-]{36}$");

    private final Path store;
    private final Path quarantine;

    LocalDiskDocumentStore(DocumentsProperties properties) {
        Path root = properties.root().toAbsolutePath().normalize();
        this.store = root.resolve("store");
        this.quarantine = root.resolve("quarantine");
    }

    @Override
    public Path quarantine() {
        try {
            return Files.createDirectories(quarantine);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void put(String key, Path scannedFile) {
        Path target = resolve(key);
        try {
            Files.createDirectories(target.getParent());
            Files.move(scannedFile, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public byte[] read(String key) {
        try {
            return Files.readAllBytes(resolve(key));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Path resolve(String key) {
        if (key == null || !KEY.matcher(key).matches()) {
            throw new IllegalArgumentException("Not a document key");
        }
        return store.resolve(key);
    }
}
