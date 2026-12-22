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
    // Explicit allowlist. Neither the image name nor the tag comes from a submission.
    private static String image(String name, String development) {
        return "prod".equals(System.getenv("AICOACH_ENV")) ? "aicoach-judge-" + name + ":52" : development;
    }

    private static final int MAX_OUTPUT_BYTES = LocalProtocol.MAX_OUTPUT;
    private static final int DEFAULT_TIMEOUT = 5;
    private static final int COMPILE_TIMEOUT = 20;

    @Override
    public Result execute(Request request) {
        boolean compiled = Set.of("Java","C","C++").contains(request.language());
        var execution = reaper.begin(request.job(), compiled ? COMPILE_TIMEOUT : DEFAULT_TIMEOUT);
        try {
            return executeCodeInternal(request, execution, compiled);
        } finally {
            reaper.end(execution);
        }
    }

    private final ContainerReaper reaper;

    DockerRunner(ContainerReaper reaper) { this.reaper = reaper; }

    private static Result unavailable() {
        return new Result("UNAVAILABLE", "");
    }

    static List<String> buildDockerCommand(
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
                        image("python", "python:3.12-alpine"),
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
                        image("node", "node:22-alpine"),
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
                        image("java", "eclipse-temurin:21-jdk-alpine"),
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
                        image("gcc", "gcc:14"),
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
                        image("gcc", "gcc:14"),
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

    private Result executeCodeInternal(Request request, ContainerReaper.Execution execution, boolean compiledLanguage) {
        var command = buildDockerCommand(request.language(), request.code(), execution.name());
        command.addAll(command.indexOf("-i") + 1, reaper.labels(execution));
        String input = request.input();
        Process process;
        try {
            process = DockerCli.docker(command).redirectErrorStream(true).start();
        } catch (IOException e) {
            return unavailable();
        }

        AtomicBoolean revoked = new AtomicBoolean();
        Thread monitor = Thread.startVirtualThread(() -> {
            if ("DIRECT".equals(request.job().kind())) return;
            try {
                while (process.isAlive()) {
                    Thread.sleep(500);
                    if (process.isAlive() && reaper.state(request.job()) == LocalProtocol.State.STALE) {
                        revoked.set(true);
                        DockerCli.stop(process);
                        break;
                    }
                }
            } catch (InterruptedException done) {
                Thread.currentThread().interrupt();
            }
        });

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

                            DockerCli.stop(process);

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

        try {

            boolean finished = process.waitFor(
                    execution.limit(),
                    TimeUnit.SECONDS);

            // 실행 시간 또는 출력 제한 초과
            if (revoked.get()) {
                reaper.abort(execution,"cancelled-or-reassigned");
                return unavailable();
            }
            if (!finished || outputExceeded.get()) {

                DockerCli.stop(process);

                reaper.abort(execution, outputExceeded.get() ? "output-limit" : "time-limit");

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

                reaper.abort(execution, "output-limit");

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
            if (exitCode == 125 || exitCode == 126 || exitCode == 127) {
                reaper.abort(execution, "start-failed");
                if (output.startsWith("docker:")) return unavailable();
            }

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

            DockerCli.stop(process);

            reaper.abort(execution, "interrupted");
            Thread.currentThread().interrupt();
            return unavailable();
        } finally {
            monitor.interrupt();
        }
    }
}
