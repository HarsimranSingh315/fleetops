package ca.fleetops.documents.application;

import java.nio.file.Path;

/** Scans one file before FleetOps stores it (DOC-02). */
public interface VirusScanner {

    /** The scan's answer: clean, or the name of what was found. */
    record Result(boolean clean, String finding) {
    }

    /** Thrown when the scanner can't be reached or doesn't answer in time: nothing is stored then. */
    class Unavailable extends RuntimeException {
        public Unavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }

    Result scan(Path file);
}
