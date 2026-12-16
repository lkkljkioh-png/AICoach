import { test, expect } from '@playwright/test';
import { randomUUID } from 'node:crypto';

const API = 'http://localhost:8080/api';

const ADMIN_EMAIL = process.env.AICOACH_ADMIN_EMAIL;
const ADMIN_PASSWORD = process.env.AICOACH_QA_ADMIN_PASSWORD;

const solutions = {
    Python: 'a,b=map(int,input().split());print(a+b)',

    JavaScript: `
const fs = require('fs');
const [a,b] = fs.readFileSync(0,'utf8')
    .trim().split(/\\s+/).map(Number);
console.log(a+b);
`,

    Java: `
import java.util.Scanner;
public class Main {
    public static void main(String[] args) {
        Scanner sc = new Scanner(System.in);
        System.out.println(sc.nextInt()+sc.nextInt());
    }
}
`,

    C: `
#include <stdio.h>
int main(void) {
    int a,b;
    scanf("%d %d",&a,&b);
    printf("%d\\n",a+b);
    return 0;
}
`,

    'C++': `
#include <iostream>
int main() {
    int a,b;
    std::cin >> a >> b;
    std::cout << a+b << std::endl;
    return 0;
}
`
};

function createProblem() {

    return {
        title: `QA Admin Problem ${randomUUID()}`,
        level: 'EASY',
        category: '구현',
        time: 5,
        description: '두 정수를 입력받아 합을 출력하세요.',
        input: '3 5',
        output: '8',
        hint: '두 정수를 더하세요.',
        referenceSolution: solutions.Python,
        referenceSolutions: { ...solutions },

        testCases: [
            { input: '3 5', expectedOutput: '8' },
            { input: '10 20', expectedOutput: '30' },
            { input: '-4 7', expectedOutput: '3' },
            { input: '0 0', expectedOutput: '0' },
            { input: '-5 -3', expectedOutput: '-8' }
        ]
    };
}

test.describe('Admin QA', () => {

    test.skip(
        process.env.AICOACH_QA_ISOLATED !== '1',
        'QA 환경에서만 실행'
    );

    test.describe.configure({ mode: 'serial' });

    let admin, normal, anonymous;
    let problemId;

    test.beforeAll(async ({ playwright }) => {

        if (!ADMIN_EMAIL || !ADMIN_PASSWORD) {
            throw new Error('격리 QA 관리자 환경변수가 필요합니다.');
        }
        admin = await playwright.request.newContext();
        normal = await playwright.request.newContext();
        anonymous = await playwright.request.newContext();

        // 관리자 계정 로그인 시도
        const login = await admin.post(
            `${API}/auth/login`,
            {
                data: {
                    email: ADMIN_EMAIL,
                    password: ADMIN_PASSWORD
                }
            }
        );

        expect(login.status()).toBe(200);

        const state = await admin.storageState();

        expect(
            state.cookies.some(
                c => c.name === 'AICOACH_QA_SESSION'
            )
        ).toBe(true);

        // 일반 테스트 사용자 생성
        const email =
            `qa-admin-normal-${randomUUID()}@example.com`;

        const password = `Qa!${randomUUID()}`;

        const signup = await normal.post(
            `${API}/auth/signup`,
            {
                data: {
                    email,
                    password,
                    nickname: 'QA Normal', role: 'ADMIN'
                }
            }
        );

        expect(signup.status()).toBe(201);

        const normalLogin = await normal.post(
            `${API}/auth/login`,
            { data: { email, password } }
        );

        expect(normalLogin.status()).toBe(200);
    });

    test.afterAll(async () => {

        if (admin) await admin.dispose();
        if (normal) await normal.dispose();
        if (anonymous) await anonymous.dispose();
    });

    async function request(
        client, method, path, expected, data
    ) {

        const response = await client.fetch(
            `${API}${path}`,
            {
                method,
                ...(data === undefined ? {} : { data }),
                timeout: 180000
            }
        );

        expect(
            response.status(),
            `${method} ${path}`
        ).toBe(expected);

        if (expected === 200 || expected === 201) {
            return response.json();
        }
    }

    test('예약 이메일 보호 및 회원가입 권한 고정', async () => {
        const attempt = await anonymous.post(`${API}/auth/signup`, {
            data: {
                email: ` ${ADMIN_EMAIL.toUpperCase()} `,
                password: randomUUID(),
                nickname: 'QA Reserved'
            }
        });
        expect(attempt.status()).toBe(403);
        for (const [client, expected] of [[normal, false], [admin, true]]) {
            const me = await client.get(`${API}/auth/me`);
            expect(me.status()).toBe(200);
            const data = await me.json();
            expect(data.isAdmin).toBe(expected);
            expect(data.passwordHash).toBeUndefined();
            expect(data.password).toBeUndefined();
        }
    });

    test('관리자 API는 JSON 파싱 전에 인증 및 권한 확인', async () => {
        for (const [client, expected] of [[anonymous, 401], [normal, 403]]) {
            for (const operation of ['generate', 'save']) {
                const result = await client.post(`${API}/admin/problems/${operation}`, {
                    headers: { 'Content-Type': 'application/json' },
                    data: '{'
                });
                expect(result.status()).toBe(expected);
            }
        }
    });

    test('관리자 전용 메뉴와 직접 접근 제어', async ({ browser, baseURL }) => {
        for (const [client, heading] of [
            [anonymous, '로그인이 필요합니다.'],
            [normal, '접근할 수 없습니다.'],
            [admin, 'AI 문제 관리']
        ]) {
            const context = await browser.newContext({ baseURL, storageState: await client.storageState() });
            try {
                const page = await context.newPage();
                await page.goto('/admin/problems');
                await expect(page.getByRole('heading', { name: heading, exact: true })).toBeVisible();
                const link = page.locator('header a[href="/admin/problems"]');
                if (client === admin) {
                    await expect(link).toBeVisible();
                    await expect(link).toHaveAttribute('aria-current', 'page');
                    await page.setViewportSize({ width: 390, height: 844 });
                    await page.getByRole('button', { name: '메뉴', exact: true }).click();
                    await expect(link).toBeVisible();
                    await expect(page.locator('.ac-side-nav')).toContainText('ADMIN');
                } else {
                    await expect(link).toHaveCount(0);
                    await expect(page.locator('.admin-fields')).toHaveCount(0);
                }
            } finally {
                await context.close();
            }
        }
    });

    test('ADMIN-01: 관리자 접근 허용', async () => {

        const result = await request(
            admin, 'GET', '/admin/problems/access', 200
        );

        expect(result.admin).toBe(true);
    });

    test('ADMIN-02: 일반 사용자 접근 차단', async () => {

        await request(
            normal, 'GET', '/admin/problems/access', 403
        );
    });

    test('ADMIN-03: 비로그인 관리자 접근 차단', async () => {

        await request(
            anonymous, 'GET', '/admin/problems/access', 401
        );
    });

    test('ADMIN-04: 일반 사용자 문제 저장 차단', async () => {

        await request(
            normal,
            'POST',
            '/admin/problems/save',
            403,
            createProblem()
        );
    });

    test('ADMIN-05: 잘못된 문제 저장 차단', async () => {

        await request(
            admin,
            'POST',
            '/admin/problems/save',
            400,
            {
                ...createProblem(),
                title: ''
            }
        );
    });

    test('ADMIN-06: 정답 코드 검증 실패 차단', async () => {

        test.setTimeout(240000);

        const problem = createProblem();

        problem.referenceSolution = 'print(-999)';
        problem.referenceSolutions.Python = 'print(-999)';

        await request(
            admin,
            'POST',
            '/admin/problems/save',
            422,
            problem
        );
    });

    test('ADMIN-07: 5개 언어 검증 후 문제 저장', async () => {

        test.setTimeout(240000);

        const result = await request(
            admin,
            'POST',
            '/admin/problems/save',
            200,
            createProblem()
        );

        expect(result.validationStatus).toBe('ACCEPTED');
        expect(result.passed).toBe(25);
        expect(result.total).toBe(25);
        expect(result.published).toBe(false);

        problemId = result.problemId;

        expect(problemId).toBeGreaterThan(0);
    });

    test('ADMIN-08: 미공개 문제 목록 노출 차단', async () => {

        const problems = await request(
            normal, 'GET', '/problems', 200
        );

        expect(
            problems.some(p => p.id === problemId)
        ).toBe(false);
    });

    test('ADMIN-09: 미공개 문제 상세 접근 차단', async () => {

        await request(
            normal,
            'GET',
            `/problems/${problemId}`,
            404
        );
    });

    test('ADMIN-10: 일반 사용자 문제 공개 차단', async () => {

        await request(
            normal,
            'PATCH',
            `/admin/problems/${problemId}/publish`,
            403
        );
    });

    test('ADMIN-11: 관리자 문제 공개', async () => {

        const result = await request(
            admin,
            'PATCH',
            `/admin/problems/${problemId}/publish`,
            200
        );

        expect(result.published).toBe(true);
        expect(result.validationStatus).toBe('PUBLISHED');
    });

    test('ADMIN-12: 공개 문제 목록 표시', async () => {

        const problems = await request(
            normal, 'GET', '/problems', 200
        );

        expect(
            problems.some(p => p.id === problemId)
        ).toBe(true);
    });

    test('ADMIN-13: 공개 문제 상세 조회', async () => {

        const result = await request(
            normal,
            'GET',
            `/problems/${problemId}`,
            200
        );

        expect(result.id).toBe(problemId);
    });

    test('ADMIN-14: 공개 문제 실제 채점', async () => {

        test.setTimeout(120000);

        const result = await request(
            normal,
            'POST',
            `/problems/${problemId}/submit`,
            200,
            {
                language: 'Python',
                code: solutions.Python
            }
        );

        expect(result.status).toBe('ACCEPTED');
        expect(result.passed).toBe(5);
        expect(result.total).toBe(5);
    });

    test('ADMIN-15: 중복 공개 요청 처리', async () => {

        const result = await request(
            admin,
            'PATCH',
            `/admin/problems/${problemId}/publish`,
            200
        );

        expect(result.published).toBe(true);
    });

    test('ADMIN-16: 존재하지 않는 문제 공개 차단', async () => {

        await request(
            admin,
            'PATCH',
            '/admin/problems/99999999/publish',
            404
        );
    });

    test('ADMIN-17: 관리자 개인 문제 저장 한도 제외', async () => {

        const result = await request(
            admin,
            'GET',
            '/learning/personalized-problems/quota',
            200
        );

        expect(result.unlimited).toBe(true);
        expect(result.maxProblems).toBeNull();
    });
});