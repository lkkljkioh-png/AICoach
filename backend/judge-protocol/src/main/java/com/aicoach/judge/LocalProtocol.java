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
import java.util.UUID;
import java.util.HexFormat;
import java.util.function.Function;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Authenticated loopback frames. A pull connection may carry several test cases. */
public final class LocalProtocol {
    public static final int PULL_TIMEOUT_MS = 5000;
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

    public enum State { ACTIVE, STALE, UNKNOWN }

    // Only an opaque fingerprint of the random lease token leaves the backend.
    public record Job(String kind, String id, String lease) {
        public Job {
            if (!Set.of("RUN","SUBMIT","VALIDATE","DIRECT").contains(kind)
                    || !UUID.fromString(id).toString().equals(id)
                    || !("DIRECT".equals(kind) ? "-".equals(lease) : lease.matches("[a-f0-9]{64}")))
                throw new IllegalArgumentException("Invalid job metadata");
        }

        public static Job direct() {
            return new Job("DIRECT", UUID.randomUUID().toString(), "-");
        }
    }

    public record Request(String language, String code, String input, Job job) {
        public Request(String language, String code, String input) {
            this(language, code, input, Job.direct());
        }

        public Request {
            if (job == null || language == null || !LANGUAGES.contains(language) || code == null || code.isBlank()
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
    public boolean authenticatePull(Socket socket, Function<Job, State> lookup) throws IOException {
        byte[] challenge = nonce();
        socket.getOutputStream().write(challenge);
        var in = new DataInputStream(socket.getInputStream());
        byte[] tag = read(in, 32);
        if (MessageDigest.isEqual(tag, sign("pull", challenge))) return true;
        if (!MessageDigest.isEqual(tag, sign("probe", challenge))) throw new IOException();
        byte[] body = read(in, in.readInt(), 256);
        verify(in, sign("query", challenge, body));
        var fields = new DataInputStream(new ByteArrayInputStream(body));
        Job job = new Job(field(fields), field(fields), field(fields));
        byte[] client = read(fields, 32);
        if (fields.available() != 0) throw new IOException();
        byte[] result = lookup.apply(job).name().getBytes(StandardCharsets.US_ASCII);
        send(new DataOutputStream(socket.getOutputStream()), result, sign("state", challenge, client, body, result));
        return false;
    }

    public State probe(int port, Job job) {
        try (var socket = new Socket()) {
            socket.connect(address(port), 500);
            socket.setSoTimeout(1000);
            var in = new DataInputStream(socket.getInputStream());
            var out = new DataOutputStream(socket.getOutputStream());
            byte[] challenge = read(in, 32);
            out.write(sign("probe", challenge));
            byte[] client = nonce();
            var buffer = new ByteArrayOutputStream();
            buffer.write(encode(job.kind(), job.id(), job.lease()));
            buffer.write(client);
            byte[] body = buffer.toByteArray();
            send(out, body, sign("query", challenge, body));
            byte[] result = read(in, in.readInt(), 16);
            verify(in, sign("state", challenge, client, body, result));
            return State.valueOf(new String(result, StandardCharsets.US_ASCII));
        } catch (IOException | IllegalArgumentException unavailable) {
            return State.UNKNOWN;
        }
    }

    // Domain-separated integrity check, valid only for this immutable container description.
    public String containerSeal(String description) {
        try {
            return HexFormat.of().formatHex(sign("container", description.getBytes(StandardCharsets.US_ASCII)));
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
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
        byte[] body = encode(request.language(), request.code(), request.input(),
                request.job().kind(), request.job().id(), request.job().lease());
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
        Request request = new Request(field(fields), field(fields), field(fields),
                new Job(field(fields), field(fields), field(fields)));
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
