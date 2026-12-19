import { test, expect } from '@playwright/test';
import { randomUUID } from 'node:crypto';
import { createProblem } from './problemFixture.mjs';

const api = 'http://localhost:8080/api';
const personal = api + '/learning/personalized-problems';
test.skip(process.env.AICOACH_QA_ISOLATED !== '1' || process.env.AICOACH_QA_JUDGE_UI !== '1');

async function login(client) {
    const data = { email: randomUUID() + '@example.invalid', password: 'Qa!' + randomUUID() };
    expect((await client.post(api + '/auth/signup', { data: { ...data, nickname: 'Problem QA' } })).status()).toBe(201);
    expect((await client.post(api + '/auth/login', { data })).status()).toBe(200);
}

test('real five-language save yields to run, enforces ownership and replays once', async ({ page, request }) => {
    const client = page.request;
    await login(client);
    await login(request);
    const key = randomUUID();
    const options = { data: createProblem(), headers: { 'Idempotency-Key': key } };
    const url = personal + '/jobs/' + key;
    const job = async () => (await client.get(url)).json();
    const r = await client.post(personal + '/save', options);
    expect(r.status()).toBe(202);
    const id = (await r.json()).jobId;
    expect((await (await client.post(personal + '/save', options)).json()).jobId).toBe(id);
    expect((await request.get(url)).status()).toBe(404);
    expect((await request.post(url + '/cancel')).status()).toBe(404);
    expect((await client.get(api + '/admin/problems/jobs/' + key)).status()).toBe(403);
    expect((await client.post(api + '/admin/problems/save', { data: '{' })).status()).toBe(403);
    await expect.poll(async () => (await job()).passed, { timeout: 20000 }).toBeGreaterThan(0);
    const run = await client.post(api + '/problems/1/run', {
        data: { language: 'Python', code: 'print(42)' }, headers: { Prefer: 'respond-async' }
    });
    const runId = (await run.json()).jobId;
    await expect.poll(async () => (await (await client.get(api + '/judge/jobs/' + runId)).json()).jobStatus,
        { timeout: 20000 }).toBe('COMPLETED');
    expect((await job()).passed).toBeLessThan(25);
    await expect.poll(async () => (await job()).jobStatus, { timeout: 85000 }).toBe('COMPLETED');
    const final = await job();
    expect(final.result).toMatchObject({ passed: 25, total: 25, published: false });
    expect(JSON.stringify(final)).not.toContain('referenceSolution');
    expect((await (await client.get(personal + '/me')).json()).length).toBe(1);
    expect((await request.get(api + '/problems/' + final.result.problemId)).status()).toBe(404);
});

test('substitute fixed generation input, reload real validation and cancel', async ({ page }) => {
    await login(page.request);
    let posts = 0;
    await page.route(personal + '/generate', async route => {
        posts++;
        const response = await route.fetch({ url: personal + '/save', postData: createProblem() });
        await route.fulfill({ response });
    });
    await page.goto('/learning?tab=generate');
    await page.getByRole('button', { name: 'AI 문제 생성하기' }).click();
    const status = page.locator('.personal-problem-loading');
    await expect(status).toContainText('/25', { timeout: 15000 });
    await page.reload();
    await expect(status).toContainText('/25', { timeout: 15000 });
    await page.getByRole('button', { name: '작업 취소' }).click();
    await expect(page.locator('.personal-problem-error')).toContainText('취소');
    expect(posts).toBe(1);
    expect((await (await page.request.get(personal + '/me')).json()).length).toBe(0);
});
