package ca.fleetops.documents.domain;

/**
 * The name shown when someone downloads a document: the last part of what the person's computer called it,
 * without folders or control characters, at most 120 characters, ending in the extension of its real type.
 */
public final class FileNames {

    private FileNames() {
    }

    public static String clean(String original, FileKind kind) {
        String name = original == null ? "" : original;
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        name = name.substring(slash + 1).replaceAll("\\p{Cntrl}", "").strip();
        int dot = name.lastIndexOf('.');
        String stem = dot >= 0 ? name.substring(0, dot) : name;
        stem = stem.replaceFirst("^\\.+", "").strip();
        if (stem.isEmpty()) {
            stem = "pod";
        }
        String extension = "." + kind.extension();
        int room = 120 - extension.length();
        if (stem.length() > room) {
            stem = stem.substring(0, room);
        }
        return stem + extension;
    }
}
