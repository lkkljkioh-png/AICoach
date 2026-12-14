import { test, expect } from '@playwright/test';

const pages = [
    { name: '홈', path: '/' },
    { name: '로그인', path: '/login' },
    { name: '회원가입', path: '/signup' },
    { name: '문제 목록', path: '/problems' },
    { name: 'AI 맞춤 학습', path: '/learning' },
    { name: '마이페이지', path: '/mypage' },
    { name: 'Q&A', path: '/qna' },
    { name: '오답 복습', path: '/review' },
    { name: '관리자', path: '/admin/problems' }
];

for (const item of pages) {
    test(`${item.name} 페이지 정상 접속`, async ({ page }) => {
        const errors = [];

        page.on('pageerror', error => {
            errors.push(error.message);
        });

        const response = await page.goto(item.path);

        expect(response.status()).toBeLessThan(400);

        await expect(page.locator('#root')).toBeVisible();

        await expect(page.locator('#root')).not.toBeEmpty();

        await page.waitForTimeout(2000);

        expect(errors).toEqual([]);
    });
}

test('로그인 입력 요소 확인', async ({ page }) => {
    await page.goto('/login');

    await expect(page.locator('#email')).toBeVisible();
    await expect(page.locator('#password')).toBeVisible();

    await expect(
        page.locator('button[type="submit"]')
    ).toBeVisible();
});

test('회원가입 입력 요소 확인', async ({ page }) => {
    await page.goto('/signup');

    await expect(page.locator('#nickname')).toBeVisible();
    await expect(page.locator('#email')).toBeVisible();
    await expect(page.locator('#password')).toBeVisible();
    await expect(page.locator('#confirmPassword')).toBeVisible();
});

test('문제 목록 API 로딩 확인', async ({ page }) => {
    await page.goto('/problems');

    await expect(
        page.getByRole('heading', { name: '문제 풀이', exact: true })
    ).toBeVisible();

    await expect(
        page.getByText('문제를 불러오는 중입니다...')
    ).toHaveCount(0, { timeout: 15000 });

    await expect(
        page.getByText('문제를 불러오지 못했어요.')
    ).toHaveCount(0);
});

test('문제 검색 기능', async ({ page }) => {
    await page.goto('/problems');

    const search = page.getByPlaceholder(
        '문제명, 설명 또는 유형 검색'
    );

    await expect(search).toBeVisible();

    await search.fill('AICOACH_TEST_NO_RESULT_12345');

    await expect(
        page.getByText('검색 결과가 없어요')
    ).toBeVisible();

    await search.clear();
});