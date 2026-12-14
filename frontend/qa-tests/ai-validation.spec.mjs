import { test, expect } from '@playwright/test';
import { randomUUID } from 'node:crypto';

const API = 'http://localhost:8080/api';

test.describe('AI validation QA', () => {

    test.skip(
        process.env.AICOACH_QA_ISOLATED !== '1',
        'QA 전용 환경에서만 실행'
    );

    let client;

    test.beforeAll(async ({ playwright }) => {

        client = await playwright.request.newContext({
            baseURL: API
        });

        const email = `qa-ai-${randomUUID()}@example.com`;
        const password = `Qa!${randomUUID()}`;

        const signup = await client.post(
            `${API}/auth/signup`,
            {
                data: {
                    email,
                    password,
                    nickname: 'QA AI'
                }
            }
        );

        expect(signup.status()).toBe(201);

        const login = await client.post(
            `${API}/auth/login`,
            {
                data: { email, password }
            }
        );

        expect(login.status()).toBe(200);

        const state = await client.storageState();

        expect(
            state.cookies.some(
                cookie => cookie.name === 'AICOACH_QA_SESSION'
            ),
            'QA 세션 쿠키가 확인되어야 합니다.'
        ).toBe(true);
    });

    test.afterAll(async () => {
        if (client) await client.dispose();
    });

    const baseRequest = {
        language: 'Python',
        instruction: '두 정수를 입력받아 합을 출력',
        currentCode: '',
        judgeOutput: '',
        action: 'generate'
    };

    async function checkInvalid(data) {

        const response = await client.post(
            `${API}/problems/1/ai-code`,
            {
                data: {
                    ...baseRequest,
                    ...data
                },
                timeout: 15000
            }
        );

        expect(response.status()).toBe(400);
    }

    test('AI-VAL-01: 빈 프롬프트 차단', async () => {
        await checkInvalid({ instruction: '' });
    });

    test('AI-VAL-02: 공백 프롬프트 차단', async () => {
        await checkInvalid({ instruction: '   ' });
    });

    test('AI-VAL-03: null 프롬프트 차단', async () => {
        await checkInvalid({ instruction: null });
    });

    test('AI-VAL-04: 줄바꿈 프롬프트 차단', async () => {
        await checkInvalid({ instruction: '\n\t\n' });
    });

    test('AI-VAL-05: 프롬프트 길이 초과 차단', async () => {
        await checkInvalid({
            instruction: 'a'.repeat(2001)
        });
    });

    test('AI-VAL-06: 지원하지 않는 언어 차단', async () => {
        await checkInvalid({
            language: 'INVALID_LANGUAGE'
        });
    });

    test('AI-VAL-07: 빈 언어 차단', async () => {
        await checkInvalid({ language: '' });
    });

    test('AI-VAL-08: null 언어 차단', async () => {
        await checkInvalid({ language: null });
    });

    test('AI-VAL-09: 잘못된 AI 요청 유형 차단', async () => {
        await checkInvalid({ action: 'INVALID' });
    });

    test('AI-VAL-10: 빈 AI 요청 유형 차단', async () => {
        await checkInvalid({ action: '' });
    });

    test('AI-VAL-11: null AI 요청 유형 차단', async () => {
        await checkInvalid({ action: null });
    });

    test('AI-VAL-12: 기존 코드 길이 초과 차단', async () => {

        await checkInvalid({
            currentCode: 'x'.repeat(12001)
        });
    });

    test('AI-VAL-13: 채점 출력 길이 초과 차단', async () => {

        await checkInvalid({
            judgeOutput: 'x'.repeat(6001)
        });
    });

    test('AI-VAL-14: 빈 코드 디버깅 차단', async () => {

        await checkInvalid({
            action: 'debug',
            currentCode: ''
        });
    });

    test('AI-VAL-15: 공백 코드 디버깅 차단', async () => {

        await checkInvalid({
            action: 'debug',
            currentCode: '   '
        });
    });

    test('AI-VAL-16: null 코드 디버깅 차단', async () => {

        await checkInvalid({
            action: 'debug',
            currentCode: null
        });
    });
});