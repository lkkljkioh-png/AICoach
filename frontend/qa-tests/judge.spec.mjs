import { test, expect } from '@playwright/test';
import { randomUUID } from 'node:crypto';

const API = 'http://localhost:8080/api';
const PROBLEM_ID = 1;

const languages = [
    {
        name: 'Python',
        correct: 'a,b=map(int,input().split()); print(a+b)',
        wrong: 'print(-999)',
        syntax: 'def broken(',
        runtime: 'raise Exception("QA test")',
        timeout: 'while True: pass'
    },
    {
        name: 'JavaScript',
        correct: `
const fs = require('fs');
const [a,b] = fs.readFileSync(0,'utf8')
    .trim().split(/\\s+/).map(Number);
console.log(a+b);
`,
        wrong: 'console.log(-999);',
        syntax: 'const = ;',
        runtime: 'throw new Error("QA test");',
        timeout: 'while(true) {}'
    },
    {
        name: 'Java',
        correct: `
import java.util.Scanner;
public class Main {
    public static void main(String[] args) {
        Scanner sc = new Scanner(System.in);
        System.out.println(sc.nextInt()+sc.nextInt());
    }
}
`,
        wrong: `
public class Main {
    public static void main(String[] args) {
        System.out.println(-999);
    }
}
`,
        syntax: 'public class Main { broken }',
        runtime: `
public class Main {
    public static void main(String[] args) {
        throw new RuntimeException("QA test");
    }
}
`,
        timeout: `
public class Main {
    public static void main(String[] args) {
        while(true) {}
    }
}
`
    },
    {
        name: 'C',
        correct: `
#include <stdio.h>
int main(void) {
    int a,b;
    scanf("%d %d",&a,&b);
    printf("%d\\n",a+b);
    return 0;
}
`,
        wrong: `
#include <stdio.h>
int main(void) {
    printf("-999\\n");
    return 0;
}
`,
        syntax: 'int main( {',
        runtime: 'int main(void) { return 1; }',
        timeout: 'int main(void) { while(1) {} }'
    },
    {
        name: 'C++',
        correct: `
#include <iostream>
int main() {
    int a,b;
    std::cin >> a >> b;
    std::cout << a+b << std::endl;
    return 0;
}
`,
        wrong: `
#include <iostream>
int main() {
    std::cout << -999 << std::endl;
    return 0;
}
`,
        syntax: 'int main( {',
        runtime: 'int main() { return 1; }',
        timeout: 'int main() { while(true) {} }'
    }
];

test.describe('Judge integration QA', () => {

    test.skip(
        process.env.AICOACH_QA_ISOLATED !== '1',
        'QA 전용 데이터베이스에서만 실행'
    );

    test.describe.configure({ mode: 'serial' });

    let client;

    test.beforeAll(async ({ playwright }) => {

        client = await playwright.request.newContext({
            baseURL: API
        });

        const email = `qa-judge-${randomUUID()}@example.com`;
        const password = `Qa!${randomUUID()}`;

        const signup = await client.post(`${API}/auth/signup`, {
            data: {
                email,
                password,
                nickname: 'QA Judge'
            }
        });

        expect(signup.status()).toBe(201);

        const login = await client.post(`${API}/auth/login`, {
            data: { email, password }
        });

        expect(login.status()).toBe(200);

        const me = await client.get(`${API}/auth/me`);

        expect(me.status()).toBe(200);

        const user = await me.json();

        expect(user.email).toBe(email);
    });

    test.afterAll(async () => {
        if (client) {
            await client.dispose();
        }
    });

    async function judge(language, code, action = 'submit') {

        const response = await client.post(
            `${API}/problems/${PROBLEM_ID}/${action}`,
            {
                data: {
                    language,
                    code
                },
                timeout: 90000
            }
        );

        expect(response.status()).toBe(200);

        return response.json();
    }

    for (const lang of languages) {

        test(`${lang.name}: 정답 제출`, async () => {

            test.setTimeout(120000);

            const result = await judge(
                lang.name,
                lang.correct
            );

            expect(result.status).toBe('ACCEPTED');
            expect(result.total).toBe(3);
            expect(result.passed).toBe(3);
        });

        test(`${lang.name}: 오답 제출`, async () => {

            test.setTimeout(120000);

            const result = await judge(
                lang.name,
                lang.wrong
            );

            expect(result.status).toBe('WRONG_ANSWER');
        });

        test(`${lang.name}: 문법 및 컴파일 오류`, async () => {

            test.setTimeout(120000);

            const result = await judge(
                lang.name,
                lang.syntax,
                'run'
            );

            const expected =
                ['Java', 'C', 'C++'].includes(lang.name)
                    ? 'COMPILE_ERROR'
                    : 'RUNTIME_ERROR';

            expect(result.status).toBe(expected);
        });

        test(`${lang.name}: 런타임 오류`, async () => {

            test.setTimeout(120000);

            const result = await judge(
                lang.name,
                lang.runtime,
                'run'
            );

            expect(result.status).toBe('RUNTIME_ERROR');
        });

        test(`${lang.name}: 실행 시간 초과`, async () => {

            test.setTimeout(120000);

            const result = await judge(
                lang.name,
                lang.timeout,
                'run'
            );

            expect(result.status).toBe('TIME_LIMIT');
        });

        test(`${lang.name}: 빈 코드 차단`, async () => {

            const response = await client.post(
                `${API}/problems/${PROBLEM_ID}/run`,
                {
                    data: {
                        language: lang.name,
                        code: ''
                    }
                }
            );

            expect(response.status()).toBe(400);
        });

        test(`${lang.name}: 최대 코드 길이 제한`, async () => {

            const response = await client.post(
                `${API}/problems/${PROBLEM_ID}/run`,
                {
                    data: {
                        language: lang.name,
                        code: 'a'.repeat(12001)
                    }
                }
            );

            expect(response.status()).toBe(400);
        });
    }

    test('지원하지 않는 언어 차단', async () => {

        const response = await client.post(
            `${API}/problems/${PROBLEM_ID}/run`,
            {
                data: {
                    language: 'INVALID_LANGUAGE',
                    code: 'test'
                }
            }
        );

        expect(response.status()).toBe(400);
    });

    test('제출 기록 저장 확인', async () => {

        const response = await client.get(
            `${API}/submissions/me`
        );

        expect(response.status()).toBe(200);

        const submissions = await response.json();

        expect(Array.isArray(submissions)).toBe(true);
        expect(submissions.length).toBe(10);
    });
});