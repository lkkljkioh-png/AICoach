import { randomUUID } from 'node:crypto';
import { test, expect } from '@playwright/test';

test('Worker 중단 시 일반 서비스와 제출·XP 보호', async ({ request }) => {
    test.skip(process.env.AICOACH_QA_ISOLATED !== '1' || process.env.AICOACH_QA_WORKER_DOWN !== '1',
        'Requires a disposable seeded database with the worker stopped');
    const api = 'http://127.0.0.1:8080/api';
    const credentials = { email: randomUUID() + '@example.invalid', password: randomUUID() };
    expect((await request.post(api + '/auth/signup', {
        data: { ...credentials, nickname: 'Worker QA' }
    })).status()).toBe(201);
    expect((await request.post(api + '/auth/login', { data: credentials })).status()).toBe(200);
    const get = async path => {
        const response = await request.get(api + path);
        expect(response.status()).toBe(200);
        return response.json();
    };
    const before = await get('/submissions/me');
    const progress = (await get('/rankings')).progress;
    for (const action of ['run', 'submit']) {
        const response = await request.post(api + '/problems/1/' + action, {
            data: { language: 'Python', code: 'print("worker_offline_sentinel")', learningMode: 'DIRECT' },
            timeout: 5000
        });
        expect(response.status()).toBe(503);
        expect(await response.text()).not.toMatch(/worker_offline_sentinel|127\.0\.0\.1|Exception|AICOACH_WORKER_KEY/i);
    }
    expect((await get('/auth/me')).email).toBe(credentials.email);
    expect((await get('/problems/1')).id).toBe(1);
    expect(Array.isArray(await get('/qa/questions'))).toBe(true);
    expect(await get('/submissions/me')).toEqual(before);
    expect((await get('/rankings')).progress).toEqual(progress);
});
