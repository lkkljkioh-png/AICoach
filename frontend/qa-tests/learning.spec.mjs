import { test, expect } from '@playwright/test';
import { randomUUID } from 'node:crypto';

const API = 'http://localhost:8080/api';
const SESSION = '/ai-learning/sessions';

const correct =
    'a,b=map(int,input().split());print(a+b)';

const wrong = 'print(-999)';

const javascriptCorrect = `
const fs = require('fs');
const [a,b] = fs.readFileSync(0,'utf8')
    .trim().split(/\\s+/).map(Number);
console.log(a+b);
`;

test.describe('Learning statistics and AI session QA', () => {

    test.skip(
        process.env.AICOACH_QA_ISOLATED !== '1',
        'QA 전용 환경에서만 실행'
    );

    test.describe.configure({ mode: 'serial' });

    let A, B, anonymous;
    let sessionId;

    async function createUser(playwright) {

        const client =
            await playwright.request.newContext();

        const email =
            `qa-learning-${randomUUID()}@example.com`;

        const password = `Qa!${randomUUID()}`;

        const signup = await client.post(
            `${API}/auth/signup`,
            {
                data: {
                    email,
                    password,
                    nickname: 'QA Learning'
                }
            }
        );

        expect(signup.status()).toBe(201);

        const login = await client.post(
            `${API}/auth/login`,
            { data: { email, password } }
        );

        expect(login.status()).toBe(200);

        const state = await client.storageState();

        expect(
            state.cookies.some(
                c => c.name === 'AICOACH_QA_SESSION'
            )
        ).toBe(true);

        return client;
    }

    test.beforeAll(async ({ playwright }) => {

        A = await createUser(playwright);
        B = await createUser(playwright);

        anonymous =
            await playwright.request.newContext();
    });

    test.afterAll(async () => {

        if (A) await A.dispose();
        if (B) await B.dispose();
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
                timeout: 90000
            }
        );

        expect(
            response.status(),
            `${method} ${path}: ${await response.text()}`
        ).toBe(expected);

        if (expected === 200 || expected === 201) {
            return response.json();
        }
    }

    async function submit(language, code) {

        return request(
            A,
            'POST',
            '/problems/1/submit',
            200,
            { language, code }
        );
    }

    async function dashboard(client = A) {

        return request(
            client,
            'GET',
            '/learning/dashboard',
            200
        );
    }

    // ==========================================
    // 1. 학습 통계 초기 상태
    // ==========================================

    test('STAT-01: 신규 사용자 통계 초기화', async () => {

        const result = await dashboard();

        expect(result.totalSubmissions).toBe(0);
        expect(result.solvedProblems).toBe(0);
        expect(result.accuracy).toBe(0);
        expect(result.activeDays).toBe(0);
        expect(result.languages).toEqual([]);
    });

    test('STAT-02: 최근 7일 활동 초기화', async () => {

        const result = await dashboard();

        expect(result.dailyActivity).toHaveLength(7);

        for (const day of result.dailyActivity) {
            expect(day.total).toBe(0);
            expect(day.accepted).toBe(0);
        }
    });

    // ==========================================
    // 2. 제출 기록 및 통계 정확성
    // ==========================================

    test('STAT-03: 첫 정답 제출 통계', async () => {

        test.setTimeout(120000);

        const result = await submit('Python', correct);

        expect(result.status).toBe('ACCEPTED');

        const stats = await dashboard();

        expect(stats.totalSubmissions).toBe(1);
        expect(stats.solvedProblems).toBe(1);
        expect(stats.accuracy).toBe(100);
    });

    test('STAT-04: 오답 제출 후 정답률', async () => {

        test.setTimeout(120000);

        const result = await submit('Python', wrong);

        expect(result.status).toBe('WRONG_ANSWER');

        const stats = await dashboard();

        expect(stats.totalSubmissions).toBe(2);
        expect(stats.solvedProblems).toBe(1);
        expect(stats.accuracy).toBe(50);
    });

    test('STAT-05: 동일 문제 중복 해결 집계', async () => {

        test.setTimeout(120000);

        await submit('Python', correct);

        const stats = await dashboard();

        expect(stats.totalSubmissions).toBe(3);
        expect(stats.solvedProblems).toBe(1);
        expect(stats.accuracy).toBe(67);
    });

    test('STAT-06: 다른 언어 제출 집계', async () => {

        test.setTimeout(120000);

        const result = await submit(
            'JavaScript',
            javascriptCorrect
        );

        expect(result.status).toBe('ACCEPTED');

        const stats = await dashboard();

        expect(stats.totalSubmissions).toBe(4);
        expect(stats.solvedProblems).toBe(1);
        expect(stats.accuracy).toBe(75);
    });

    test('STAT-07: Python 언어별 통계 정확성', async () => {

        const stats = await dashboard();

        const python = stats.languages.find(
            item => item.language === 'Python'
        );

        expect(python.total).toBe(3);
        expect(python.accepted).toBe(2);
        expect(python.failed).toBe(1);
        expect(python.accuracy).toBe(67);
        expect(python.solvedProblems).toBe(1);
    });

    test('STAT-08: JavaScript 언어별 통계', async () => {

        const stats = await dashboard();

        const js = stats.languages.find(
            item => item.language === 'JavaScript'
        );

        expect(js.total).toBe(1);
        expect(js.accepted).toBe(1);
        expect(js.failed).toBe(0);
        expect(js.accuracy).toBe(100);
    });

    test('STAT-09: 일별 활동 정확성', async () => {

        const stats = await dashboard();

        const total = stats.dailyActivity.reduce(
            (sum, day) => sum + day.total, 0
        );

        const accepted = stats.dailyActivity.reduce(
            (sum, day) => sum + day.accepted, 0
        );

        expect(total).toBe(4);
        expect(accepted).toBe(3);
        expect(stats.activeDays).toBeGreaterThanOrEqual(1);
        expect(stats.activeDays).toBeLessThanOrEqual(2);
    });

    test('STAT-10: 사용자 간 통계 분리', async () => {

        const stats = await dashboard(B);

        expect(stats.totalSubmissions).toBe(0);
        expect(stats.solvedProblems).toBe(0);
        expect(stats.accuracy).toBe(0);
    });

    test('STAT-11: 비로그인 통계 접근 차단', async () => {

        await request(
            anonymous,
            'GET',
            '/learning/dashboard',
            401
        );
    });

    // ==========================================
    // 3. 학습 추천
    // ==========================================

    test('LEARN-01: 학습 추천 조회', async () => {

        const result = await request(
            A,
            'GET',
            '/learning/recommendations',
            200
        );

        expect(
            ['EASY', 'MEDIUM', 'HARD']
        ).toContain(result.recommendedLevel);

        expect(typeof result.insight).toBe('string');
    });

    test('LEARN-02: 비로그인 추천 접근 차단', async () => {

        await request(
            anonymous,
            'GET',
            '/learning/recommendations',
            401
        );
    });

    // ==========================================
    // 4. AI 학습 세션
    // ==========================================

    const sessionData = {
        problemId: 1,
        language: 'Python',
        instruction: '두 정수의 합을 계산한다.',
        action: 'generate',
        originalCode: wrong
    };

    test('SESSION-01: AI 학습 세션 생성', async () => {

        const result = await request(
            A,
            'POST',
            SESSION,
            200,
            sessionData
        );

        expect(result.status).toBe('CREATED');

        sessionId = result.id;

        expect(sessionId).toBeGreaterThan(0);
    });

    test('SESSION-02: 원본 코드 복구', async () => {

        const result = await request(
            A,
            'GET',
            `${SESSION}/${sessionId}`,
            200
        );

        expect(result.originalCode).toBe(wrong);
        expect(result.problemId).toBe(1);
        expect(result.language).toBe('Python');
    });

    test('SESSION-03: 수정 코드 저장', async () => {

        const result = await request(
            A,
            'PUT',
            `${SESSION}/${sessionId}`,
            200,
            { revisedCode: correct }
        );

        expect(result.status).toBe('SAVED');
    });

    test('SESSION-04: 수정 코드 복구 및 원본 보존', async () => {

        const result = await request(
            A,
            'GET',
            `${SESSION}/${sessionId}`,
            200
        );

        expect(result.originalCode).toBe(wrong);
        expect(result.revisedCode).toBe(correct);
    });

    test('SESSION-05: 다른 사용자 조회 차단', async () => {

        await request(
            B,
            'GET',
            `${SESSION}/${sessionId}`,
            404
        );
    });

    test('SESSION-06: 다른 사용자 수정 차단', async () => {

        await request(
            B,
            'PUT',
            `${SESSION}/${sessionId}`,
            404,
            { revisedCode: 'print(999)' }
        );
    });

    test('SESSION-07: 다른 사용자 비교 채점 차단', async () => {

        await request(
            B,
            'POST',
            `${SESSION}/${sessionId}/compare`,
            404,
            { revisedCode: correct }
        );
    });

    test('SESSION-08: 원본과 수정 코드 비교 채점', async () => {

        test.setTimeout(120000);

        const result = await request(
            A,
            'POST',
            `${SESSION}/${sessionId}/compare`,
            200,
            { revisedCode: correct }
        );

        expect(
            result.originalResult.status
        ).toBe('WRONG_ANSWER');

        expect(
            result.revisedResult.status
        ).toBe('ACCEPTED');

        expect(result.revisedResult.passed).toBe(3);
        expect(result.originalCode).toBe(wrong);
        expect(result.revisedCode).toBe(correct);
    });

    test('SESSION-09: 비교 채점 시 일반 제출 기록 미생성', async () => {

        const stats = await dashboard();

        expect(stats.totalSubmissions).toBe(4);
        expect(stats.accuracy).toBe(75);
    });

    test('SESSION-10: 빈 수정 코드 비교 차단', async () => {

        await request(
            A,
            'POST',
            `${SESSION}/${sessionId}/compare`,
            400,
            { revisedCode: '' }
        );
    });

    test('SESSION-11: 비로그인 세션 접근 차단', async () => {

        await request(
            anonymous,
            'GET',
            `${SESSION}/${sessionId}`,
            401
        );
    });

    // ==========================================
    // 5. AI 세션 입력 예외 처리
    // ==========================================

    const invalidSessions = [
        {
            name: '빈 프롬프트',
            data: { instruction: '' }
        },
        {
            name: '프롬프트 길이 초과',
            data: { instruction: 'x'.repeat(2001) }
        },
        {
            name: '빈 원본 코드',
            data: { originalCode: '' }
        },
        {
            name: '원본 코드 길이 초과',
            data: { originalCode: 'x'.repeat(12001) }
        },
        {
            name: '잘못된 요청 유형',
            data: { action: 'INVALID' }
        },
        {
            name: '지원하지 않는 언어',
            data: { language: 'INVALID' }
        },
        {
            name: 'null 언어',
            data: { language: null }
        },
        {
            name: 'null 문제 ID',
            data: { problemId: null }
        }
    ];

    for (const item of invalidSessions) {

        test(`SESSION-VAL: ${item.name} 차단`, async () => {

            await request(
                A,
                'POST',
                SESSION,
                400,
                {
                    ...sessionData,
                    ...item.data
                }
            );
        });
    }

    test('SESSION-12: 존재하지 않는 문제 차단', async () => {

        await request(
            A,
            'POST',
            SESSION,
            404,
            {
                ...sessionData,
                problemId: 99999999
            }
        );
    });
});