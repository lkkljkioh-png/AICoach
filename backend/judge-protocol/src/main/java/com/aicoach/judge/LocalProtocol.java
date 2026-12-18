package com.aicoach.judge;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.Base64;
import java.util.Set;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Authenticated loopback frames. A pull connection may carry several test cases. */
public final class LocalProtocol {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final ScheduledThreadPoolExecutor TIMER =
            new ScheduledThreadPoolExecutor(1, Thread.ofPlatform().daemon().factory());
    static { TIMER.setRemoveOnCancelPolicy(true); }

    public interface Deadline extends AutoCloseable {
        @Override void close();
    }

    // SO_TIMEOUT limits only a single read. Also bound slow writes and the whole exchange.
    public static Deadline deadline(Socket socket) {
        var expiry = TIMER.schedule(() -> {
            try { socket.close(); } catch (IOException ignored) {}
        }, 35, TimeUnit.SECONDS);
        return () -> expiry.cancel(false);
    }
    public static final int MAX_CODE = 12_000;
    public static final int MAX_OUTPUT = 16_384;
    public static final Set<String> LANGUAGES = Set.of("Python", "JavaScript", "Java", "C", "C++");
    private static final Set<String> STATUSES = Set.of("SUCCESS", "RUNTIME_ERROR", "COMPILE_ERROR",
            "TIME_LIMIT", "OUTPUT_LIMIT", "UNAVAILABLE", "BUSY");
    private final SecretKeySpec key;

    public LocalProtocol(String secret) {
        try {
            byte[] bytes = Base64.getDecoder().decode(secret == null ? "" : secret);
            if (bytes.length != 32) throw new IllegalArgumentException();
            key = new SecretKeySpec(bytes, "HmacSHA256");
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("AICOACH_WORKER_KEY must encode 32 random bytes");
        }
    }

    public static InetSocketAddress address(int port) {
        return new InetSocketAddress("127.0.0.1", port);
    }

    public record Request(String language, String code, String input) {
        public Request {
            if (language == null || !LANGUAGES.contains(language) || code == null || code.isBlank()
                    || code.length() > MAX_CODE || input == null || input.length() > 65_535) {
                throw new IllegalArgumentException("Invalid execution request");
            }
        }
    }

    public record Result(String status, String output) {
        public Result {
            if (!STATUSES.contains(status) || output == null || output.length() > MAX_OUTPUT) {
                throw new IllegalArgumentException("Invalid execution response");
            }
        }
    }

    @FunctionalInterface
    public interface Runner {
        Result execute(Request request);
    }

    // API side: authenticate a fresh pull before reserving any database work.
    public void authenticatePull(Socket socket) throws IOException {
        byte[] challenge = nonce();
        socket.getOutputStream().write(challenge);
        var in = new DataInputStream(socket.getInputStream());
        verify(in, sign("pull", challenge));
    }

    // Worker side. Each case still uses the original mutual authentication protocol.
    public boolean pull(Socket socket, Runner runner) throws IOException {
        var in = new DataInputStream(socket.getInputStream());
        socket.getOutputStream().write(sign("pull", read(in, 32)));
        boolean received = false;
        while (in.readBoolean()) {
            try (var limit = deadline(socket)) {
                serve(socket, runner);
            }
            received = true;
        }
        return received;
    }

    public Result nextCase(Socket socket, Request request) throws IOException {
        try (var limit = deadline(socket)) {
            socket.setSoTimeout(2000);
            socket.getOutputStream().write(1);
            return call(socket, request);
        }
    }

    public Result call(Socket socket, Request request) throws IOException {
        var in = new DataInputStream(socket.getInputStream());
        var out = new DataOutputStream(socket.getOutputStream());
        byte[] client = nonce();
        out.write(client);
        byte[] server = read(in, 32);
        verify(in, sign("server", client, server));
        byte[] body = encode(request.language(), request.code(), request.input());
        send(out, body, sign("request", client, server, body));
        socket.setSoTimeout(30_000);
        byte[] response = read(in, in.readInt(), 64 * 1024);
        verify(in, sign("result", client, server, response));
        var fields = new DataInputStream(new ByteArrayInputStream(response));
        Result result = new Result(field(fields), field(fields));
        if (fields.available() != 0) throw new IOException();
        return result;
    }

    public void serve(Socket socket, Runner runner) throws IOException {
        var in = new DataInputStream(socket.getInputStream());
        var out = new DataOutputStream(socket.getOutputStream());
        byte[] client = read(in, 32);
        byte[] server = nonce();
        out.write(server);
        out.write(sign("server", client, server));
        byte[] body = read(in, in.readInt(), 256 * 1024);
        verify(in, sign("request", client, server, body));
        var fields = new DataInputStream(new ByteArrayInputStream(body));
        Request request = new Request(field(fields), field(fields), field(fields));
        if (fields.available() != 0) throw new IOException();
        Result result = runner.execute(request);
        byte[] response = encode(result.status(), result.output());
        send(out, response, sign("result", client, server, response));
    }

    private byte[] sign(String purpose, byte[]... parts) throws IOException {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            mac.update(("aicoach-v1:" + purpose).getBytes(StandardCharsets.US_ASCII));
            for (byte[] part : parts) mac.update(part);
            return mac.doFinal();
        } catch (GeneralSecurityException ex) {
            throw new IOException("Authentication unavailable");
        }
    }

    private static byte[] nonce() {
        byte[] nonce = new byte[32];
        RANDOM.nextBytes(nonce);
        return nonce;
    }

    private static void verify(DataInputStream in, byte[] expected) throws IOException {
        if (!MessageDigest.isEqual(expected, read(in, 32))) throw new IOException("Authentication failed");
    }

    private static void send(DataOutputStream out, byte[] body, byte[] tag) throws IOException {
        out.writeInt(body.length);
        out.write(body);
        out.write(tag);
    }

    private static byte[] encode(String... fields) throws IOException {
        var buffer = new ByteArrayOutputStream();
        var out = new DataOutputStream(buffer);
        for (String field : fields) {
            byte[] bytes = field.getBytes(StandardCharsets.UTF_8);
            out.writeInt(bytes.length);
            out.write(bytes);
        }
        return buffer.toByteArray();
    }

    private static String field(DataInputStream in) throws IOException {
        byte[] bytes = read(in, in.readInt(), in.available());
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }

    private static byte[] read(DataInputStream in, int length, int max) throws IOException {
        if (length < 0 || length > max) throw new IOException("Invalid frame size");
        return read(in, length);
    }

    private static byte[] read(DataInputStream in, int length) throws IOException {
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return bytes;
    }
}
