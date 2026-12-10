package ca.fleetops.documents.application;

import java.nio.file.Path;

/**
 * Where document bytes live (ADR-0020): a local folder now, cloud storage (S3 or Azure Blob) at hosting time.
 * Keys are made of IDs only ({@code <organization>/<load>/<document>}), never of anything a person typed.
 */
public interface DocumentStore {

    /** A folder for files that are not yet scanned (DOC-02 quarantine). */
    Path quarantine();

    /** Moves a scanned, clean file from quarantine to the store under {@code key}. */
    void put(String key, Path scannedFile);

    /** The stored bytes. */
    byte[] read(String key);
}
