import { test, expect } from '@playwright/test';
import { randomUUID } from 'node:crypto';

const API = 'http://localhost:8080/api';
const RUN_ID = randomUUID();
const DATE = '2027-01-15';

test.describe('User data and access control QA', () => {

    test.skip(
        process.env.AICOACH_QA_ISOLATED !== '1',
        'QA 전용 DB에서만 실행'
    );

    test.describe.configure({ mode: 'serial' });

    let A, B;
    let questionId, answerId, submissionId;

    const question = {
        title: `QA Question ${RUN_ID}`,
        content: '자동화 테스트 질문입니다.',
        language: 'PYTHON',
        code: 'print(1)'
    };

    async function createUser(playwright, suffix) {

        const client = await playwright.request.newContext({
            baseURL: API
        });

        const email = `qa-${RUN_ID}-${suffix}@example.com`;
        const password = `Qa!${randomUUID()}`;

        const signup = await client.post(
            `${API}/auth/signup`,
            {
                data: {
                    email,
                    password,
                    nickname: `QA User ${suffix}`
                }
            }
        );

        expect(signup.status()).toBe(201);

        const login = await client.post(
            `${API}/auth/login`,
            { data: { email, password } }
        );

        expect(login.status()).toBe(200);

        return client;
    }

    test.beforeAll(async ({ playwright }) => {
        A = await createUser(playwright, 'A');
        B = await createUser(playwright, 'B');
    });

    test.afterAll(async () => {
        if (A) await A.dispose();
        if (B) await B.dispose();
    });

    async function get(client, path, expected = 200) {

        const response = await client.get(`${API}${path}`);

        expect(response.status()).toBe(expected);

        if (expected === 200) {
            return response.json();
        }
    }

    async function send(
        client, method, path, data, expected
    ) {

        const response = await client.fetch(
            `${API}${path}`,
            {
                method,
                ...(data === undefined ? {} : { data }),
                timeout: 90000
            }
        );

        expect(response.status()).toBe(expected);

        if (expected === 200 || expected === 201) {
            return response.json();
        }
    }

    // ==========================================
    // 1. 사용자 및 관리자 권한
    // ==========================================

    test('SEC-01: 사용자 A와 B의 세션 분리', async () => {

        const a = await get(A, '/auth/me');
        const b = await get(B, '/auth/me');

        expect(a.id).not.toBe(b.id);
        expect(a.email).not.toBe(b.email);
    });

    test('SEC-02: 일반 사용자 관리자 접근 차단', async () => {
        await get(A, '/admin/problems/access', 403);
    });

    test('SEC-03: 일반 사용자 관리자 문제 생성 차단', async () => {

        await send(
            A, 'POST',
            '/admin/problems/generate',
            {}, 403
        );
    });

    test('SEC-04: 일반 사용자 관리자 문제 저장 차단', async () => {

        await send(
            A, 'POST',
            '/admin/problems/save',
            {
                title: 'QA Security Test',
                level: 'EASY',
                category: '기초 입출력',
                time: 5,
                description: '두 정수의 합을 출력하세요.',
                input: '3 5',
                output: '8',
                hint: '두 수를 더하세요.',
                referenceSolution:
                    'a,b=map(int,input().split());print(a+b)',
                referenceSolutions: {
                    Python: 'a,b=map(int,input().split());print(a+b)'
                },
                testCases: [
                    {
                        input: '3 5',
                        expectedOutput: '8'
                    },
                    {
                        input: '10 20',
                        expectedOutput: '30'
                    },
                    {
                        input: '-4 7',
                        expectedOutput: '3'
                    }
                ]
            },
            403
        );
    });

    // ==========================================
    // 2. 코드 임시 저장
    // ==========================================

    test('DRAFT-01: 신규 사용자 임시 저장 데이터', async () => {

        const result = await get(A, '/drafts/1');

        expect(result).toEqual({});
    });

    test('DRAFT-02: 코드 임시 저장', async () => {

        await send(A, 'PUT', '/drafts/1', {
            Python: 'print("User A")'
        }, 200);
    });

    test('DRAFT-03: 코드 복구', async () => {

        const result = await get(A, '/drafts/1');

        expect(result.Python).toBe('print("User A")');
    });

    test('DRAFT-04: 다른 사용자의 코드 조회 차단', async () => {

        const result = await get(B, '/drafts/1');

        expect(result).toEqual({});
    });

    test('DRAFT-05: 사용자 B의 독립적인 코드 저장', async () => {

        await send(B, 'PUT', '/drafts/1', {
            Python: 'print("User B")'
        }, 200);

        const a = await get(A, '/drafts/1');
        const b = await get(B, '/drafts/1');

        expect(a.Python).toBe('print("User A")');
        expect(b.Python).toBe('print("User B")');
    });

    test('DRAFT-06: 여러 언어 동시 저장', async () => {

        await send(A, 'PUT', '/drafts/1', {
            Python: 'print(10)',
            JavaScript: 'console.log(10)'
        }, 200);

        const result = await get(A, '/drafts/1');

        expect(result.Python).toBe('print(10)');
        expect(result.JavaScript).toBe('console.log(10)');
    });

    test('DRAFT-07: 지원하지 않는 언어 차단', async () => {

        await send(A, 'PUT', '/drafts/1', {
            INVALID: 'test'
        }, 400);
    });

    test('DRAFT-08: 코드 길이 초과 차단', async () => {

        await send(A, 'PUT', '/drafts/1', {
            Python: 'x'.repeat(12001)
        }, 400);
    });

    test('DRAFT-09: 존재하지 않는 문제 차단', async () => {
        await get(A, '/drafts/99999999', 404);
    });

    // ==========================================
    // 3. 학습 계획
    // ==========================================

    test('PLAN-01: 신규 사용자 학습 계획', async () => {

        const plans = await get(A, '/learning/plans');

        expect(plans).toEqual([]);
    });

    test('PLAN-02: 학습 계획 생성', async () => {

        const plan = await send(
            A, 'POST', '/learning/plans',
            {
                planDate: DATE,
                title: 'QA 학습 계획',
                targetCount: 3
            }, 200
        );

        expect(plan.title).toBe('QA 학습 계획');
        expect(plan.targetCount).toBe(3);
    });

    test('PLAN-03: 학습 계획 조회', async () => {

        const plans = await get(A, '/learning/plans');

        expect(plans).toHaveLength(1);
        expect(plans[0].planDate).toBe(DATE);
    });

    test('PLAN-04: 학습 계획 수정', async () => {

        await send(A, 'POST', '/learning/plans', {
            planDate: DATE,
            title: '수정된 QA 계획',
            targetCount: 5
        }, 200);

        const plans = await get(A, '/learning/plans');

        expect(plans).toHaveLength(1);
        expect(plans[0].targetCount).toBe(5);
        expect(plans[0].title).toBe('수정된 QA 계획');
    });

    test('PLAN-05: 사용자 간 학습 계획 분리', async () => {

        const plans = await get(B, '/learning/plans');

        expect(plans).toEqual([]);
    });

    test('PLAN-06: 다른 사용자 학습 계획 삭제 차단', async () => {

        await send(
            B, 'DELETE',
            `/learning/plans/${DATE}`,
            undefined, 404
        );

        const plans = await get(A, '/learning/plans');

        expect(plans).toHaveLength(1);
    });

    test('PLAN-07: 잘못된 목표 개수 차단', async () => {

        for (const count of [0, -1, 11]) {

            await send(A, 'POST', '/learning/plans', {
                planDate: DATE,
                title: 'Invalid',
                targetCount: count
            }, 400);
        }
    });

    test('PLAN-08: 빈 제목 차단', async () => {

        await send(A, 'POST', '/learning/plans', {
            planDate: DATE,
            title: '',
            targetCount: 3
        }, 400);
    });

    test('PLAN-09: 잘못된 날짜 차단', async () => {

        await send(A, 'POST', '/learning/plans', {
            planDate: 'invalid-date',
            title: 'Invalid',
            targetCount: 3
        }, 400);
    });

    test('PLAN-10: 학습 계획 삭제', async () => {

        await send(
            A, 'DELETE',
            `/learning/plans/${DATE}`,
            undefined, 204
        );

        expect(
            await get(A, '/learning/plans')
        ).toEqual([]);
    });

    // ==========================================
    // 4. 제출 기록
    // ==========================================

    test('SUB-01: 신규 사용자 제출 기록', async () => {

        expect(
            await get(A, '/submissions/me')
        ).toEqual([]);
    });

    test('SUB-02: 정답 제출 및 기록 저장', async () => {

        test.setTimeout(120000);

        const result = await send(
            A, 'POST', '/problems/1/submit',
            {
                language: 'Python',
                code: 'a,b=map(int,input().split());print(a+b)'
            }, 200
        );

        expect(result.status).toBe('ACCEPTED');

        const records = await get(A, '/submissions/me');

        expect(records).toHaveLength(1);
        expect(records[0].status).toBe('ACCEPTED');
        expect(records[0].passed).toBe(3);
        expect(records[0].total).toBe(3);

        submissionId = records[0].id;
    });

    test('SUB-03: 본인의 제출 상세 조회', async () => {

        const result = await get(
            A, `/submissions/${submissionId}`
        );

        expect(result.id).toBe(submissionId);
        expect(result.language).toBe('Python');
        expect(result.status).toBe('ACCEPTED');
    });

    test('SUB-04: 다른 사용자 제출 목록 분리', async () => {

        expect(
            await get(B, '/submissions/me')
        ).toEqual([]);
    });

    test('SUB-05: 다른 사용자 제출 상세 접근 차단', async () => {

        await get(
            B, `/submissions/${submissionId}`, 404
        );
    });

    test('SUB-06: 학습 대시보드 조회', async () => {

        const result = await get(
            A, '/learning/dashboard'
        );

        expect(result).not.toBeNull();
        expect(typeof result).toBe('object');
    });

    // ==========================================
    // 5. Q&A 질문
    // ==========================================

    test('QNA-01: 질문 작성', async () => {

        await send(
            A, 'POST', '/qa/questions',
            question, 201
        );

        const questions = await get(A, '/qa/questions');

        const created = questions.find(
            item => item.title === question.title
        );

        expect(created).toBeDefined();

        questionId = created.id;
    });

    test('QNA-02: 질문 상세 조회', async () => {

        const result = await get(
            A, `/qa/questions/${questionId}`
        );

        expect(result.title).toBe(question.title);
        expect(result.content).toBe(question.content);
    });

    test('QNA-03: 다른 사용자 공개 질문 조회', async () => {

        const result = await get(
            B, `/qa/questions/${questionId}`
        );

        expect(result.id).toBe(questionId);
    });

    test('QNA-04: 다른 사용자 질문 수정 차단', async () => {

        await send(
            B, 'PUT',
            `/qa/questions/${questionId}`,
            {
                ...question,
                title: 'Unauthorized edit'
            }, 403
        );
    });

    test('QNA-05: 다른 사용자 질문 삭제 차단', async () => {

        await send(
            B, 'DELETE',
            `/qa/questions/${questionId}`,
            undefined, 403
        );
    });

    test('QNA-06: 작성자 질문 수정', async () => {

        await send(
            A, 'PUT',
            `/qa/questions/${questionId}`,
            {
                ...question,
                title: `${question.title} Updated`
            }, 200
        );

        const result = await get(
            A, `/qa/questions/${questionId}`
        );

        expect(result.title).toBe(
            `${question.title} Updated`
        );
    });

    test('QNA-07: 빈 제목 질문 차단', async () => {

        await send(A, 'POST', '/qa/questions', {
            ...question,
            title: ''
        }, 400);
    });

    test('QNA-08: 빈 내용 질문 차단', async () => {

        await send(A, 'POST', '/qa/questions', {
            ...question,
            content: ''
        }, 400);
    });

    test('QNA-09: 제목 길이 초과 차단', async () => {

        await send(A, 'POST', '/qa/questions', {
            ...question,
            title: 'a'.repeat(151)
        }, 400);
    });

    test('QNA-10: 잘못된 언어 차단', async () => {

        await send(A, 'POST', '/qa/questions', {
            ...question,
            language: 'INVALID'
        }, 400);
    });

    // ==========================================
    // 6. Q&A 답변
    // ==========================================

    test('ANSWER-01: 답변 작성', async () => {

        await send(
            B, 'POST',
            `/qa/questions/${questionId}/answers`,
            { content: 'QA 자동화 테스트 답변' },
            201
        );

        const answers = await get(
            A, `/qa/questions/${questionId}/answers`
        );

        expect(answers).toHaveLength(1);

        answerId = answers[0].id;
    });

    test('ANSWER-02: 다른 사용자 답변 수정 차단', async () => {

        await send(
            A, 'PUT',
            `/qa/questions/${questionId}/answers/${answerId}`,
            { content: 'Unauthorized' }, 403
        );
    });

    test('ANSWER-03: 다른 사용자 답변 삭제 차단', async () => {

        await send(
            A, 'DELETE',
            `/qa/questions/${questionId}/answers/${answerId}`,
            undefined, 403
        );
    });

    test('ANSWER-04: 답변 작성자 수정', async () => {

        await send(
            B, 'PUT',
            `/qa/questions/${questionId}/answers/${answerId}`,
            { content: '수정된 QA 답변' }, 200
        );

        const answers = await get(
            A, `/qa/questions/${questionId}/answers`
        );

        expect(answers[0].content).toBe('수정된 QA 답변');
    });

    test('ANSWER-05: 빈 답변 차단', async () => {

        await send(
            B, 'POST',
            `/qa/questions/${questionId}/answers`,
            { content: '' }, 400
        );
    });

    test('ANSWER-06: 질문 작성자가 아닌 사용자 채택 차단', async () => {

        await send(
            B, 'PATCH',
            `/qa/questions/${questionId}/answers/${answerId}/accept`,
            undefined, 403
        );
    });

    test('ANSWER-07: 답변 채택', async () => {

        const result = await send(
            A, 'PATCH',
            `/qa/questions/${questionId}/answers/${answerId}/accept`,
            undefined, 200
        );

        expect(result.accepted).toBe(true);
        expect(result.solved).toBe(true);
    });

    test('ANSWER-08: 답변 채택 취소', async () => {

        const result = await send(
            A, 'PATCH',
            `/qa/questions/${questionId}/answers/${answerId}/accept`,
            undefined, 200
        );

        expect(result.accepted).toBe(false);
        expect(result.solved).toBe(false);
    });

    test('ANSWER-09: 채택 답변 삭제 시 해결 상태 복구', async () => {

        await send(
            A, 'PATCH',
            `/qa/questions/${questionId}/answers/${answerId}/accept`,
            undefined, 200
        );

        const result = await send(
            B, 'DELETE',
            `/qa/questions/${questionId}/answers/${answerId}`,
            undefined, 200
        );

        expect(result.solved).toBe(false);

        const answers = await get(
            A, `/qa/questions/${questionId}/answers`
        );

        expect(answers).toEqual([]);
    });

    test('ANSWER-10: 삭제된 답변 수정 차단', async () => {

        await send(
            B, 'PUT',
            `/qa/questions/${questionId}/answers/${answerId}`,
            { content: 'Deleted answer' }, 404
        );
    });

    // ==========================================
    // 7. 질문 삭제
    // ==========================================

    test('QNA-11: 작성자 질문 삭제', async () => {

        await send(
            A, 'DELETE',
            `/qa/questions/${questionId}`,
            undefined, 200
        );
    });

    test('QNA-12: 삭제된 질문 조회 차단', async () => {

        await get(
            A, `/qa/questions/${questionId}`, 404
        );
    });

    test('QNA-13: 삭제된 질문에 답변 작성 차단', async () => {

        await send(
            B, 'POST',
            `/qa/questions/${questionId}/answers`,
            { content: 'Deleted question' }, 404
        );
    });
});