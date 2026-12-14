import {test,expect} from '@playwright/test';
const api='http://localhost:8080/api';
test('AUTH-LIFECYCLE: signup, duplicate, login, session, logout',async({request,page})=>{
 test.skip(process.env.AICOACH_QA_ISOLATED!=='1','Requires explicit isolated test database; creates one account');
 const email=`qa-${Date.now()}@example.invalid`,password='QA-only-test-92841',nickname='QA test';
 const payload={email,password,nickname};
 expect((await request.post(api+'/auth/signup',{data:payload})).status()).toBe(201);
 expect((await request.post(api+'/auth/signup',{data:payload})).status()).toBe(409);
 await page.goto('/login');await page.locator('#email').fill(email);await page.locator('#password').fill(password);await page.locator('button[type=submit]').click();await expect(page).toHaveURL(/localhost:5173\/$/);
 const me=await page.request.get(api+'/auth/me');expect(me.status()).toBe(200);expect((await me.json()).email).toBe(email);
 await page.reload();expect((await page.request.get(api+'/auth/me')).status()).toBe(200);
 expect((await page.request.get(api+'/admin/problems/access')).status()).toBe(403);
 expect((await page.request.post(api+'/auth/logout')).status()).toBe(200);expect((await page.request.get(api+'/auth/me')).status()).toBe(401);
});
