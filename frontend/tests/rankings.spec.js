import { randomUUID } from 'node:crypto';
import { test, expect } from '@playwright/test';

const entry = { nickname: '연습생', level: 2, rank: 1, xp: 175 };
const data = {
    overall: { leaders: [entry], mine: { ...entry, rank: 101 } },
    weekly: { leaders: [], mine: null },
    monday: '2026-12-14',
    progress: { total: 175, remaining: 75, level: 2, percent: 50 }
};

test.beforeEach(async ({ page }) => {
    await page.route('http://localhost:8080/api/**', route => {
        const path = new URL(route.request().url()).pathname;
        const json = path === '/api/auth/me' ? { id: 1, nickname: '나' }
            : path === '/api/rankings' ? data : [];
        return route.fulfill({ json });
    });
});

for (const width of [390, 768, 1280, 1440, 1920]) {
    test('랭킹 전환 및 새로고침 ' + width, async ({ page }) => {
        const errors = [];
        page.on('pageerror', error => errors.push(error.message));
        page.on('console', msg => { if (msg.type() === 'error') errors.push(msg.text()); });
        await page.setViewportSize({ width, height: 900 });
        await page.goto('/rankings');
        await expect(page.locator('.xp-top')).toContainText('연습생');
        await expect(page.locator('.xp-summary')).toContainText('101위');
        expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width);
        await page.getByText('주간 랭킹', { exact: true }).click();
        await expect(page.getByText(/아직 XP/)).toBeVisible();
        await expect(page.getByText(/2026-12-14/)).toBeVisible();
        await expect(page).toHaveURL(/period=weekly/);
        await page.reload();
        await expect(page.getByText(/아직 XP/)).toBeVisible();
        await expect(page.getByRole('button', {name:'주간 랭킹'})).toHaveAttribute('aria-pressed','true');
        await expect(page.getByRole('link', {name:'문제 풀러 가기'})).toBeVisible();
        await page.goBack();
        await expect(page.getByRole('table')).toBeVisible();
        await page.goForward();
        await expect(page.getByText(/아직 XP/)).toBeVisible();
        expect(errors).toEqual([]);
    });
}

test('오류 후 재시도', async ({ page }) => {
    await page.route('**/api/rankings', route => route.fulfill({ status: 503 }));
    await page.goto('/rankings');
    await expect(page.getByRole('alert')).toBeVisible();
    await page.unroute('**/api/rankings');
    await page.getByText('다시 시도').click();
    await expect(page.getByRole('table')).toBeVisible();
});

for (const path of ['/', '/mypage']) {
    test('진행률 및 이동 ' + path, async ({ page }) => {
        await page.goto(path);
        await expect(page.locator('.xp-summary progress')).toHaveAttribute('value', '50');
        await page.locator('.xp-summary').click();
        await expect(page.getByRole('table')).toBeVisible();
    });
}

test('로딩 및 비로그인 공개 목록', async ({ page }) => {
    let release;
    const waiting = new Promise(resolve => { release = resolve; });
    await page.route('**/api/auth/me', route => route.fulfill({ status: 401 }));
    await page.route('**/api/rankings', async route => {
        await waiting;
        await route.fulfill({ json: { ...data, progress: null, overall: { ...data.overall, mine: null } } });
    });
    await page.goto('/rankings');
    await expect(page.getByText(/랭킹을 불러오는 중/)).toBeVisible();
    release();
    await expect(page.getByRole('table')).toBeVisible();
    await expect(page.locator('.xp-summary')).toHaveCount(0);
});

for (const personal of [false, true]) {
    test(personal ? '개인 문제 미지급' : '첫 정답과 반복 제출', async ({ page }) => {
        await page.route('**/api/problems/1', route => route.fulfill({ json: {
            id: 1, title: '테스트', level: 'EASY', published: !personal
        } }));
        await page.route('**/api/drafts/1', route => route.fulfill({ json: { Python: 'print(1)' } }));
        let paid = personal;
        await page.route('**/api/problems/1/submit', route => {
            const reward = paid ? null : { xp: 10, levelUp: true, level: 2 };
            paid = true;
            return route.fulfill({ json: { status: 'ACCEPTED', passed: 1, total: 1, reward, rewardReason: reward ? null : personal ? 'PERSONAL' : 'ALREADY_EARNED' } });
        });
        await page.goto('/problems/1');
        const submit = page.locator('.solve-submit');
        if (!personal) {
            await submit.click();
            await expect(page.locator('.xp-earned')).toContainText('최초 정답으로 10 XP를 획득했어요!레벨이 상승했어요! Lv.2');
        }
        await submit.click();
        await expect(page.locator('.solve-judge-status')).toContainText('정답');
        await expect(page.locator('.xp-earned')).toHaveCount(0);
        await expect(page.locator('.xp-reason')).toHaveText(personal
            ? '개인 맞춤 문제는 경험치 지급 대상에서 제외됩니다.'
            : '이미 경험치를 획득한 문제입니다.');
        await page.route('**/api/problems/1/submit', route => route.fulfill({json:{
            status:'WRONG_ANSWER', passed:0,total:1,reward:null,rewardReason:null
        }}));
        await submit.click();
        await expect(page.locator('.solve-judge-status.accepted')).toHaveCount(0);
        await expect(page.locator('.xp-earned,.xp-reason')).toHaveCount(0);
    });
}

test('공동 순위와 동일 닉네임에서도 서버가 지정한 한 행만 강조', async ({page}) => {
    const mine = {...entry, isMe:true};
    await page.route('**/api/rankings', route => route.fulfill({json:{
        ...data, overall:{leaders:[entry,mine],mine}
    }}));
    await page.goto('/rankings');
    await expect(page.locator('.xp-medal')).toHaveText(['1위','1위']);
    await expect(page.locator('tbody tr')).toHaveCount(2);
    await expect(page.locator('.xp-me')).toHaveCount(1);
    await expect(page.locator('tbody tr').last().locator('.xp-me')).toHaveText('나');
});

test('비회원은 세션 1회 조회 후 개인 문제와 학습 추천 요청 생략', async ({page}) => {
    await page.route('**/api/auth/me', route => route.fulfill({status:401}));
    const calls = [];
    page.on('request', r => { if (r.url().includes('/api/')) calls.push(new URL(r.url()).pathname); });
    for (const path of ['/problems','/learning','/review','/']) {
        calls.length = 0;
        await page.goto(path);
        await page.waitForLoadState('networkidle');
        expect(calls.filter(s => s === '/api/auth/me')).toHaveLength(1);
        expect(calls.filter(s => /personalized-problems|recommendations/.test(s))).toHaveLength(0);
    }
});

test('로그인 후 주간 순위 복귀와 외부 URL 차단', async ({page, baseURL}) => {
    await page.route('**/api/auth/login', route => route.fulfill({json:{id:1}}));
    await page.route('**/api/rankings', route => route.fulfill({json:{...data,progress:null}}));
    await page.goto('/rankings?period=weekly');
    await page.locator('.xp-invite a').click();
    for (const dest of [null, 'https://example.invalid', '//example.invalid', '/a/..//example.invalid', '/%5Cexample.invalid']) {
        if (dest) await page.goto('/login?returnTo='+encodeURIComponent(dest));
        await page.locator('#email').fill('qa@example.invalid');
        await page.locator('#password').fill(randomUUID());
        await page.locator('.auth-submit').click();
        await expect(page).toHaveURL(new URL(dest ? '/' : '/rankings?period=weekly', baseURL).href);
    }
});
