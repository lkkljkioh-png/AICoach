import { test, expect } from '@playwright/test';
import { randomUUID } from 'node:crypto';

const API = 'http://localhost:8080/api';

test.describe('AI security QA', () => {

    test.skip(
        process.env.AICOACH_QA_ISOLATED !== '1',
        'QA 전용 환경에서만 실행'
    );

    let client;
    let anonymous;

    test.beforeAll(async ({ playwright }) => {

        anonymous = await playwright.request.newContext();

        client = await playwright.request.newContext();

        const email = `qa-ai-sec-${randomUUID()}@example.com`;
        const password = `Qa!${randomUUID()}`;

        const signup = await client.post(
            `${API}/auth/signup`,
            {
                data: {
                    email,
                    password,
                    nickname: 'QA AI SEC'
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
                cookie =>
                    cookie.name === 'AICOACH_QA_SESSION'
            )
        ).toBe(true);
    });

    test.afterAll(async () => {

        if (client) await client.dispose();
        if (anonymous) await anonymous.dispose();
    });

    async function post(context, path, data, status) {

        const response = await context.post(
            `${API}${path}`,
            {
                data,
                timeout: 15000
            }
        );

        expect(response.status()).toBe(status);
    }

    test('AI-SEC-01: 비로그인 코드 생성 차단', async () => {

        await post(anonymous, '/problems/1/ai-code', {
            language: 'Python',
            instruction: '두 정수의 합을 구하는 코드 작성',
            currentCode: '',
            judgeOutput: '',
            action: 'generate'
        }, 401);
    });

    test('AI-SEC-02: 비로그인 피드백 차단', async () => {

        await post(anonymous, '/problems/1/feedback', {
            language: 'Python',
            code: 'print(1)'
        }, 401);
    });

    test('AI-SEC-03: 비로그인 맞춤 문제 생성 차단', async () => {

        await post(
            anonymous,
            '/learning/personalized-problems/generate',
            {
                mode: 'MANUAL',
                level: 'EASY',
                category: '구현'
            },
            401
        );
    });

    const invalidFeedback = [
        {
            name: '빈 코드',
            data: { language: 'Python', code: '' }
        },
        {
            name: '공백 코드',
            data: { language: 'Python', code: '   ' }
        },
        {
            name: 'null 코드',
            data: { language: 'Python', code: null }
        },
        {
            name: '코드 길이 초과',
            data: {
                language: 'Python',
                code: 'x'.repeat(12001)
            }
        },
        {
            name: '잘못된 언어',
            data: { language: 'INVALID', code: 'print(1)' }
        },
        {
            name: 'null 언어',
            data: { language: null, code: 'print(1)' }
        }
    ];

    for (const item of invalidFeedback) {

        test(`AI-FB: ${item.name} 차단`, async () => {

            await post(
                client,
                '/problems/1/feedback',
                item.data,
                400
            );
        });
    }

    const invalidProblems = [
        {
            name: '잘못된 생성 모드',
            data: {
                mode: 'INVALID',
                level: 'EASY',
                category: '구현'
            }
        },
        {
            name: '잘못된 난이도',
            data: {
                mode: 'MANUAL',
                level: 'INVALID',
                category: '구현'
            }
        },
        {
            name: '빈 유형',
            data: {
                mode: 'MANUAL',
                level: 'EASY',
                category: ''
            }
        },
        {
            name: '유형 길이 초과',
            data: {
                mode: 'MANUAL',
                level: 'EASY',
                category: 'a'.repeat(41)
            }
        },
        {
            name: '줄바꿈 유형',
            data: {
                mode: 'MANUAL',
                level: 'EASY',
                category: '구현\n테스트'
            }
        }
    ];

    for (const item of invalidProblems) {

        test(`AI-PERSONAL: ${item.name} 차단`, async () => {

            await post(
                client,
                '/learning/personalized-problems/generate',
                item.data,
                400
            );
        });
    }

    test('AI-SEC-04: 신규 사용자 개인 문제 한도', async () => {

        const response = await client.get(
            `${API}/learning/personalized-problems/quota`
        );

        expect(response.status()).toBe(200);

        const quota = await response.json();

        expect(quota.unlimited).toBe(false);
        expect(quota.maxProblems).toBe(30);
    });

    test('AI-SEC-05: 신규 사용자 개인 문제 목록', async () => {

        const response = await client.get(
            `${API}/learning/personalized-problems/me`
        );

        expect(response.status()).toBe(200);
        expect(await response.json()).toEqual([]);
    });
});