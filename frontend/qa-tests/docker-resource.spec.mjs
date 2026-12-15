import { test, expect } from '@playwright/test';
import { execFileSync } from 'node:child_process';

const API = 'http://localhost:8080/api';

test.describe('Docker resource and concurrency QA', () => {

    test.skip(
        process.env.AICOACH_QA_ISOLATED !== '1',
        'QA 환경에서만 실행'
    );

    let client;

    test.beforeAll(async ({ playwright }) => {

        client = await playwright.request.newContext();
    });

    test.afterAll(async () => {

        if (client) await client.dispose();
    });

    async function run(code) {

        const response = await client.post(
            `${API}/problems/1/run`,
            {
                data: {
                    language: 'Python',
                    code
                },
                timeout: 90000
            }
        );

        expect(response.status()).toBe(200);

        return response.json();
    }

    function judgeContainers() {

        const output = execFileSync(
            'docker',
            ['ps', '-a', '--format', '{{.Names}}'],
            { encoding: 'utf8' }
        );

        return output
            .split(/\r?\n/)
            .map(name => name.trim())
            .filter(name =>
                /^aicoach-[0-9a-f-]{36}$/i.test(name)
            );
    }

    async function expectNoContainers() {

        await expect.poll(
            () => judgeContainers(),
            { timeout: 15000 }
        ).toEqual([]);
    }

    // =====================================
    // 1. 자원 제한
    // =====================================

    test('RESOURCE-01: 메모리 512MB 제한', async () => {

        const result = await run(`
from pathlib import Path

paths = [
    '/sys/fs/cgroup/memory.max',
    '/sys/fs/cgroup/memory/memory.limit_in_bytes'
]

for path in paths:
    if Path(path).exists():
        print(Path(path).read_text().strip())
        break
`);

        expect(result.status).toBe('SUCCESS');

        expect(Number(result.output.trim()))
            .toBe(536870912);
    });

    test('RESOURCE-02: CPU 0.5코어 제한', async () => {

        const result = await run(`
from pathlib import Path

if Path('/sys/fs/cgroup/cpu.max').exists():
    quota, period = Path(
        '/sys/fs/cgroup/cpu.max'
    ).read_text().split()
else:
    quota = Path(
        '/sys/fs/cgroup/cpu/cpu.cfs_quota_us'
    ).read_text().strip()

    period = Path(
        '/sys/fs/cgroup/cpu/cpu.cfs_period_us'
    ).read_text().strip()

print(float(quota) / float(period))
`);

        expect(result.status).toBe('SUCCESS');
        expect(Number(result.output.trim())).toBe(0.5);
    });

    test('RESOURCE-03: 프로세스 64개 제한 설정', async () => {

        const result = await run(`
from pathlib import Path

paths = [
    '/sys/fs/cgroup/pids.max',
    '/sys/fs/cgroup/pids/pids.max'
]

for path in paths:
    if Path(path).exists():
        print(Path(path).read_text().strip())
        break
`);

        expect(result.status).toBe('SUCCESS');
        expect(Number(result.output.trim())).toBe(64);
    });

    test('RESOURCE-04: 임시 저장 공간 64MB 제한', async () => {

        const result = await run(`
import os

stats = os.statvfs('/tmp')
print(stats.f_blocks * stats.f_frsize)
`);

        expect(result.status).toBe('SUCCESS');

        expect(Number(result.output.trim()))
            .toBe(67108864);
    });

    // =====================================
    // 2. 컨테이너 정리
    // =====================================

    test('CLEANUP-01: 정상 실행 후 컨테이너 정리', async () => {

        await expectNoContainers();

        const result = await run('print(100)');

        expect(result.status).toBe('SUCCESS');

        await expectNoContainers();
    });

    test('CLEANUP-02: 런타임 오류 후 정리', async () => {

        const result = await run(
            'raise Exception("QA test")'
        );

        expect(result.status).toBe('RUNTIME_ERROR');

        await expectNoContainers();
    });

    test('CLEANUP-03: 시간 초과 후 정리', async () => {

        test.setTimeout(120000);

        const result = await run(
            'while True: pass'
        );

        expect(result.status).toBe('TIME_LIMIT');

        await expectNoContainers();
    });

    test('CLEANUP-04: 출력 초과 후 정리', async () => {

        const result = await run(
            'print("A" * 100000)'
        );

        expect(result.status).toBe('OUTPUT_LIMIT');

        await expectNoContainers();
    });

    // =====================================
    // 3. 제한된 동시 실행
    // =====================================

    test('CONCURRENT-01: 동시 요청 2개 결과 분리', async () => {

        test.setTimeout(120000);

        const results = await Promise.all([
            run('print(101)'),
            run('print(202)')
        ]);

        expect(results[0].status).toBe('SUCCESS');
        expect(results[1].status).toBe('SUCCESS');

        expect(results[0].output.trim()).toBe('101');
        expect(results[1].output.trim()).toBe('202');

        await expectNoContainers();
    });

    test('CONCURRENT-02: 동시 요청 3개 결과 분리', async () => {

        test.setTimeout(120000);

        const numbers = [11, 22, 33];

        const results = await Promise.all(
            numbers.map(number =>
                run(`print(${number})`)
            )
        );

        for (let i = 0; i < numbers.length; i++) {

            expect(results[i].status).toBe('SUCCESS');

            expect(results[i].output.trim())
                .toBe(String(numbers[i]));
        }

        await expectNoContainers();
    });

    test('CONCURRENT-03: 오류 요청과 정상 요청 분리', async () => {

        test.setTimeout(120000);

        const results = await Promise.all([
            run('raise Exception("QA test")'),
            run('print(12345)')
        ]);

        expect(results[0].status)
            .toBe('RUNTIME_ERROR');

        expect(results[1].status)
            .toBe('SUCCESS');

        expect(results[1].output.trim())
            .toBe('12345');

        await expectNoContainers();
    });

    test('CONCURRENT-04: 동시 실행 이후 서비스 복구', async () => {

        const result = await run('print(999)');

        expect(result.status).toBe('SUCCESS');
        expect(result.output.trim()).toBe('999');

        const response = await client.get(
            `${API}/problems`
        );

        expect(response.status()).toBe(200);

        await expectNoContainers();
    });
});