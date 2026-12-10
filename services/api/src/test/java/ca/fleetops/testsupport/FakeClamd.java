package ca.fleetops.testsupport;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * A stand-in for the ClamAV daemon in backend tests (WF-03 slice B): speaks clamd's zINSTREAM protocol on a
 * free local port. A file containing {@link #TEST_SIGNATURE} is "found"; every other file is clean. When
 * {@link #down} is set, it closes connections without answering, like a scanner that isn't working. The real
 * ClamAV, with the standard EICAR test file, is checked in the end-to-end tests.
 */
public final class FakeClamd {

    /** Synthetic marker; not a real virus signature. */
    public static final String TEST_SIGNATURE = "FLEETOPS-SYNTHETIC-TEST-SIGNATURE";

    public static volatile boolean down;

    private static final ServerSocket SERVER;

    static {
        try {
            SERVER = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        Thread.ofVirtual().name("fake-clamd").start(() -> {
            while (!SERVER.isClosed()) {
                try {
                    Socket socket = SERVER.accept();
                    Thread.ofVirtual().start(() -> answer(socket));
                } catch (IOException e) {
                    return;
                }
            }
        });
    }

    private FakeClamd() {
    }

    public static int port() {
        return SERVER.getLocalPort();
    }

    private static void answer(Socket socket) {
        try (socket) {
            DataInputStream in = new DataInputStream(socket.getInputStream());
            ByteArrayOutputStream command = new ByteArrayOutputStream();
            int b;
            while ((b = in.read()) > 0) {
                command.write(b);
            }
            if (!"zINSTREAM".equals(command.toString(StandardCharsets.US_ASCII))) {
                return;
            }
            ByteArrayOutputStream file = new ByteArrayOutputStream();
            int length;
            while ((length = in.readInt()) > 0) {
                file.write(in.readNBytes(length));
            }
            if (down) {
                return;
            }
            String answer = file.toString(StandardCharsets.ISO_8859_1).contains(TEST_SIGNATURE)
                    ? "stream: FleetOps.Test.Signature FOUND"
                    : "stream: OK";
            OutputStream out = socket.getOutputStream();
            out.write((answer + "\0").getBytes(StandardCharsets.US_ASCII));
            out.flush();
        } catch (IOException e) {
            // The client went away; nothing to answer.
        }
    }
}
