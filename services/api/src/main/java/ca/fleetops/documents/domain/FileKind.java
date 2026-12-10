package ca.fleetops.documents.domain;

/**
 * The file types a POD may be (DOC-01), recognised from the file's first bytes, never from its name or the
 * browser's claim. HEIC waits for a later slice; anything else is refused.
 */
public enum FileKind {
    PDF("application/pdf", "pdf"),
    JPEG("image/jpeg", "jpg"),
    PNG("image/png", "png");

    private final String contentType;
    private final String extension;

    FileKind(String contentType, String extension) {
        this.contentType = contentType;
        this.extension = extension;
    }

    public String contentType() {
        return contentType;
    }

    public String extension() {
        return extension;
    }

    /** The kind these first bytes belong to, or null when it is none of them. */
    public static FileKind sniff(byte[] head, int length) {
        if (startsWith(head, length, new int[] {'%', 'P', 'D', 'F', '-'})) {
            return PDF;
        }
        if (startsWith(head, length, new int[] {0xFF, 0xD8, 0xFF})) {
            return JPEG;
        }
        if (startsWith(head, length, new int[] {0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A})) {
            return PNG;
        }
        return null;
    }

    private static boolean startsWith(byte[] head, int length, int[] magic) {
        if (length < magic.length) {
            return false;
        }
        for (int i = 0; i < magic.length; i++) {
            if ((head[i] & 0xFF) != magic[i]) {
                return false;
            }
        }
        return true;
    }
}
