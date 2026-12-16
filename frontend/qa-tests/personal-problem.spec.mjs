import { test, expect } from '@playwright/test';
import { randomUUID } from 'node:crypto';

const API = process.env.AICOACH_PERSONAL_QA_PORT === '8081' ? 'http://localhost:8081/api' : 'http://localhost:8080/api';
const PERSONAL = '/learning/personalized-problems';

const solutions = {
    Python: 'a,b=map(int,input().split());print(a+b)',

    JavaScript: `
const fs = require('fs');
const [a,b] = fs.readFileSync(0,'utf8')
    .trim().split(/\\s+/).map(Number);
console.log(a+b);
`,

    Java: `
import java.util.Scanner;
public class Main {
    public static void main(String[] args) {
        Scanner sc = new Scanner(System.in);
        System.out.println(sc.nextInt()+sc.nextInt());
    }
}
`,

    C: `
#include <stdio.h>
int main(void) {
    int a,b;
    scanf("%d %d",&a,&b);
    printf("%d\\n",a+b);
    return 0;
}
`,

    'C++': `
#include <iostream>
int main() {
    int a,b;
    std::cin >> a >> b;
    std::cout << a+b << std::endl;
    return 0;
}
`
};

function createProblem() {
    return {
        title: `QA Personal Problem ${randomUUID()}`,
        level: 'EASY',
        category: '구현',
        time: 5,
        description: '두 정수를 입력받아 합을 출력하세요.',
        input: '3 5',
        output: '8',
        hint: '두 정수를 더하세요.',
        referenceSolution: solutions.Python,
        referenceSolutions: { ...solutions },
        testCases: [
            { input: '3 5', expectedOutput: '8' },
            { input: '10 20', expectedOutput: '30' },
            { input: '-4 7', expectedOutput: '3' },
            { input: '0 0', expectedOutput: '0' },
            { input: '-5 -3', expectedOutput: '-8' }
        ]
    };
}

test.describe('Personal problem QA', () => {

    test.skip(
        process.env.AICOACH_QA_ISOLATED !== '1',
        'QA 전용 환경에서만 실행'
    );

    test.describe.configure({ mode: 'serial' });

    let A, B, anonymous;
    let problemId;

    async function createUser(playwright) {

        const client =
            await playwright.request.newContext();

        const email = `qa-personal-${randomUUID()}@example.com`;
        const password = `Qa!${randomUUID()}`;

        const signup = await client.post(
            `${API}/auth/signup`,
            {
                data: {
                    email,
                    password,
                    nickname: 'QA Personal'
                }
            }
        );

        expect(signup.status()).toBe(201);

        const login = await client.post(
            `${API}/auth/login`,
            { data: { email, password } }
        );

        expect(login.status()).toBe(200);

        const state = await client.storageState();

        expect(
            state.cookies.some(
                c => c.name === 'AICOACH_QA_SESSION'
            )
        ).toBe(true);

        return client;
    }

    test.beforeAll(async ({ playwright }) => {

        A = await createUser(playwright);
        B = await createUser(playwright);
        anonymous = await playwright.request.newContext();
    });

    test.afterAll(async () => {

        if (A) await A.dispose();
        if (B) await B.dispose();
        if (anonymous) await anonymous.dispose();
    });

    // The server accepts three personal saves per user per rolling minute.
    const saves = [];
    async function request(
        client, method, path, expected, data
    ) {

        if (method === 'POST' && path === `${PERSONAL}/save`) {
            if (saves.length === 3) {
                const delay = saves.shift() + 60500 - Date.now();
                if (delay > 0) {
                    test.setTimeout(test.info().timeout + delay);
                    await new Promise(resolve => setTimeout(resolve, delay));
                }
            }
            saves.push(Date.now());
        }

        const response = await client.fetch(
            `${API}${path}`,
            {
                method,
                ...(data === undefined ? {} : { data }),
                timeout: 180000
            }
        );

        expect(
            response.status(),
            `${method} ${path}: ${await response.text()}`
        ).toBe(expected);

        if (expected === 200 || expected === 201) {
            return response.json();
        }
    }

    // 1. 저장소 초기 상태

    test('PERSONAL-01: 저장 한도 30개', async () => {

        const result = await request(
            A, 'GET', `${PERSONAL}/quota`, 200
        );

        expect(result.unlimited).toBe(false);
        expect(result.maxProblems).toBe(30);
    });

    test('PERSONAL-02: 초기 개인 문제 목록', async () => {

        expect(
            await request(
                A, 'GET', `${PERSONAL}/me`, 200
            )
        ).toEqual([]);
    });

    // 2. 문제 데이터 유효성 검증

    const invalidProblems = [
        {
            name: '빈 제목',
            modify: p => ({ ...p, title: '' })
        },
        {
            name: '잘못된 난이도',
            modify: p => ({ ...p, level: 'INVALID' })
        },
        {
            name: '빈 유형',
            modify: p => ({ ...p, category: '' })
        },
        {
            name: '잘못된 풀이 시간',
            modify: p => ({ ...p, time: 0 })
        },
        {
            name: '빈 문제 설명',
            modify: p => ({ ...p, description: '' })
        },
        {
            name: '빈 예제 출력',
            modify: p => ({ ...p, output: '' })
        },
        {
            name: '누락된 언어별 정답 코드',
            modify: p => ({
                ...p,
                referenceSolutions: {
                    Python: solutions.Python
                }
            })
        },
        {
            name: 'Python 정답 코드 불일치',
            modify: p => ({
                ...p,
                referenceSolution: 'print(999)'
            })
        },
        {
            name: '테스트케이스 개수 부족',
            modify: p => ({
                ...p,
                testCases: p.testCases.slice(0, 4)
            })
        },
        {
            name: '중복 테스트케이스',
            modify: p => ({
                ...p,
                testCases: [
                    ...p.testCases.slice(0, 4),
                    p.testCases[0]
                ]
            })
        },
        {
            name: '예제 입출력 불일치',
            modify: p => ({
                ...p,
                output: '999'
            })
        }
    ];

    for (const item of invalidProblems) {

        test(`VALIDATION: ${item.name} 차단`, async () => {

            await request(
                A,
                'POST',
                `${PERSONAL}/save`,
                400,
                item.modify(createProblem())
            );
        });
    }

    // 3. 잘못된 정답 코드 저장 방지

    test('PERSONAL-03: Docker 정답 검증 실패 차단', async () => {

        test.setTimeout(240000);

        const problem = createProblem();

        problem.referenceSolution = 'print(-999)';
        problem.referenceSolutions.Python = 'print(-999)';

        await request(
            A, 'POST', `${PERSONAL}/save`,
            422, problem
        );

        expect(
            await request(
                A, 'GET', `${PERSONAL}/me`, 200
            )
        ).toEqual([]);
    });

    // 4. 실제 개인 문제 저장

    test('PERSONAL-04: 5개 언어 검증 및 문제 저장', async () => {

        test.setTimeout(240000);

        const saved = await request(
            A,
            'POST',
            `${PERSONAL}/save`,
            200,
            createProblem()
        );

        expect(saved.validationStatus).toBe('ACCEPTED');
        expect(saved.passed).toBe(25);
        expect(saved.total).toBe(25);
        expect(saved.published).toBe(false);

        problemId = saved.problemId;

        expect(problemId).toBeGreaterThan(0);
    });

    test('PERSONAL-05: 저장된 개인 문제 조회', async () => {

        const problems = await request(
            A, 'GET', `${PERSONAL}/me`, 200
        );

        const problem = problems.find(
            p => p.id === problemId
        );

        expect(problem).toBeDefined();
        expect(problem.archived).toBe(false);
        expect(problem.solveStatus).toBe('NOT_STARTED');
        expect(problem.submissionCount).toBe(0);
    });

    test('PERSONAL-06: 소유자 문제 상세 조회', async () => {

        const problem = await request(
            A, 'GET', `/problems/${problemId}`, 200
        );

        expect(problem.id).toBe(problemId);
    });

    test('PERSONAL-07: 공개 문제 목록 노출 방지', async () => {

        const problems = await request(
            anonymous, 'GET', '/problems', 200
        );

        expect(
            problems.some(p => p.id === problemId)
        ).toBe(false);
    });

    test('PERSONAL-08: 다른 사용자 개인 문제 목록 분리', async () => {

        expect(
            await request(
                B, 'GET', `${PERSONAL}/me`, 200
            )
        ).toEqual([]);
    });

    test('PERSONAL-09: 다른 사용자 문제 상세 접근 차단', async () => {

        await request(
            B, 'GET', `/problems/${problemId}`, 404
        );
    });

    test('PERSONAL-10: 비로그인 사용자 접근 차단', async () => {

        await request(
            anonymous,
            'GET',
            `/problems/${problemId}`,
            404
        );
    });

    test('PERSONAL-11: 다른 사용자 코드 실행 차단', async () => {

        await request(
            B,
            'POST',
            `/problems/${problemId}/run`,
            404,
            {
                language: 'Python',
                code: solutions.Python
            }
        );
    });

    test('PERSONAL-12: 다른 사용자 코드 제출 차단', async () => {

        await request(
            B,
            'POST',
            `/problems/${problemId}/submit`,
            404,
            {
                language: 'Python',
                code: solutions.Python
            }
        );
    });

    test('PERSONAL-13: 다른 사용자 삭제 차단', async () => {

        await request(
            B, 'DELETE', `${PERSONAL}/${problemId}`, 404
        );
    });

    test('PERSONAL-14: 다른 사용자 보관 차단', async () => {

        await request(
            B, 'PATCH',
            `${PERSONAL}/${problemId}/archive`,
            404
        );
    });

    test('PERSONAL-15: 다른 사용자 복원 차단', async () => {

        await request(
            B, 'PATCH',
            `${PERSONAL}/${problemId}/restore`,
            404
        );
    });

    test('PERSONAL-16: 일반 사용자 문제 공개 차단', async () => {

        await request(
            A, 'PATCH',
            `/admin/problems/${problemId}/publish`,
            403
        );
    });

    let aiSessionId;

    const aiSessionData = () => ({
        problemId,
        language: 'Python',
        instruction: '두 정수의 합을 계산하세요.',
        action: 'generate',
        originalCode: 'print(-999)'
    });

    test('PERSONAL-AI-01: 본인 개인 문제 AI 세션 생성', async () => {

        const result = await request(
            A,
            'POST',
            '/ai-learning/sessions',
            200,
            aiSessionData()
        );

        expect(result.status).toBe('CREATED');

        aiSessionId = result.id;

        expect(aiSessionId).toBeGreaterThan(0);
    });

    test('PERSONAL-AI-02: 다른 사용자 AI 세션 생성 차단', async () => {

        await request(
            B,
            'POST',
            '/ai-learning/sessions',
            404,
            aiSessionData()
        );
    });

    test('PERSONAL-AI-03: 개인 문제 수정 코드 저장', async () => {

        await request(
            A,
            'PUT',
            `/ai-learning/sessions/${aiSessionId}`,
            200,
            { revisedCode: solutions.Python }
        );
    });

    test('PERSONAL-AI-04: 개인 문제 AI 비교 채점', async () => {

        test.setTimeout(240000);

        const result = await request(
            A,
            'POST',
            `/ai-learning/sessions/${aiSessionId}/compare`,
            200,
            { revisedCode: solutions.Python }
        );

        expect(result.originalResult.status)
            .toBe('WRONG_ANSWER');

        expect(result.revisedResult.status)
            .toBe('ACCEPTED');

        expect(result.revisedResult.passed).toBe(5);
        expect(result.revisedResult.total).toBe(5);
    });

    test('PERSONAL-AI-05: 다른 사용자 비교 채점 차단', async () => {

        await request(
            B,
            'POST',
            `/ai-learning/sessions/${aiSessionId}/compare`,
            404,
            { revisedCode: solutions.Python }
        );
    });

    test('PERSONAL-AI-06: 다른 사용자 개인 문제 임시 코드 접근 차단', async () => {

        await request(
            B,
            'GET',
            `/drafts/${problemId}`,
            404
        );
    });

    test('PERSONAL-AI-07: 다른 사용자 개인 문제 임시 코드 저장 차단', async () => {

        await request(
            B,
            'PUT',
            `/drafts/${problemId}`,
            404,
            { Python: 'print(999)' }
        );
    });

    // 5. 보관 및 복원

    test('PERSONAL-17: 개인 문제 보관', async () => {

        await request(
            A, 'PATCH',
            `${PERSONAL}/${problemId}/archive`,
            204
        );

        const problems = await request(
            A, 'GET', `${PERSONAL}/me`, 200
        );

        expect(
            problems.find(p => p.id === problemId).archived
        ).toBe(true);
    });

    test('PERSONAL-18: 중복 보관 요청 처리', async () => {

        await request(
            A, 'PATCH',
            `${PERSONAL}/${problemId}/archive`,
            204
        );
    });

    test('PERSONAL-19: 개인 문제 복원', async () => {

        await request(
            A, 'PATCH',
            `${PERSONAL}/${problemId}/restore`,
            204
        );

        const problems = await request(
            A, 'GET', `${PERSONAL}/me`, 200
        );

        expect(
            problems.find(p => p.id === problemId).archived
        ).toBe(false);
    });

    test('PERSONAL-20: 중복 복원 요청 처리', async () => {

        await request(
            A, 'PATCH',
            `${PERSONAL}/${problemId}/restore`,
            204
        );
    });

    // 6. 개인 문제 삭제

    test('PERSONAL-21: 개인 문제 삭제', async () => {

        await request(
            A, 'DELETE',
            `${PERSONAL}/${problemId}`,
            204
        );

        const problems = await request(
            A, 'GET', `${PERSONAL}/me`, 200
        );

        expect(
            problems.some(p => p.id === problemId)
        ).toBe(false);
    });

    test('PERSONAL-22: 삭제된 문제 접근 차단', async () => {

        await request(
            A, 'GET', `/problems/${problemId}`, 404
        );
    });

    test('PERSONAL-23: 삭제된 문제 복원 차단', async () => {

        await request(
            A, 'PATCH',
            `${PERSONAL}/${problemId}/restore`,
            404
        );
    });

    test('PERSONAL-24: 삭제된 문제 재삭제 차단', async () => {

        await request(
            A, 'DELETE',
            `${PERSONAL}/${problemId}`,
            404
        );
    });
});