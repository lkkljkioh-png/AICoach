package com.aicoach.worker;

import com.aicoach.judge.LocalProtocol;
import com.aicoach.judge.LocalProtocol.Request;
import com.aicoach.judge.LocalProtocol.Result;
import org.junit.jupiter.api.Test;

import java.io.*;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class JudgeWorkerTest {
    private final LocalProtocol protocol = randomProtocol();
    private final Request request = new Request("Python", "print(input())", "테스트\n");

    private static LocalProtocol randomProtocol() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        return new LocalProtocol(Base64.getEncoder().encodeToString(key));
    }

    private static ServerSocket listener() throws IOException {
        var listener = new ServerSocket();
        listener.bind(LocalProtocol.address(0));
        listener.setSoTimeout(3000);
        return listener;
    }

    private Socket connect(ServerSocket server, JudgeWorker worker) throws IOException {
        var socket = new Socket();
        socket.connect(LocalProtocol.address(server.getLocalPort()), 1000);
        socket.setSoTimeout(2000);
        worker.accept(server.accept());
        return socket;
    }

    @Test void preservesRequestAndResponse() throws Exception {
        var worker = new JudgeWorker(protocol, r -> new Result("SUCCESS", r.input() + r.code()), 1);
        try (var server = listener(); var socket = connect(server, worker)) {
            assertTrue(server.getInetAddress().isLoopbackAddress());
            assertEquals(new Result("SUCCESS", "테스트\nprint(input())"), protocol.call(socket, request));
        }
    }

    @Test void wrongWorkerKeyStopsBeforeCodeTransfer() throws Exception {
        var worker = new JudgeWorker(protocol, r -> { throw new AssertionError(); }, 1);
        try (var server = listener(); var socket = connect(server, worker)) {
            var wrong = randomProtocol();
            assertThrows(IOException.class, () -> wrong.call(socket, request));
        }
    }

    @Test void rejectsBadMacAndInvalidFrameLengthsBeforeExecution() throws Exception {
        var calls = new AtomicInteger();
        var worker = new JudgeWorker(protocol, r -> {
            calls.incrementAndGet();
            return new Result("SUCCESS", "");
        }, 1);
        try (var server = listener()) {
            for (int length : new int[]{-1, Integer.MAX_VALUE, 0}) {
                try (var socket = connect(server, worker)) {
                    var out = new DataOutputStream(socket.getOutputStream());
                    out.write(new byte[32]);
                    var in = socket.getInputStream();
                    assertEquals(64, in.readNBytes(64).length);
                    out.writeInt(length);
                    if (length == 0) out.write(new byte[32]);
                    assertEquals(-1, in.read());
                }
            }
        }
        assertEquals(0, calls.get());
    }

    @Test void rejectsInvalidRequestsAndMissingKeys() {
        assertThrows(IllegalArgumentException.class, () -> new LocalProtocol(null));
        assertThrows(IllegalArgumentException.class, () -> new LocalProtocol("AAAA"));
        assertThrows(IllegalArgumentException.class, () -> new Request("Ruby", "x", ""));
        assertThrows(IllegalArgumentException.class, () -> new Request("C", " ", ""));
        assertThrows(IllegalArgumentException.class, () -> new Request("Java", "x".repeat(12001), ""));
        assertThrows(IllegalArgumentException.class, () -> new Request("C++", "x", "x".repeat(65536)));
        assertThrows(IllegalArgumentException.class, () -> new Result("ACCEPTED", ""));
        assertThrows(IllegalArgumentException.class, () -> new Result("SUCCESS", "x".repeat(16385)));
    }

    @Test void busyWorkerLimitsExecutionAndReleasesSlot() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var worker = new JudgeWorker(protocol, r -> {
            entered.countDown();
            try { release.await(5, TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return new Result("SUCCESS", "");
        }, 1);
        try (var server = listener(); var pool = Executors.newVirtualThreadPerTaskExecutor();
             var first = connect(server, worker)) {
            var running = pool.submit(() -> protocol.call(first, request));
            try (var second = connect(server, worker)) {
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                assertEquals("BUSY", protocol.call(second, request).status());
            } finally {
                release.countDown();
            }
            assertEquals("SUCCESS", running.get(3, TimeUnit.SECONDS).status());
            try (var next = connect(server, worker)) {
                assertEquals("SUCCESS", protocol.call(next, request).status());
            }
        }
    }

    @Test void allLanguagesShareTheSameDockerRestrictions() {
        assertEquals(5, LocalProtocol.LANGUAGES.size());
        for (String language : LocalProtocol.LANGUAGES) {
            var cmd = new DockerRunner().buildDockerCommand(language, "print(1)", "qa");
            var prefix = List.of("docker", "run", "--pull=never", "--log-driver=none", "--rm",
                    "--name", "qa", "--network", "none", "--read-only", "--cap-drop", "ALL",
                    "--security-opt", "no-new-privileges", "--pids-limit", "64",
                    "--memory", "512m", "--memory-swap", "512m", "--cpus", "0.5",
                    "--user", "65534:65534", "--tmpfs", "/tmp:rw,exec,nosuid,size=64m", "-i");
            assertEquals(prefix, cmd.subList(0, prefix.size()));
            assertFalse(cmd.contains("--privileged"));
            assertFalse(cmd.contains("--mount"));
            assertFalse(cmd.contains("-v"));
        }
    }
}
