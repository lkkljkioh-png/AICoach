import assert from "node:assert/strict";

const BASE_URL = "http://localhost:8080";
const ORIGIN = "http://localhost:5173";

let passed = 0;
let failed = 0;

async function request(path, body) {

    const response = await fetch(
        `${BASE_URL}${path}`,
        {
            method: "POST",

            headers: {
                "Content-Type": "application/json",
                "Origin": ORIGIN
            },

            body: JSON.stringify(body),

            signal: AbortSignal.timeout(15000)
        }
    );

    await response.text();

    return response.status;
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

async function verifyLimit(
    name,
    path,
    body,
    limit
) {

    const statuses = [];

    for (let i = 0; i <= limit; i++) {

        const status = await request(path, body);

        statuses.push(status);

        console.log(
            `${name} ${i + 1}/${limit + 1}: HTTP ${status}`
        );
    }

    await test(
        `${name}: requests within limit`,
        async () => {

            for (const status of statuses.slice(0, limit)) {

                assert.ok(
                    [400, 401, 422].includes(status),
                    `Unexpected HTTP status: ${status}`
                );
            }
        }
    );

    await test(
        `${name}: excessive request blocked`,
        async () => {

            assert.equal(
                statuses[limit],
                429
            );
        }
    );

    await test(
        `${name}: continued excessive request blocked`,
        async () => {

            const status = await request(path, body);

            assert.equal(status, 429);
        }
    );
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

    const problemId = problems[0].id;

    console.log("====================================");
    console.log("AICoach API Rate Limit QA");
    console.log(`Problem ID: ${problemId}`);
    console.log("====================================");

    // -------------------------------------
    // Login: 10 requests per minute
    // -------------------------------------

    await verifyLimit(
        "Login",
        "/api/auth/login",
        {},
        10
    );

    // -------------------------------------
    // Signup: 5 requests per 10 minutes
    // Invalid request prevents account creation
    // -------------------------------------

    await verifyLimit(
        "Signup",
        "/api/auth/signup",
        {},
        5
    );

    // -------------------------------------
    // Code execution: 30 requests per minute
    // Invalid language prevents Docker execution
    // -------------------------------------

    await verifyLimit(
        "Code execution",
        `/api/problems/${problemId}/run`,
        {
            language: "INVALID_LANGUAGE",
            code: "print(1)",
            learningMode: "DIRECT"
        },
        30
    );

    // -------------------------------------
    // Read-only API remains available
    // -------------------------------------

    await test(
        "Public problem API remains available",
        async () => {

            const response = await fetch(
                `${BASE_URL}/api/problems`
            );

            assert.equal(response.status, 200);

            await response.text();
        }
    );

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