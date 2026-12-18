import { test, expect } from '@playwright/test';
import { randomUUID } from 'node:crypto';
import { resolve, sep } from 'node:path';

const api = 'http://localhost:8080/api';
const solve = '/problems/1?mode=direct';
const correct = 'print(sum(map(int,input().split())))';
const slow = 'import time;time.sleep(1);' + correct;
const state = (page, name) => expect(page.locator('.judge-job'))
    .toHaveAttribute('data-state', name, { timeout: 30000 });

test.skip(process.env.AICOACH_QA_ISOLATED !== '1' || process.env.AICOACH_QA_JUDGE_UI !== '1',
    'Requires a disposable QA database and a single-slot queue worker');

async function prepare(page, code, language = 'Python') {
    const data = { email: randomUUID() + '@example.invalid', password: 'Qa!' + randomUUID() };
    const client = page.request;
    expect((await client.post(api + '/auth/signup', { data: { ...data, nickname: 'Judge QA' } })).status()).toBe(201);
    expect((await client.post(api + '/auth/login', { data })).status()).toBe(200);
    expect((await client.storageState()).cookies.map(c => c.name)).toContain('AICOACH_QA_SESSION');
    expect((await client.put(api + '/drafts/1', { data: { [language]: code } })).ok()).toBeTruthy();
    await page.goto(solve + '&language=' + encodeURIComponent(language), { waitUntil: 'domcontentloaded' });
    await expect(page.locator('.solve-submit')).toBeEnabled({ timeout: 12000 });
}

test('실행 중 편집한 내용은 자동 저장 전에 새로고침해도 유지', async ({ page }) => {
    // Serve the installed editor locally so this test does not require CDN access.
    const base = resolve('node_modules/monaco-editor/min/vs');
    await page.route('**/monaco-editor@*/min/vs/**', route => {
        const file = resolve(base, new URL(route.request().url()).pathname.split('/min/vs/')[1]);
        if (!file.startsWith(base + sep)) return route.abort();
        return route.fulfill({ path: file, headers: { 'Access-Control-Allow-Origin': '*' } });
    });
    await prepare(page, slow);
    const editor = page.locator('.monaco-editor').first();
    await expect(editor).toBeVisible({ timeout: 15000 });
    await page.locator('.solve-submit').click();
    await state(page, 'RUNNING');
    await editor.click();
    await page.keyboard.press('Control+a');
    await page.keyboard.insertText('print(71234)');
    await expect(page.locator('.judge-job')).toContainText('이전 코드');
    await page.reload({ waitUntil: 'domcontentloaded' });
    await expect(page.locator('.view-lines').first()).toContainText('71234', { timeout: 15000 });
    await state(page, 'COMPLETED');
    await expect(page.locator('.solve-judge-panel')).toHaveCount(0);
    await expect.poll(async () => (await (await page.request.get(api + '/drafts/1')).json()).Python)
        .toBe('print(71234)');
});

test('비활성 탭의 조회 간격과 다시 열린 탭의 즉시 조회 (상태 모의)', async ({ page }) => {
    await prepare(page, correct);
    const ticket = { jobId: randomUUID(), jobStatus: 'QUEUED' };
    let reads = 0;
    await page.route('**/api/problems/1/run', route => route.fulfill({ status: 202, json: ticket }));
    await page.route('**/api/judge/jobs/**', route => {
        reads++;
        return route.fulfill({ json: { ...ticket, jobStatus: 'CANCELLED' } });
    });
    await page.evaluate(() => Object.defineProperty(document, 'hidden', { value: true, configurable: true }) && null);
    await page.locator('.solve-run').click();
    await state(page, 'QUEUED');
    await page.waitForTimeout(2300);
    expect(reads).toBe(0);
    await page.evaluate(() => {
        delete document.hidden;
        document.dispatchEvent(new Event('visibilitychange'));
    });
    await expect(page.locator('.judge-job')).toContainText('작업 취소됨', { timeout: 2000 });
    expect(reads).toBe(1);
});

test('연속 클릭, 실행 중 새로고침, 이동 복구, 재제출, 최초 XP 및 수정 코드 구분', async ({ page }) => {
    await prepare(page, slow);
    let posts = 0;
    page.on('request', req => { if (req.method() === 'POST' && req.url().endsWith('/submit')) posts++; });
    await page.locator('.solve-submit').evaluate(button => { button.click(); button.click(); button.click(); });
    await state(page, 'RUNNING');
    await page.reload({ waitUntil: 'domcontentloaded' });
    await expect(page.locator('.judge-job')).toBeVisible();
    await page.goto('/problems', { waitUntil: 'domcontentloaded' });
    await page.goto(solve, { waitUntil: 'domcontentloaded' });
    await state(page, 'COMPLETED');
    await expect(page.locator('.xp-earned')).toContainText('10 XP');
    expect(posts).toBe(1);
    await page.locator('.solve-submit').click();
    await expect(page.locator('.xp-reason')).toBeVisible({ timeout: 30000 });
    expect(posts).toBe(2);
    expect(await (await page.request.get(api + '/submissions/me')).json()).toHaveLength(2);
    expect((await (await page.request.get(api + '/rankings')).json()).progress.total).toBe(10);
    await page.request.put(api + '/drafts/1', { data: { Python: 'print(0)' } });
    await page.reload({ waitUntil: 'domcontentloaded' });
    await state(page, 'COMPLETED');
    await expect(page.locator('.judge-job')).toContainText('이전 코드');
    await expect(page.locator('.solve-judge-panel')).toHaveCount(0);
});

test('다른 사용자와 동시에 제출, 소유권, 대기 취소, 모바일', async ({ page, browser }) => {
    const other = await browser.newPage({ baseURL: 'http://localhost:5173', viewport: { width: 375, height: 760 } });
    try {
        await Promise.all([prepare(page, slow), prepare(other, correct)]);
        await page.locator('.solve-submit').click();
        await state(page, 'RUNNING');
        const ack = other.waitForResponse(r => r.url().endsWith('/submit') && r.request().method() === 'POST');
        await other.locator('.solve-submit').click();
        const id = (await (await ack).json()).jobId;
        await state(other, 'QUEUED');
        await expect(other.locator('.judge-job')).toContainText('대기 중');
        expect(await other.locator('.judge-job').evaluate(el => el.getBoundingClientRect().right <= innerWidth)).toBe(true);
        expect((await page.request.get(api + '/judge/jobs/' + id)).status()).toBe(404);
        await other.locator('.judge-job button').click();
        await state(other, 'CANCELLED');
        await state(page, 'COMPLETED');
        expect(await (await other.request.get(api + '/submissions/me')).json()).toHaveLength(0);
    } finally { await other.close(); }
});

test('접수 응답 유실과 조회 오류 후 재전송 없이 복구, 종료 후 조회 중단', async ({ page }) => {
    await prepare(page, 'print(12345)');
    let posts = 0, reads = 0;
    await page.route('**/api/problems/1/run', async route => {
        posts++;
        const response = await route.fetch();
        expect(response.status()).toBe(202);
        await route.abort();
    });
    await page.route('**/api/judge/jobs/**', route => ++reads === 1 ? route.abort() : route.continue());
    await page.locator('.solve-run').click();
    await expect(page.locator('.judge-job')).toContainText('연결');
    await state(page, 'COMPLETED');
    await expect(page.locator('.solve-result-output')).toContainText('12345');
    expect(posts).toBe(1);
    const finished = reads;
    await page.waitForTimeout(1800);
    expect(reads).toBe(finished);
});

test('포화와 작업 장애 안내 및 기존 즉시 응답 호환 (응답 모의)', async ({ page }) => {
    await prepare(page, 'print(1)');
    const replies = [
        { status: 503, headers: { 'Retry-After': '3', 'Access-Control-Expose-Headers': 'Retry-After' }, json: {} },
        { status: 202, json: { jobId: randomUUID(), jobStatus: 'TIMEOUT' } },
        { status: 202, json: { jobId: randomUUID(), jobStatus: 'FAILED' } },
        { status: 200, json: { status: 'SUCCESS', output: 'legacy' } },
    ];
    await page.route('**/api/problems/1/run', route => route.fulfill(replies.shift()));
    for (const message of ['다시 시도', '작업 시간 초과', '채점 서비스', '실행 완료']) {
        await page.locator('.solve-run').click();
        await expect(page.locator('.judge-job')).toContainText(message);
    }
    await expect(page.locator('.solve-result-output')).toHaveText('legacy');
});

for (const [language, code] of [
    ['Python', correct],
    ['JavaScript', "console.log(require('fs').readFileSync(0,'utf8').trim().split(/\\s+/).map(Number).reduce((a,b)=>a+b))"],
    ['Java', 'public class Main { public static void main(String[] args){var s=new java.util.Scanner(System.in);System.out.println(s.nextInt()+s.nextInt());}}'],
    ['C', '#include <stdio.h>\nint main(){int a,b;scanf("%d%d",&a,&b);printf("%d",a+b);return 0;}'],
    ['C++', '#include <iostream>\nint main(){int a,b;std::cin>>a>>b;std::cout<<a+b;}'],
]) test(language + ' 실행과 제출', async ({ page }) => {
    await prepare(page, code, language);
    await page.locator('.solve-run').click();
    await state(page, 'COMPLETED');
    await expect(page.locator('.solve-result-output.success')).toBeVisible();
    await page.locator('.solve-submit').click();
    await expect(page.locator('.solve-judge-status.accepted')).toBeVisible({ timeout: 45000 });
});
