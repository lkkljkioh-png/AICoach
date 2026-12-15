import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";

const BASE_URL = "http://localhost:8080";

let problemId;
let passed = 0;
let failed = 0;

const sleep = (ms) =>
    new Promise(resolve => setTimeout(resolve, ms));

async function runCode(code) {

    const response = await fetch(
        `${BASE_URL}/api/problems/${problemId}/run`,
        {
            method: "POST",

            headers: {
                "Content-Type": "application/json",
                "Origin": "http://localhost:5173"
            },

            body: JSON.stringify({
                language: "Python",
                code,
                learningMode: "DIRECT"
            }),

            signal: AbortSignal.timeout(30000)
        }
    );

    const body = await response.json()
        .catch(() => ({}));

    return {
        httpStatus: response.status,
        status: body.status,
        output: body.output
    };
}

function activeContainers() {

    const output = execFileSync(
        "docker",
        [
            "ps",
            "--filter",
            "name=aicoach-",
            "--format",
            "{{.Names}}"
        ],
        {
            encoding: "utf8"
        }
    );

    return output
        .split(/\r?\n/)
        .filter(name =>
            /^aicoach-[0-9a-f-]{36}$/i.test(name.trim())
        );
}

async function waitForContainers(count, timeout = 3500) {

    const deadline = Date.now() + timeout;

    while (Date.now() < deadline) {

        if (activeContainers().length === count) {
            return;
        }

        await sleep(100);
    }

    throw new Error(
        `Expected ${count} containers, ` +
        `found ${activeContainers().length}`
    );
}

async function test(name, action) {

    try {

        await action();

        passed++;

        console.log(`PASS | ${name}`);

    } catch (error) {

        failed++;

        console.error(`FAIL | ${name}`);
        console.error(`       ${error.message}`);
    }
}

async function main() {

    assert.equal(
        process.env.AICOACH_QA_ISOLATED,
        "1",
        "QA isolation flag is required"
    );

    const response = await fetch(
        `${BASE_URL}/api/problems`
    );

    assert.equal(response.status, 200);

    const problems = await response.json();

    assert.ok(
        Array.isArray(problems) && problems.length > 0,
        "No public problems available"
    );

    problemId = problems[0].id;

    assert.ok(problemId);

    assert.equal(
        activeContainers().length,
        0,
        "Existing judge containers detected"
    );

    console.log("====================================");
    console.log("AICoach Server Capacity QA");
    console.log(`Problem ID: ${problemId}`);
    console.log("====================================");

    await test("Single execution", async () => {

        const result = await runCode(
            "print('single-ok')"
        );

        assert.equal(result.httpStatus, 200);
        assert.equal(result.status, "SUCCESS");

        assert.ok(
            result.output.includes("single-ok")
        );
    });

    await test("Two concurrent executions", async () => {

        const results = await Promise.all([
            runCode("import time; time.sleep(1); print(1)"),
            runCode("import time; time.sleep(1); print(2)")
        ]);

        for (const result of results) {

            assert.equal(result.httpStatus, 200);
            assert.equal(result.status, "SUCCESS");
        }
    });

    let batch = [];

    try {

        batch = [
            runCode("import time; time.sleep(2.5); print(1)"),
            runCode("import time; time.sleep(2.5); print(2)"),
            runCode("import time; time.sleep(2.5); print(3)")
        ];

        const completion = Promise.allSettled(batch);

        let observedThree = false;

        await test("Three simultaneous containers", async () => {

            await waitForContainers(3);

            observedThree = true;

            assert.equal(activeContainers().length, 3);
        });

        await test("Fourth concurrent request rejected", async () => {

            assert.ok(
                observedThree,
                "Three active containers were not confirmed"
            );

            const result = await runCode("print(4)");

            assert.equal(result.httpStatus, 503);
        });

        await test("First three executions complete", async () => {

            const results = await completion;

            for (const item of results) {

                assert.equal(item.status, "fulfilled");

                assert.equal(
                    item.value.httpStatus,
                    200
                );

                assert.equal(
                    item.value.status,
                    "SUCCESS"
                );
            }
        });

    } finally {

        await Promise.allSettled(batch);
    }

    await test("Normal completion releases capacity", async () => {

        await waitForContainers(0, 5000);

        const result = await runCode("print('recovered')");

        assert.equal(result.httpStatus, 200);
        assert.equal(result.status, "SUCCESS");
    });

    await test("Timeout releases capacity", async () => {

        const result = await runCode(
            "import time; time.sleep(10)"
        );

        assert.equal(result.httpStatus, 200);
        assert.equal(result.status, "TIME_LIMIT");

        await waitForContainers(0, 5000);

        const recovery = await runCode("print('ok')");

        assert.equal(recovery.status, "SUCCESS");
    });

    await test("Runtime error releases capacity", async () => {

        const result = await runCode(
            "raise RuntimeError('QA test')"
        );

        assert.equal(result.httpStatus, 200);
        assert.equal(result.status, "RUNTIME_ERROR");

        await waitForContainers(0, 5000);

        const recovery = await runCode("print('ok')");

        assert.equal(recovery.status, "SUCCESS");
    });

    await test("Output limit releases capacity", async () => {

        const result = await runCode(
            "print('x' * 20000)"
        );

        assert.equal(result.httpStatus, 200);
        assert.equal(result.status, "OUTPUT_LIMIT");

        await waitForContainers(0, 5000);

        const recovery = await runCode("print('ok')");

        assert.equal(recovery.status, "SUCCESS");
    });

    await test("No remaining judge containers", async () => {

        await waitForContainers(0, 5000);

        assert.equal(activeContainers().length, 0);
    });

    console.log("====================================");
    console.log(`Total: ${passed + failed}`);
    console.log(`Passed: ${passed}`);
    console.log(`Failed: ${failed}`);
    console.log("====================================");

    process.exitCode = failed > 0 ? 1 : 0;
}

main().catch(error => {

    console.error(error);

    process.exitCode = 1;
});