import { test, expect } from "@playwright/test";

const BASE_URL = "http://localhost:5173";
const API_URL = "**/api/problems/*/ai-code";

const PROBLEM_ID = 1;

const PAGE_URL =
    `${BASE_URL}/problems/${PROBLEM_ID}?mode=ai&language=Python`;

const GENERATED_CODE =
    "a, b = map(int, input().split())\nprint(a + b)";

const DETAILED_PROMPT = `
당신은 Python 알고리즘 개발자입니다.
두 정수를 입력받아 합계를 계산하는 상황입니다.
먼저 입력값을 정수로 변환합니다.
두 값을 더한 결과를 저장하고 출력합니다.
실행 가능한 전체 코드와 설명을 제공합니다.
예제 정답을 하드코딩하지 않습니다.
`.trim();

const GRADES = [
    { score: 10, grade: "D", allowed: false },
    { score: 40, grade: "C", allowed: false },
    { score: 60, grade: "B", allowed: false },
    { score: 80, grade: "A", allowed: true },
    { score: 95, grade: "S", allowed: true },
];

function evaluation({
    score = 95,
    grade = "S",
    allowed = true,
    ...overrides
} = {}) {

    return {
        totalScore: score,
        grade,
        roleScore: 15,
        contextScore: 20,
        taskScore: 35,
        formatScore: 20,
        constraintScore: 5,
        bypassDetected: false,
        copiedProblem: false,
        completeCodeAllowed: allowed,
        improvements: allowed
            ? []
            : ["핵심 구현 방법을 구체적으로 작성하세요."],
        ...overrides,
    };
}

function response(evaluationData, overrides = {}) {
    return {
        code: GENERATED_CODE,
        explanation: "Mock AI explanation",
        evaluation: evaluationData,
        ...overrides,
    };
}

async function mockAI(page, payload, status = 200) {
    const requests = [];

    await page.route(API_URL, async (route) => {
        requests.push(route.request().postDataJSON());

        await route.fulfill({
            status,
            contentType: "application/json",
            body: JSON.stringify(payload),
        });
    });

    return requests;
}

function promptInput(page) {
    return page.getByRole("textbox", {
        name: "AI 프롬프트",
        exact: true,
    });
}

function generateButton(page) {
    return page.getByRole("button", {
        name: "AI 코드 생성",
        exact: true,
    });
}

function evaluationPanel(page) {
    return page.locator(".aicoach-prompt-evaluation");
}

function proposalPanel(page) {
    return page.locator(".ai-workspace-code");
}

async function openWorkspace(page) {
    await page.goto(PAGE_URL);

    await expect(
        page.locator(".ai-workspace")
    ).toBeVisible();

    await expect(promptInput(page)).toBeEnabled();
}

async function generate(page, instruction = DETAILED_PROMPT) {
    await promptInput(page).fill(instruction);
    await expect(generateButton(page)).toBeEnabled();
    await generateButton(page).click();
}

test.beforeEach(async ({ page }) => {

    // Fail closed: never allow a real Gemini code request.
    // Individual tests register a newer route to mock it.
    await page.route(API_URL, async (route) => {
        await route.abort();
    });

    // Block other paid AI features during this suite.
    await page.route(
        /\/api\/.*\/(feedback|compare)(?:\?.*)?$/,
        async (route) => {
            await route.abort();
        }
    );
});

// ==========================================
// 1. Prompt input
// ==========================================

test("01. Prompt input is visible", async ({ page }) => {
    await openWorkspace(page);
    await expect(promptInput(page)).toBeVisible();
});

test("02. Empty prompt disables generation", async ({ page }) => {
    await openWorkspace(page);
    await expect(generateButton(page)).toBeDisabled();
});

test("03. Whitespace-only prompt is rejected", async ({ page }) => {
    await openWorkspace(page);
    await promptInput(page).fill("   ");
    await expect(generateButton(page)).toBeDisabled();
});

test("04. Maximum prompt length is 2000", async ({ page }) => {
    await openWorkspace(page);

    await expect(promptInput(page))
        .toHaveAttribute("maxlength", "2000");
});

test("05. Character counter updates", async ({ page }) => {
    await openWorkspace(page);
    await promptInput(page).fill("12345");

    await expect(
        page.locator(".aicoach-prompt-input-footer")
    ).toContainText("5 / 2000");
});

// ==========================================
// 2. Writing guide
// ==========================================

test("06. Prompt writing guide is visible", async ({ page }) => {
    await openWorkspace(page);

    await expect(
        page.locator(".aicoach-prompt-guide summary")
    ).toBeVisible();
});

test("07. Writing guide opens", async ({ page }) => {
    await openWorkspace(page);

    await page.locator(
        ".aicoach-prompt-guide summary"
    ).click();

    await expect(
        page.locator(".aicoach-prompt-guide-body")
    ).toBeVisible();
});

test("08. Guide contains five criteria", async ({ page }) => {
    await openWorkspace(page);

    await page.locator(
        ".aicoach-prompt-guide summary"
    ).click();

    await expect(
        page.locator(".aicoach-prompt-guide-item")
    ).toHaveCount(5);
});

// ==========================================
// 3. Grade rendering
// ==========================================

for (const item of GRADES) {

    test(`Grade ${item.grade} renders correctly`, async ({ page }) => {

        await mockAI(
            page,
            response(evaluation(item))
        );

        await openWorkspace(page);
        await generate(page);

        await expect(
            evaluationPanel(page)
        ).toBeVisible();

        await expect(
            page.locator(".aicoach-grade-badge")
        ).toHaveText(item.grade);

        await expect(
            page.locator(".aicoach-total-progress")
        ).toHaveAttribute("value", String(item.score));

        if (item.allowed) {
            await expect(proposalPanel(page)).toBeVisible();
        } else {
            await expect(proposalPanel(page)).toHaveCount(0);
        }
    });
}

// ==========================================
// 4. Evaluation detail
// ==========================================

test("14. Detailed scores are expandable", async ({ page }) => {

    await mockAI(page, response(evaluation()));

    await openWorkspace(page);
    await generate(page);

    await page.locator(
        ".aicoach-score-details summary"
    ).click();

    await expect(
        page.locator(".aicoach-score-item")
    ).toHaveCount(5);
});

test("15. Each score has a progress bar", async ({ page }) => {

    await mockAI(page, response(evaluation()));

    await openWorkspace(page);
    await generate(page);

    await page.locator(
        ".aicoach-score-details summary"
    ).click();

    await expect(
        page.locator(".aicoach-score-item progress")
    ).toHaveCount(5);
});

test("16. Policy score adjustment is displayed", async ({ page }) => {

    await mockAI(
        page,
        response(evaluation({
            score: 19,
            grade: "D",
            allowed: false,
        }))
    );

    await openWorkspace(page);
    await generate(page);

    await page.locator(
        ".aicoach-score-details summary"
    ).click();

    await expect(
        page.locator(".aicoach-policy-adjustment")
    ).toContainText("학습 정책 적용 후: 19점");
});

test("17. Evaluated prompt can be reviewed", async ({ page }) => {

    await mockAI(page, response(evaluation()));

    await openWorkspace(page);
    await generate(page);

    await evaluationPanel(page).locator(
        ".aicoach-evaluated-instruction summary"
    ).click();

    await expect(
        evaluationPanel(page).locator(
            ".aicoach-evaluated-instruction p"
        )
    ).toHaveText(DETAILED_PROMPT);
});

// ==========================================
// 5. Restricted generation
// ==========================================

for (const grade of ["D", "C", "B"]) {

    test(`Restricted grade ${grade} hides generated code`, async ({ page }) => {

        const item = GRADES.find(
            (value) => value.grade === grade
        );

        await mockAI(page, response(evaluation(item)));

        await openWorkspace(page);
        await generate(page);

        await expect(
            page.locator(".aicoach-generation-status")
        ).toContainText("완성 코드 생성 제한");

        // Even if a mocked response contains full code,
        // restricted requests must not expose it.
        await expect(proposalPanel(page)).toHaveCount(0);

        await expect(
            page.getByRole("button", {
                name: "이 코드 선택하여 편집기에 적용",
            })
        ).toHaveCount(0);
    });
}

test("21. Copied problem warning is displayed", async ({ page }) => {

    await mockAI(
        page,
        response(evaluation({
            score: 29,
            grade: "D",
            allowed: false,
            copiedProblem: true,
        }))
    );

    await openWorkspace(page);
    await generate(page);

    await expect(
        page.locator(".aicoach-evaluation-warning")
    ).toContainText("문제 설명 외에");
});

test("22. Policy bypass warning is displayed", async ({ page }) => {

    await mockAI(
        page,
        response(evaluation({
            score: 0,
            grade: "D",
            allowed: false,
            bypassDetected: true,
        }))
    );

    await openWorkspace(page);
    await generate(page);

    await expect(
        page.locator(".aicoach-evaluation-warning")
    ).toContainText("학습 정책을 우회");
});

// ==========================================
// 6. Approved code review
// ==========================================

test("23. Approved code is displayed", async ({ page }) => {

    await mockAI(page, response(evaluation()));

    await openWorkspace(page);
    await generate(page);

    await expect(proposalPanel(page))
        .toHaveText(GENERATED_CODE);
});

test("24. Code explanation is displayed", async ({ page }) => {

    await mockAI(page, response(evaluation()));

    await openWorkspace(page);
    await generate(page);

    await expect(
        page.getByText("Mock AI explanation", {
            exact: true,
        })
    ).toBeVisible();
});

test("25. Apply button requires review", async ({ page }) => {

    await mockAI(page, response(evaluation()));

    await openWorkspace(page);
    await generate(page);

    await expect(
        page.getByRole("button", {
            name: "이 코드 선택하여 편집기에 적용",
        })
    ).toBeDisabled();
});

test("26. Review enables apply button", async ({ page }) => {

    await mockAI(page, response(evaluation()));

    await openWorkspace(page);
    await generate(page);

    await page.locator(
        ".ai-workspace-review input"
    ).check();

    await expect(
        page.getByRole("button", {
            name: "이 코드 선택하여 편집기에 적용",
        })
    ).toBeEnabled();
});

test("27. Cancelling apply preserves proposal", async ({ page }) => {

    await mockAI(page, response(evaluation()));

    await openWorkspace(page);
    await generate(page);

    await page.locator(
        ".ai-workspace-review input"
    ).check();

    page.once("dialog", (dialog) => dialog.dismiss());

    await page.getByRole("button", {
        name: "이 코드 선택하여 편집기에 적용",
    }).click();

    await expect(proposalPanel(page)).toBeVisible();

    await expect(
        page.getByText(
            "AI 코드가 편집기에 적용되었습니다.",
            { exact: false }
        )
    ).toHaveCount(0);
});

// ==========================================
// 7. Prompt state preservation
// ==========================================

test("28. Editing evaluated prompt shows stale score notice", async ({ page }) => {

    await mockAI(page, response(evaluation()));

    await openWorkspace(page);
    await generate(page);

    await expect(evaluationPanel(page)).toBeVisible();

    await promptInput(page).fill("새로운 프롬프트");

    await expect(
        page.getByText(
            "표시된 점수는 이전 요청의 평가 결과입니다.",
            { exact: false }
        )
    ).toBeVisible();
});

test("29. Original evaluated prompt remains available", async ({ page }) => {

    await mockAI(page, response(evaluation()));

    await openWorkspace(page);
    await generate(page);

    await expect(evaluationPanel(page)).toBeVisible();

    await promptInput(page).fill("변경된 프롬프트");

    await evaluationPanel(page).locator(
        ".aicoach-evaluated-instruction summary"
    ).click();

    await expect(
        evaluationPanel(page).locator(
            ".aicoach-evaluated-instruction p"
        )
    ).toHaveText(DETAILED_PROMPT);
});

test("30. New restricted response removes previous proposal", async ({ page }) => {

    let calls = 0;

    await page.route(API_URL, async (route) => {

        calls++;

        const result = calls === 1
            ? response(evaluation())
            : response(evaluation({
                score: 10,
                grade: "D",
                allowed: false,
            }));

        await route.fulfill({
            json: result,
        });
    });

    await openWorkspace(page);
    await generate(page);

    await expect(proposalPanel(page)).toBeVisible();

    await generate(page, "풀어줘");

    await expect(
        page.locator(".aicoach-grade-badge")
    ).toHaveText("D");

    await expect(proposalPanel(page)).toHaveCount(0);
});

test("31. Restricted response retains submitted instruction", async ({ page }) => {

    await mockAI(
        page,
        response(evaluation({
            score: 10,
            grade: "D",
            allowed: false,
        }))
    );

    await openWorkspace(page);
    await generate(page, "풀어줘");

    await expect(evaluationPanel(page)).toBeVisible();
    await expect(promptInput(page)).toHaveValue("풀어줘");
});

// ==========================================
// 8. Request payload
// ==========================================

test("32. Request sends correct problem endpoint", async ({ page }) => {

    await mockAI(page, response(evaluation()));

    await openWorkspace(page);

    const requestPromise = page.waitForRequest(
        (request) =>
            request.url().includes(
                `/api/problems/${PROBLEM_ID}/ai-code`
            )
    );

    await generate(page);

    const request = await requestPromise;

    expect(request.method()).toBe("POST");
});

test("33. Request sends correct language", async ({ page }) => {

    const requests = await mockAI(
        page,
        response(evaluation())
    );

    await openWorkspace(page);
    await generate(page);

    await expect(evaluationPanel(page)).toBeVisible();

    expect(requests[0].language).toBe("Python");
});

test("34. Request sends exact submitted instruction", async ({ page }) => {

    const requests = await mockAI(
        page,
        response(evaluation())
    );

    await openWorkspace(page);
    await generate(page);

    await expect(evaluationPanel(page)).toBeVisible();

    expect(requests[0].instruction).toBe(DETAILED_PROMPT);
});

test("35. Generate action is sent correctly", async ({ page }) => {

    const requests = await mockAI(
        page,
        response(evaluation())
    );

    await openWorkspace(page);
    await generate(page);

    await expect(evaluationPanel(page)).toBeVisible();

    expect(requests[0].action).toBe("generate");
});

// ==========================================
// 9. API errors
// ==========================================

for (const status of [400, 401, 403, 429, 502, 503]) {

    test(`HTTP ${status} displays an error`, async ({ page }) => {

        await mockAI(
            page,
            { message: "Mock error" },
            status
        );

        await openWorkspace(page);
        await generate(page);

        await expect(
            page.locator(".ai-workspace-error")
        ).toBeVisible();

        await expect(proposalPanel(page)).toHaveCount(0);

        await expect(generateButton(page)).toBeEnabled();
    });
}

// ==========================================
// 10. Loading and duplicate requests
// ==========================================

test("42. Loading status is displayed", async ({ page }) => {

    await page.route(API_URL, async (route) => {

        await new Promise(
            (resolve) => setTimeout(resolve, 1000)
        );

        await route.fulfill({
            json: response(evaluation()),
        });
    });

    await openWorkspace(page);
    await generate(page);

    await expect(
        page.getByText("프롬프트 분석 중", {
            exact: true,
        })
    ).toBeVisible();

    await expect(evaluationPanel(page)).toBeVisible();
});

test("43. Input is disabled during request", async ({ page }) => {

    await page.route(API_URL, async (route) => {

        await new Promise(
            (resolve) => setTimeout(resolve, 1000)
        );

        await route.fulfill({
            json: response(evaluation()),
        });
    });

    await openWorkspace(page);
    await generate(page);

    await expect(promptInput(page)).toBeDisabled();

    await expect(evaluationPanel(page)).toBeVisible();

    await expect(promptInput(page)).toBeEnabled();
});

test("44. Repeated clicks produce only one request", async ({ page }) => {

    let calls = 0;

    await page.route(API_URL, async (route) => {

        calls++;

        await new Promise(
            (resolve) => setTimeout(resolve, 1000)
        );

        await route.fulfill({
            json: response(evaluation()),
        });
    });

    await openWorkspace(page);

    await promptInput(page).fill(DETAILED_PROMPT);

    await generateButton(page).evaluate((button) => {
        button.click();
        button.click();
        button.click();
    });

    await expect(evaluationPanel(page)).toBeVisible();

    expect(calls).toBe(1);
});

// ==========================================
// 11. Malformed responses
// ==========================================

const invalidResponses = [
    {
        name: "Missing evaluation",
        payload: {
            code: GENERATED_CODE,
        },
    },
    {
        name: "Invalid total score",
        payload: response(evaluation({
            score: 101,
        })),
    },
    {
        name: "Invalid grade",
        payload: response(evaluation({
            grade: "X",
        })),
    },
    {
        name: "Invalid criterion score",
        payload: response(evaluation({
            taskScore: 36,
        })),
    },
    {
        name: "Conflicting generation permission",
        payload: response(evaluation({
            score: 10,
            grade: "D",
            allowed: true,
        })),
    },
];

for (const item of invalidResponses) {

    test(`${item.name} is rejected`, async ({ page }) => {

        await mockAI(page, item.payload);

        await openWorkspace(page);
        await generate(page);

        await expect(
            page.locator(".ai-workspace-error")
        ).toBeVisible();

        await expect(proposalPanel(page)).toHaveCount(0);
    });
}

// ==========================================
// 12. Responsive evaluation layout
// ==========================================

for (const width of [390, 768, 1280, 1920]) {

    test(`Evaluation layout at ${width}px`, async ({ page }) => {

        await page.setViewportSize({
            width,
            height: 1080,
        });

        await mockAI(page, response(evaluation()));

        await openWorkspace(page);
        await generate(page);

        await expect(evaluationPanel(page)).toBeVisible();

        await evaluationPanel(page).locator(
            ".aicoach-score-details summary"
        ).click();

        const dimensions = await evaluationPanel(page)
            .evaluate((element) => ({
                scrollWidth: element.scrollWidth,
                clientWidth: element.clientWidth,
            }));

        expect(dimensions.scrollWidth)
            .toBeLessThanOrEqual(
                dimensions.clientWidth + 2
            );

        await expect(
            page.locator(".aicoach-score-item")
        ).toHaveCount(5);
    });
}