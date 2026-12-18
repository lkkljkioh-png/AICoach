package com.aicoach.worker;

import com.aicoach.judge.LocalProtocol;
import com.aicoach.judge.LocalProtocol.Request;
import com.aicoach.judge.LocalProtocol.Result;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

final class DockerRunner implements LocalProtocol.Runner {
    private static final int MAX_OUTPUT_BYTES = LocalProtocol.MAX_OUTPUT;
    private static final int DEFAULT_TIMEOUT = 5;
    private static final int COMPILE_TIMEOUT = 20;

    @Override
    public Result execute(Request request) {
        return executeCodeInternal(request.language(), request.code(), request.input());
    }

    private static ProcessBuilder docker(List<String> command) {
        var builder = new ProcessBuilder(command).redirectErrorStream(true);
        builder.environment().remove("AICOACH_WORKER_KEY");
        return builder;
    }

    private static Result unavailable() {
        return new Result("UNAVAILABLE", "");
    }

    List<String> buildDockerCommand(
            String language,
            String code,
            String containerName) {

        String encodedCode = Base64.getEncoder()
                .encodeToString(
                        code.getBytes(StandardCharsets.UTF_8));

        List<String> command = new ArrayList<>(List.of(
                "docker", "run",
                "--pull=never",
                "--log-driver=none",
                "--rm",
                "--name", containerName,
                "--network", "none",
                "--read-only",
                "--cap-drop", "ALL",
                "--security-opt", "no-new-privileges",
                "--pids-limit", "64",
                "--memory", "512m",
                "--memory-swap", "512m",
                "--cpus", "0.5",
                "--user", "65534:65534",
                "--tmpfs", "/tmp:rw,exec,nosuid,size=64m",
                "-i"));

        switch (language) {

            // Python
            case "Python" -> {

                String runner = "import base64,sys;"
                        + "exec(compile(base64.b64decode(sys.argv[1]),"
                        + "'<submission>','exec'))";

                command.addAll(List.of(
                        "python:3.12-alpine",
                        "python",
                        "-I",
                        "-B",
                        "-c",
                        runner,
                        encodedCode));
            }

            // JavaScript
            case "JavaScript" -> {

                String runner = "eval(Buffer.from(process.argv[1],"
                        + "'base64').toString('utf8'))";

                command.addAll(List.of(
                        "node:22-alpine",
                        "node",
                        "-e",
                        runner,
                        encodedCode));
            }

            // Java
            case "Java" -> {

                String runner = """
                        printf '%s' "$1" | base64 -d > /tmp/Main.java || exit 42
                        javac -encoding UTF-8 -d /tmp /tmp/Main.java || exit 42
                        exec java -XX:ActiveProcessorCount=1 -Xmx128m -cp /tmp Main
                        """;

                command.addAll(List.of(
                        "eclipse-temurin:21-jdk-alpine",
                        "sh",
                        "-c",
                        runner,
                        "sh",
                        encodedCode));
            }

            // C
            case "C" -> {

                String runner = """
                        printf '%s' "$1" | base64 -d > /tmp/main.c || exit 42
                        gcc -std=c17 -O0 -o /tmp/main /tmp/main.c || exit 42
                        exec /tmp/main
                        """;

                command.addAll(List.of(
                        "gcc:14",
                        "sh",
                        "-c",
                        runner,
                        "sh",
                        encodedCode));
            }

            // C++
            case "C++" -> {

                String runner = """
                        printf '%s' "$1" | base64 -d > /tmp/main.cpp || exit 42
                        g++ -std=c++17 -O0 -o /tmp/main /tmp/main.cpp || exit 42
                        exec /tmp/main
                        """;

                command.addAll(List.of(
                        "gcc:14",
                        "sh",
                        "-c",
                        runner,
                        "sh",
                        encodedCode));
            }

            default -> throw new IllegalArgumentException("Unsupported language");
        }

        return command;
    }

    private Result executeCodeInternal(
            String language,
            String code,
            String input) {

        String containerName = "aicoach-" + UUID.randomUUID();

        List<String> command = buildDockerCommand(
                language,
                code,
                containerName);

        Process process;

        try {

            process = docker(command).start();

        } catch (IOException e) {

            return unavailable();
        }

        ByteArrayOutputStream buffer = new ByteArrayOutputStream();

        AtomicBoolean outputExceeded = new AtomicBoolean(false);

        // ======================================
        // 표준 출력 수집
        // ======================================

        Thread reader = Thread.startVirtualThread(() -> {

            try (InputStream stream = process.getInputStream()) {

                byte[] chunk = new byte[1024];

                int length;

                while ((length = stream.read(chunk)) != -1) {

                    synchronized (buffer) {

                        if (buffer.size() + length > MAX_OUTPUT_BYTES) {

                            outputExceeded.set(true);

                            process.destroyForcibly();

                            break;
                        }

                        buffer.write(chunk, 0, length);
                    }
                }

            } catch (IOException ignored) {
            }
        });

        // ======================================
        // 표준 입력 전달
        // ======================================

        Thread writer = Thread.startVirtualThread(() -> {

            try (OutputStream stream = process.getOutputStream()) {

                byte[] inputBytes = (input == null ? "" : input)
                        .getBytes(
                                StandardCharsets.UTF_8);

                stream.write(inputBytes);
                stream.flush();

            } catch (IOException ignored) {
            }
        });

        // ======================================
        // 언어별 실행 제한 시간
        // ======================================

        boolean compiledLanguage = Set.of(
                "Java",
                "C",
                "C++").contains(language);

        int timeout = compiledLanguage
                ? COMPILE_TIMEOUT
                : DEFAULT_TIMEOUT;

        try {

            boolean finished = process.waitFor(
                    timeout,
                    TimeUnit.SECONDS);

            // 실행 시간 또는 출력 제한 초과
            if (!finished || outputExceeded.get()) {

                process.destroyForcibly();

                cleanupContainer(containerName);

                if (outputExceeded.get()) {

                    return new Result(
                            "OUTPUT_LIMIT",
                            "출력 크기 제한을 초과했습니다.");
                }

                return new Result(
                        "TIME_LIMIT",
                        "실행 시간 제한을 초과했습니다.");
            }

            reader.join(1000);
            writer.join(1000);

            // 출력 제한 재확인
            if (outputExceeded.get()) {

                cleanupContainer(containerName);

                return new Result(
                        "OUTPUT_LIMIT",
                        "출력 크기 제한을 초과했습니다.");
            }

            String output;

            synchronized (buffer) {

                output = buffer.toString(
                        StandardCharsets.UTF_8);
            }

            int exitCode = process.exitValue();

            // 컴파일 오류
            if (compiledLanguage && exitCode == 42) {

                return new Result(
                        "COMPILE_ERROR",
                        output);
            }

            // 런타임 오류
            if (exitCode == 125 && output.startsWith("docker:")) return unavailable();

            if (exitCode != 0) {

                return new Result(
                        "RUNTIME_ERROR",
                        output);
            }

            // 정상 실행
            return new Result(
                    "SUCCESS",
                    output);

        } catch (InterruptedException e) {

            process.destroyForcibly();

            cleanupContainer(containerName);
            Thread.currentThread().interrupt();

            return unavailable();
        }
    }

    // ==========================================
    // 비정상 종료 컨테이너 정리
    // ==========================================

    private void cleanupContainer(String name) {

        try {

            Process cleanup = docker(List.of("docker", "rm", "-f", name))
                    .start();

            if (!cleanup.waitFor(
                    3,
                    TimeUnit.SECONDS)) {

                cleanup.destroyForcibly();
                System.err.println("컨테이너 정리 시간 초과: " + name);
            }

        } catch (IOException e) {

            System.err.println(
                    "컨테이너 정리 실패: " + name);

        } catch (InterruptedException e) {

            Thread.currentThread().interrupt();
        }
    }
}
