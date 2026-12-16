import { test, expect } from '@playwright/test';
import { randomUUID } from 'node:crypto';

const api = 'http://localhost:8080/api';

test('XP: 동시 정답과 언어 변경 후에도 최초 10 XP만 지급', async ({ page }) => {
    test.skip(process.env.AICOACH_QA_ISOLATED !== '1', 'Requires an isolated QA database');
    test.setTimeout(120000);

    const credentials = {
        email: `xp-${randomUUID()}@example.invalid`,
        password: `Qa!${randomUUID()}`
    };
    const client = page.request;
    const signup = await client.post(`${api}/auth/signup`, {
        data: { ...credentials, nickname: 'XP Test' }
    });
    expect(signup.status()).toBe(201);
    const login = await client.post(`${api}/auth/login`, { data: credentials });
    expect(login.status()).toBe(200);
    expect((await client.storageState()).cookies.map(c => c.name)).toContain('AICOACH_QA_SESSION');

    async function submit(language, code) {
        const response = await client.post(`${api}/problems/1/submit`, {
            data: { language, code, learningMode: 'DIRECT' }, timeout: 90000
        });
        expect(response.status()).toBe(200);
        const result = await response.json();
        expect(result.status).toBe('ACCEPTED');
        if (!result.reward) expect(result.rewardReason).toBe('ALREADY_EARNED');
        return result.reward?.xp ?? 0;
    }

    const attempts = await Promise.all(Array.from({ length: 3 }, () =>
        submit('Python', 'a,b=map(int,input().split()); print(a+b)')));
    expect(attempts.sort((a, b) => a - b)).toEqual([0, 0, 10]);
    expect(await submit('JavaScript',
        "console.log(require('fs').readFileSync(0,'utf8').trim().split(/\\s+/).map(Number).reduce((a,b)=>a+b))"
    )).toBe(0);

    const records = await client.get(`${api}/submissions/me`);
    expect(await records.json()).toHaveLength(4);
    const rankings = await client.get(`${api}/rankings`);
    const data = await rankings.json();
    expect(data.progress).toMatchObject({ level: 1, total: 10, percent: 10 });
    expect(data.overall.mine.xp).toBe(10);
    for (const board of [data.overall, data.weekly]) {
        expect(board.mine.isMe).toBe(true);
        const highlighted = board.leaders.filter(row => row.isMe);
        expect(highlighted.length).toBeLessThanOrEqual(1);
        if (board.leaders.length < 100 || board.mine.rank < board.leaders.at(-1).rank) {
            expect(highlighted).toEqual([board.mine]);
        }
        for (const row of board.leaders) {
            expect(Object.keys(row).sort()).toEqual(['isMe','level','nickname','rank','xp']);
        }
    }

    await page.goto('/rankings');
    await expect(page.locator('.xp-summary')).toContainText(`내 순위 · ${data.overall.mine.rank}위`);
    await expect(page.locator('.xp-summary')).toContainText('Lv.1 · 10 XP');
    if (data.overall.leaders.some(row => row.isMe)) {
        await expect(page.locator('tbody .xp-me')).toHaveText('나');
    }
    await page.getByRole('button', { name: '주간 랭킹' }).click();
    await page.reload();
    await expect(page.locator('.xp-summary')).toContainText(`내 순위 · ${data.weekly.mine.rank}위`);
    await expect(page.locator('.xp-tabs [aria-pressed=true]')).toHaveText('주간 랭킹');

    await page.locator('.ac-profile-trigger:visible').first().click();
    await page.getByRole('button', { name: '로그아웃' }).click();
    await page.waitForURL('/');
    expect((await client.get(`${api}/auth/me`)).status()).toBe(401);
    await page.goto('/rankings?period=weekly');
    await page.locator('.xp-invite a').click();
    await page.locator('#email').fill(credentials.email);
    await page.locator('#password').fill(credentials.password);
    await page.locator('.auth-submit').click();
    await page.waitForURL('/rankings?period=weekly');
    await expect(page.locator('.xp-summary')).toContainText('Lv.1 · 10 XP');
});
