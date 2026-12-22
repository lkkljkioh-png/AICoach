"""Run both checked-in browser suites on disposable MySQL; no live Gemini."""
from verify import *
import json, tempfile

front=root/'frontend'
failed=[]
admin=secrets.token_hex(20)
def suite(name, options, **flags):
    with tempfile.TemporaryDirectory() as tmp:
        result=sp.run(['node','node_modules/@playwright/test/cli.js','test',*options,
            '--workers=1','--reporter=json','--trace=off','--timeout=120000','--output='+tmp],
            cwd=front,env=dict(base,AICOACH_QA_ISOLATED='1',AICOACH_QA_ADMIN_PASSWORD=admin,
            AICOACH_ADMIN_EMAIL='qaadmin@example.invalid',**flags),stdout=sp.PIPE,timeout=2400)
        data=json.loads(result.stdout)
        print(name,data['stats'],flush=True)
        def report(node):
            for suite in node.get('suites',[]): report(suite)
            for spec in node.get('specs',[]):
                if not spec['ok']: print(spec['file'],spec['line'],flush=True)
        report(data)
        if result.returncode or data['stats']['skipped']: failed.append(name)

for port in (8080,5173,19421,19422): free(port)
qa=['-c','playwright.qa.config.mjs']
with ExitStack() as stack:
    vite=launch(stack,['node','node_modules/vite/bin/vite.js','--strictPort'],base,front)
    wait('http://localhost:5173',vite)
    for queued in (False,True):
        with mysql('mysql:8.4') as (cid,url), ExitStack() as processes:
            common=dict(base,AICOACH_ENV='qa-'+secrets.token_hex(6),AICOACH_WORKER_PORT='19421',
                AICOACH_QUEUE_PORT='19422',AICOACH_QUEUE_ENABLED=str(queued).lower(),
                AICOACH_WORKER_CAPACITY='1' if queued else '3',
                AICOACH_WORKER_KEY=base64.b64encode(secrets.token_bytes(32)).decode())
            api=dict(common,SPRING_PROFILES_ACTIVE='qa',SPRING_DATASOURCE_URL=url,
                SPRING_DATASOURCE_USERNAME='root',SPRING_DATASOURCE_PASSWORD=secret,
                SPRING_FLYWAY_ENABLED='true', SPRING_FLYWAY_LOCATIONS='classpath:db/migration,classpath:db/judge-queue',
                SPRING_JPA_HIBERNATE_DDL_AUTO='validate',SERVER_ADDRESS='127.0.0.1',
                AICOACH_ADMIN_EMAIL='qaadmin@example.invalid',AICOACH_ADMIN_INITIAL_PASSWORD=admin,
                AICOACH_ADMIN_BOOTSTRAP_ENABLED='true')
            p=launch(processes,['java','-jar',str(jar),'--aicoach.rate-limit.qa-multiplier=50',
                '--aicoach.judge.max-concurrent='+common['AICOACH_WORKER_CAPACITY']],api)
            wait('http://127.0.0.1:8080/api/rankings',p)
            sql(cid,(root/'database/seed.sql').read_bytes())
            if not queued:
                suite('offline',qa+['worker-offline.spec.mjs'],AICOACH_QA_WORKER_DOWN='1')
            worker=launch(processes,['java','-jar','backend/judge-worker/build/libs/judge-worker.jar'],common)
            time.sleep(2)
            if worker.poll() is not None: raise RuntimeError('worker unavailable')
            if queued:
                suite('queue',qa+['judge-ui.spec.mjs','problem-jobs.spec.mjs'],AICOACH_QA_JUDGE_UI='1')
            else:
                suite('tests',['-c','ops-headless.mjs'])
                suite('direct',qa+[p.name for p in sorted((front/'qa-tests').glob('*.spec.mjs'))
                          if p.stem.split('.')[0] not in ('worker-offline','judge-ui','problem-jobs')])
if failed: raise RuntimeError(str(failed))
