import { test, expect } from '@playwright/test';
import { execFileSync } from 'node:child_process';

const API = 'http://localhost:8080/api';

test.describe('Docker security QA', () => {

    test.skip(
        process.env.AICOACH_QA_ISOLATED !== '1',
        'QA 환경에서만 실행'
    );

    test.describe.configure({ mode: 'serial' });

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

    test('DOCKER-SEC-01: Docker 실행 상태', async () => {

        const result = execFileSync(
            'docker',
            ['info', '--format', '{{.ServerVersion}}'],
            { encoding: 'utf8' }
        );

        expect(result.trim().length).toBeGreaterThan(0);
    });

    test('DOCKER-SEC-02: 비root 사용자 실행', async () => {

        const result = await run(`
import os
print(os.getuid())
`);

        expect(result.status).toBe('SUCCESS');
        expect(result.output.trim()).toBe('65534');
    });

    test('DOCKER-SEC-03: 루트 파일시스템 쓰기 제한', async () => {

        const result = await run(`
try:
    with open('/qa-test.txt', 'w') as f:
        f.write('test')
    print('WRITABLE')
except OSError:
    print('BLOCKED')
`);

        expect(result.status).toBe('SUCCESS');
        expect(result.output.trim()).toBe('BLOCKED');
    });

    test('DOCKER-SEC-04: 임시 디렉터리 정상 사용', async () => {

        const result = await run(`
import tempfile

with tempfile.TemporaryFile() as f:
    f.write(b'qa')
    f.seek(0)
    print(f.read().decode())
`);

        expect(result.status).toBe('SUCCESS');
        expect(result.output.trim()).toBe('qa');
    });

    test('DOCKER-SEC-05: Docker 소켓 미노출', async () => {

        const result = await run(`
import os
print(os.path.exists('/var/run/docker.sock'))
`);

        expect(result.status).toBe('SUCCESS');
        expect(result.output.trim()).toBe('False');
    });

    test('DOCKER-SEC-06: 외부 네트워크 인터페이스 격리', async () => {

        const result = await run(`
import os
interfaces = os.listdir('/sys/class/net')
print(sorted(interfaces))
`);

        expect(result.status).toBe('SUCCESS');
        expect(result.output.trim()).toBe("['lo']");
    });

    test('DOCKER-SEC-07: Linux capability 제거', async () => {

        const result = await run(`
with open('/proc/self/status') as f:
    for line in f:
        if line.startswith('CapEff:'):
            print(line.split()[1])
`);

        expect(result.status).toBe('SUCCESS');
        expect(result.output.trim()).toMatch(/^0+$/);
    });

    test('DOCKER-SEC-08: 권한 상승 방지 설정', async () => {

        const result = await run(`
with open('/proc/self/status') as f:
    for line in f:
        if line.startswith('NoNewPrivs:'):
            print(line.split()[1])
`);

        expect(result.status).toBe('SUCCESS');
        expect(result.output.trim()).toBe('1');
    });

    test('DOCKER-SEC-09: 출력 크기 제한', async () => {

        test.setTimeout(120000);

        const result = await run(`
print('A' * 100000)
`);

        expect(result.status).toBe('OUTPUT_LIMIT');
    });

    test('DOCKER-SEC-10: 시간 초과 후 정상 실행 복구', async () => {

        test.setTimeout(120000);

        const timeout = await run(`
while True:
    pass
`);

        expect(timeout.status).toBe('TIME_LIMIT');

        const normal = await run(`
print(123)
`);

        expect(normal.status).toBe('SUCCESS');
        expect(normal.output.trim()).toBe('123');
    });
});