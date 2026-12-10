package ca.fleetops.documents;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import ca.fleetops.documents.domain.FileKind;
import ca.fleetops.documents.domain.FileNames;

/** DOC-01: the file type comes from the content, and the stored name is a plain, safe name. No database. */
class DocumentFilesTest {

    @Test
    void DOC01_theTypeIsReadFromTheFirstBytesNotTheName() {
        assertThat(kind("%PDF-1.7\n...")).isEqualTo(FileKind.PDF);
        assertThat(kind(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0})).isEqualTo(FileKind.JPEG);
        assertThat(kind(new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A})).isEqualTo(FileKind.PNG);
        // A program, a zip, plain text, an HTML page, a short or empty file: none of them.
        assertThat(kind("MZ\u0090\u0000")).isNull();
        assertThat(kind("PK\u0003\u0004")).isNull();
        assertThat(kind("hello")).isNull();
        assertThat(kind("<html><script>")).isNull();
        assertThat(kind("%PDF")).isNull();
        assertThat(FileKind.sniff(new byte[16], 0)).isNull();
    }

    @Test
    void DOC01_theStoredNameHasNoFoldersOrControlCharactersAndTheRealExtension() {
        assertThat(FileNames.clean("C:\\scans\\POD 1001.pdf", FileKind.PDF)).isEqualTo("POD 1001.pdf");
        assertThat(FileNames.clean("../../etc/passwd", FileKind.PNG)).isEqualTo("passwd.png");
        assertThat(FileNames.clean("photo.pdf", FileKind.JPEG)).isEqualTo("photo.jpg");
        assertThat(FileNames.clean("bad\u0000na\nme.png", FileKind.PNG)).isEqualTo("badname.png");
        assertThat(FileNames.clean(null, FileKind.PDF)).isEqualTo("pod.pdf");
        assertThat(FileNames.clean(".pdf", FileKind.PDF)).isEqualTo("pod.pdf");
        assertThat(FileNames.clean("x".repeat(300) + ".pdf", FileKind.PDF)).hasSize(120).endsWith(".pdf");
    }

    private static FileKind kind(String head) {
        return kind(head.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static FileKind kind(byte[] head) {
        return FileKind.sniff(head, head.length);
    }
}
