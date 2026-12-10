package ca.fleetops.documents.infrastructure;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.springframework.stereotype.Component;

import ca.fleetops.documents.application.VirusScanner;

/**
 * Scans a file with the ClamAV daemon (clamd) over its TCP INSTREAM command (DOC-02, ADR-0020): the file is
 * sent in chunks, each preceded by its length, then a zero length; clamd answers "stream: OK" or
 * "stream: <name> FOUND". No extra library: the protocol is a few lines. Any other answer, a timeout or a
 * refused connection counts as "scanner unavailable", and nothing is stored.
 */
@Component
class ClamAvScanner implements VirusScanner {

    private static final int CHUNK = 64 * 1024;

    private final DocumentsProperties properties;

    ClamAvScanner(DocumentsProperties properties) {
        this.properties = properties;
    }

    @Override
    public Result scan(Path file) {
        int timeout = (int) properties.scanTimeout().toMillis();
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(properties.clamdHost(), properties.clamdPort()), timeout);
            socket.setSoTimeout(timeout);
            OutputStream out = socket.getOutputStream();
            out.write("zINSTREAM\0".getBytes(StandardCharsets.US_ASCII));
            try (InputStream in = Files.newInputStream(file)) {
                byte[] buffer = new byte[CHUNK];
                int read;
                while ((read = in.read(buffer)) > 0) {
                    out.write(new byte[] {(byte) (read >>> 24), (byte) (read >>> 16), (byte) (read >>> 8), (byte) read});
                    out.write(buffer, 0, read);
                }
            }
            out.write(new byte[4]);
            out.flush();
            String answer = readAnswer(socket.getInputStream());
            if (answer.endsWith(" OK") || answer.equals("stream: OK")) {
                return new Result(true, null);
            }
            if (answer.endsWith(" FOUND")) {
                String finding = answer.substring(answer.indexOf(':') + 1, answer.length() - " FOUND".length()).strip();
                return new Result(false, finding);
            }
            throw new Unavailable("Unexpected answer from the virus scanner", null);
        } catch (IOException e) {
            throw new Unavailable("The virus scanner can't be reached", e);
        }
    }

    /** clamd ends its answer with a NUL byte (the "z" form of the command). */
    private static String readAnswer(InputStream in) throws IOException {
        ByteArrayOutputStream answer = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1 && b != 0) {
            answer.write(b);
            if (answer.size() > 1024) {
                break;
            }
        }
        return answer.toString(StandardCharsets.US_ASCII).strip();
    }
}
