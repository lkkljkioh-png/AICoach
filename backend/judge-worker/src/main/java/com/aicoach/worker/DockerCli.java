package com.aicoach.worker;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

final class DockerCli {
    private DockerCli() {}

    static ProcessBuilder docker(List<String> args) {
        var builder = new ProcessBuilder(args);
        builder.environment().remove("AICOACH_WORKER_KEY");
        builder.environment().remove("AICOACH_CLEANUP_KEY");
        return builder;
    }

    static void stop(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }

    // Only IDs and selected metadata may be read. Never capture inspect JSON or log stderr.
    static String run(List<String> args, int seconds) {
        Process process = null;
        try {
            process = docker(args).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            process.getOutputStream().close();
            var output = new AtomicReference<byte[]>();
            var stream = process.getInputStream();
            var reader = Thread.startVirtualThread(() -> {
                try (stream) {
                    byte[] bytes = stream.readNBytes(262145);
                    if (bytes.length <= 262144) output.set(bytes);
                } catch (IOException ignored) {}
            });
            if (!process.waitFor(seconds, TimeUnit.SECONDS) || process.exitValue() != 0) return null;
            reader.join(250);
            return output.get() == null ? null : new String(output.get(), StandardCharsets.UTF_8).strip();
        } catch (IOException failure) {
            return null;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } finally {
            if (process != null && process.isAlive()) stop(process);
        }
    }
}
