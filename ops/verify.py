"""Run from repo root after bootJar, npm ci and Playwright browser installation."""
if not __debug__: raise RuntimeError("Run without -O")
import base64, os, pathlib, secrets, socket, subprocess as sp, time, urllib.request
from contextlib import contextmanager, ExitStack

root = pathlib.Path(__file__).resolve().parents[1]
jar = next((root/'backend/build/libs').glob('backend-*.jar'))
base = {k:v for k,v in os.environ.items() if k.upper() in
        'PATH SYSTEMROOT USERPROFILE APPDATA LOCALAPPDATA HOME TEMP TMP JAVA_HOME'.split()}
secret, app, ddl = [secrets.token_hex(24) for _ in range(3)]
def docker(*args, data=None):
    return sp.check_output(['docker', *args], input=data, timeout=100,
        env=dict(os.environ, MYSQL_ROOT_PASSWORD=secret))

def sql(cid, query):
    return docker('exec','-i',cid,'sh','-c',
        'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -BN -uroot aicoach',
        data=query.encode() if isinstance(query,str) else query)

@contextmanager
def mysql(image='mysql:8.0'):
    cid = docker('run','--rm','--pull=never','-d','--tmpfs','/var/lib/mysql:rw,size=1g',
        '-e','MYSQL_ROOT_PASSWORD','-e','MYSQL_DATABASE=aicoach','-p','127.0.0.1::3306',image).decode().strip()
    try:
        host = docker('port',cid,'3306/tcp').decode().strip()
        for _ in range(100):
            if sp.run(['docker','exec',cid,'sh','-c',
                       'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -h127.0.0.1 -uroot aicoach -e "SELECT 1"'],
                      stdout=sp.DEVNULL,stderr=sp.DEVNULL).returncode == 0:
                break
            time.sleep(.5)
        else:
            raise RuntimeError('Temporary MySQL unavailable')
        yield cid, 'jdbc:mysql://'+host+'/aicoach?sslMode=REQUIRED'
    finally:
        docker('stop',cid)

def wait(url, proc):
    for _ in range(150):
        if proc.poll() is not None: raise RuntimeError('process exited '+url)
        try:
            with urllib.request.urlopen(url,timeout=2) as r:
                if r.status == 200: return
        except OSError: pass
        time.sleep(.5)
    raise RuntimeError('not ready '+url)

def launch(stack, args, env, cwd=root):
    p = sp.Popen(args,env=env,cwd=cwd,stdout=sp.DEVNULL,stderr=sp.STDOUT)
    stack.callback(p.wait,15)
    stack.callback(p.terminate)
    return p

def free(port):
    with socket.socket() as sock: sock.bind(('127.0.0.1',port))

if __name__ == "__main__":
    with mysql() as (cid,url):
        sql(cid, f"""CREATE USER 'runtime'@'%' IDENTIFIED BY '{app}';
        GRANT SELECT,INSERT,UPDATE,DELETE ON aicoach.* TO 'runtime'@'%';
        CREATE USER 'migration'@'%' IDENTIFIED BY '{ddl}';
        GRANT ALL ON aicoach.* TO 'migration'@'%';""")
        env = dict(base, SPRING_PROFILES_ACTIVE='prod', SPRING_DATASOURCE_URL=url,
            SPRING_DATASOURCE_USERNAME='runtime', DB_PASSWORD=app, MIGRATION_USER='migration',
            MIGRATION_PASSWORD=ddl, AICOACH_ADMIN_EMAIL='admin@example.invalid',
            AICOACH_WORKER_KEY=base64.b64encode(secrets.token_bytes(32)).decode(),
            AICOACH_FRONTEND_ORIGIN='https://example.invalid', SERVER_ADDRESS='127.0.0.1',
            SERVER_PORT='18991', AICOACH_QUEUE_PORT='18992')
        cmd = ['java','-jar',str(jar)]
        free(18991)
        free(18992)
        result = sp.run(cmd,env=env,timeout=45,stdout=sp.PIPE,stderr=sp.STDOUT)
        assert result.returncode and not sql(cid,'show tables')
        print('missing key rejected')
        env['GEMINI_API_KEY']='offline-test'
        with ExitStack() as stack:
            p = launch(stack,cmd,env)
            wait('http://127.0.0.1:18991/internal/ready',p)
            print('prod ready')
            for origin,expected in [('',403),('https://evil.invalid',403),('https://example.invalid',201)]:
                req=urllib.request.Request('http://127.0.0.1:18991/api/auth/signup',
                    b'{"email":"restore@example.invalid","nickname":"test","password":"Test-789abc!"}',
                    {'Content-Type':'application/json','Origin':origin})
                try: response=urllib.request.urlopen(req)
                except urllib.error.HTTPError as error: response=error
                assert response.status==expected, response.status
                assert response.headers['X-Content-Type-Options']=='nosniff'
                assert b'stackTrace' not in response.read()
            for attempt in range(11):
                req=urllib.request.Request('http://127.0.0.1:18991/api/auth/login',
                    b'''{"email":"a' OR '1'='1","password":"fake-value"}''',
                    {'Content-Type':'application/json','Origin':origin})
                try: response=urllib.request.urlopen(req)
                except urllib.error.HTTPError as error: response=error
                assert response.status==(401 if attempt<10 else 429), response.status
                assert not response.headers.get('Set-Cookie')
                assert b'password_hash' not in response.read()
            print('invalid login and throttle verified')
        dump=docker('exec',cid,'sh','-c','MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysqldump -uroot --single-transaction --no-tablespaces --set-gtid-purged=OFF aicoach')
        with mysql() as (other,_):
            sql(other,dump)
            q="SELECT count(*) FROM flyway_schema_history WHERE success=1; SELECT count(*) FROM users WHERE password_hash LIKE '$2%'; SELECT count(*) FROM problem_job_limits;"
            assert sql(other,q).split()==sql(cid,q).split()==[b'5',b'1',b'3']
            print('restore verified')
        free(8080)
        free(5173)
        with ExitStack() as stack:
            env.update(SPRING_PROFILES_ACTIVE='qa',SERVER_PORT='8080',GEMINI_API_KEY='',SERVER_ADDRESS='127.0.0.1',
                       SPRING_JPA_HIBERNATE_DDL_AUTO='validate',AICOACH_QA_ISOLATED='1')
            p=launch(stack,cmd,env)
            wait('http://127.0.0.1:8080/api/rankings',p)
            front=root/'frontend'
            vite=launch(stack,['node','node_modules/vite/bin/vite.js','--strictPort'],base,front)
            wait('http://localhost:5173',vite)
            sp.run(['node','node_modules/@playwright/test/cli.js','test','-c','playwright.qa.config.mjs',
                    'isolated.spec.mjs','core.spec.mjs','--grep','AUTH-|SEC-|UI-|API-PROBLEM-MISSING|API-QNA'],env=dict(base,AICOACH_QA_ISOLATED='1'),cwd=front,check=True)
