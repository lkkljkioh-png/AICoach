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

for (const width of [390, 768, 1440, 1920]) {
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
        await page.reload();
        await expect(page.getByRole('table')).toBeVisible();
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
            return route.fulfill({ json: { status: 'ACCEPTED', passed: 1, total: 1, reward } });
        });
        await page.goto('/problems/1');
        const submit = page.locator('.solve-submit');
        if (!personal) {
            await submit.click();
            await expect(page.locator('.xp-earned')).toContainText('최초 정답 +10 XP · 레벨 상승! Lv.2');
        }
        await submit.click();
        await expect(page.locator('.solve-judge-status')).toContainText('정답');
        await expect(page.locator('.xp-earned')).toHaveCount(0);
    });
}
