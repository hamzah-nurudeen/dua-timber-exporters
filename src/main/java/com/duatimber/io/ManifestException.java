package com.duatimber.io;

import java.nio.file.Path;

/**
 * Raised when a manifest file contains a malformed record or unknown consignment type.
 * Carries the file name and 1-based line number so clerks can pinpoint the bad entry.
 */
public final class ManifestException extends Exception {

    private static final long serialVersionUID = 1L;

    // Path is not Serializable, so mark transient to satisfy Exception's Serializable contract.
    private final transient Path file;
    private final int lineNumber;

    public ManifestException(Path file, int lineNumber, String reason) {
        super(formatMessage(file, lineNumber, reason));
        this.file = file;
        this.lineNumber = lineNumber;
    }

    public ManifestException(Path file, int lineNumber, String reason, Throwable cause) {
        super(formatMessage(file, lineNumber, reason), cause);
        this.file = file;
        this.lineNumber = lineNumber;
    }

    public Path file() {
        return file;
    }

    public int lineNumber() {
        return lineNumber;
    }

    private static String formatMessage(Path file, int lineNumber, String reason) {
        String name = file != null ? file.getFileName().toString() : "<unknown>";
        return lineNumber > 0
                ? name + " line " + lineNumber + ": " + reason
                : name + ": " + reason;
    }
}
