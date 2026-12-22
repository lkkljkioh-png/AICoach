"""Disposable encrypted recovery and image rollback. No real credentials."""
if not __debug__: raise RuntimeError("Run without -O")
import os, pathlib, secrets, shutil, subprocess as sp, tempfile, base64, json, time, requests
import urllib3
from contextlib import contextmanager
urllib3.disable_warnings(urllib3.exceptions.InsecureRequestWarning)
here=pathlib.Path(__file__).resolve().parent
env=dict(os.environ, RELEASE='local', DOCKER_GID=os.environ.get('DOCKER_GID','0'),
         AICOACH_ADMIN_EMAIL='admin@example.invalid', AICOACH_FRONTEND_ORIGIN='https://localhost:8443',
         GEMINI_API_KEY='offline-test', JUDGE_LIMIT='1')
for k in ['MYSQL_ROOT_PASSWORD','DB_PASSWORD','MIGRATION_PASSWORD']:
    env[k]=secrets.token_hex(24)
for k in ['AICOACH_WORKER_KEY','AICOACH_CLEANUP_KEY']:
    env[k]=base64.b64encode(secrets.token_bytes(32)).decode()
account={'email':'drill@example.invalid','password':secrets.token_hex(15)}
def docker(*args,data=None,ok=True):
    p=sp.run(['docker',*args],input=data,stdout=sp.PIPE,stderr=sp.PIPE,env=env,timeout=320)
    if ok and p.returncode:
        raise RuntimeError('docker failed '+args[0])
    if not ok: assert p.returncode
    return p.stdout
@contextmanager
def project(folder,old):
    name='drill'+secrets.token_hex(6)
    yml=folder/'compose.yml'
    config=(here/'compose.yml').read_text().replace('127.0.0.1:8443:8443','127.0.0.1::8443')
    if old:
        config=config.replace('aicoach-mysql:8.4.13-1','mysql:8.0').replace('    cap_drop: [ALL]','')
    yml.write_text(config)
    def dc(*args,**kw):
        return docker('compose','-p',name,'-f',str(yml),*args,**kw)
    try:
        dc('up','-d','--wait','--no-build','--pull','never','db')
        yield dc
    finally:
        dc('down','-v','--timeout','8')
def query(dc,q,ok=True):
    return dc('exec','-T','db','sh','-c','MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot --default-character-set=utf8mb4 -BN aicoach',
              data=q if isinstance(q,bytes) else q.encode(),ok=ok)
def snapshot(dc):
    names=query(dc,'SHOW TABLES').decode().split()
    assert {'users','experience','problems','submissions','judge_jobs'}<=set(names)
    tables=','.join('aicoach.'+n for n in names)
    q=';'.join('SELECT COUNT(*) FROM '+n for n in names)
    counts=list(map(int,query(dc,q).split()))
    checks=query(dc,'CHECKSUM TABLE '+tables+' EXTENDED')
    assert b'NULL' not in checks
    print('rows',dict(zip(names,counts)))
    assert query(dc,'SELECT sum(xp) FROM experience').strip()==b'10'
    return counts,checks
def start(dc):
    dc('up','-d','--wait','--wait-timeout','180','--no-build','--pull','never')
    addr=dc('port','web','8443').decode().strip()
    assert addr.startswith('127.0.0.1:')
    return 'https://'+addr
def exercise(url,create=False,submit=True):
    s=requests.Session()
    s.trust_env=False
    s.verify=False
    s.headers['Origin']=env['AICOACH_FRONTEND_ORIGIN']
    def post(path,body):
        r=s.post(url+'/api/'+path,json=body,headers={'Idempotency-Key':secrets.token_hex(16)},timeout=135)
        assert r.ok,(path,r.status_code)
        return r.json()
    if create: post('auth/signup',dict(account,nickname='drill'))
    post('auth/login',account)
    assert s.get(url+'/api/auth/me',timeout=5).ok
    assert s.get(url+'/internal/ready',timeout=5).status_code==404
    other=requests.Session()
    other.trust_env=False
    assert other.post(url+'/api/auth/logout',verify=False,timeout=5).status_code==403
    if submit:
        t=time.monotonic()
        assert post('problems/1/submit',dict(language='Python',code='print(sum(map(int,input().split())))',learningMode='DIRECT'))['status']=='ACCEPTED'
        print('accepted seconds',round(time.monotonic()-t,2))
        if not create:
            for language,code in [
                ('JavaScript',"console.log(require('fs').readFileSync(0,'utf8').trim().split(/\\s+/).map(Number).reduce((a,b)=>a+b))"),
                ('Java','public class Main { public static void main(String[] args){var s=new java.util.Scanner(System.in);System.out.println(s.nextInt()+s.nextInt());}}'),
                ('C','#include <stdio.h>\nint main(){int a,b;scanf("%d%d",&a,&b);printf("%d",a+b);return 0;}'),
                ('C++','#include <iostream>\nint main(){int a,b;std::cin>>a>>b;std::cout<<a+b;}')]:
                result=post('problems/1/submit',dict(language=language,code=code,learningMode='DIRECT'))
                assert result['status']=='ACCEPTED',language
                print('accepted',language)
def measure(dc):
    print('db',query(dc,"SELECT version(),plugin FROM mysql.user WHERE user='runtime'").decode().strip())
    t=time.monotonic()
    query(dc,'SELECT count(*) FROM submissions WHERE user_id=1;'*100)
    print('100 SQL seconds',round(time.monotonic()-t,3),'memory',docker('stats','--no-stream','--format','{{.MemUsage}}',dc('ps','-q','db').decode().strip()).decode().strip())

with tempfile.TemporaryDirectory(dir=here) as tmp:
    folder=pathlib.Path(tmp)
    shutil.copy(here/'init.sh',folder)
    tls=folder/'tls'
    tls.mkdir()
    (tls/'test.cnf').write_text('[req]\ndistinguished_name=dn\n[dn]\n')
    sp.run(['openssl','req','-config','test.cnf','-x509','-newkey','rsa:2048','-nodes','-days','1','-subj','/CN=localhost',
            '-keyout','privkey.pem','-out','fullchain.pem'],cwd=tls,check=True,stderr=sp.DEVNULL)
    (tls/'privkey.pem').chmod(0o644)
    box=docker('run','--rm','-d','--network','none','--read-only','--tmpfs','/keys:size=2m,mode=0700',
        '-v',str(here/'archive.sh')+':/archive.sh:ro','coach52-tools','sleep','1800').decode().strip()
    def age(cmd,data=None,ok=True):
        return docker('exec','-i',box,'bash','-eo','pipefail','-c',cmd,data=data,ok=ok)
    try:
        age('age-keygen -o /keys/id 2>/dev/null; age-keygen -o /keys/wrong 2>/dev/null')
        seal='bash /archive.sh seal "$(age-keygen -y /keys/id)"'
        with project(folder,True) as source:
            url=start(source)
            query(source,(here.parent/'database/seed.sql').read_bytes())
            exercise(url,True)
            measure(source)
            source('stop','web','worker','api')
            before=snapshot(source)
            t=time.monotonic()
            dump=source('exec','-T','db','sh','-c','MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysqldump -uroot --single-transaction --no-tablespaces --set-gtid-purged=OFF aicoach')
            age(seal+' > /keys/data',dump)
            print('backup seconds',round(time.monotonic()-t,3))
            encrypted=age('cat /keys/data')
            assert encrypted.startswith(b'age-encryption.org/v1') and account['email'].encode() not in encrypted and b'CREATE TABLE' not in encrypted
            age('head -c 100 /keys/data >/keys/broken')
            for key,file in [('wrong','data'),('id','broken'),('id','missing')]:
                assert not age('bash /archive.sh open /keys/'+key+' /keys/'+file,ok=False)
            age(seal+' >/dev/full',dump,False)
            print('wrong key, corrupt, missing, ENOSPC rejected')
        with project(folder,False) as target:
            assert not query(target,'SHOW TABLES')
            age(seal+' > /keys/badsql',b'INSERT INTO absent_table VALUES(1);')
            query(target,age('bash /archive.sh open /keys/id /keys/badsql'),False)
            assert not query(target,'SHOW TABLES')
            print('restore SQL error rejected')
            t=time.monotonic()
            query(target,age('bash /archive.sh open /keys/id /keys/data'))
            print('restore seconds',round(time.monotonic()-t,3))
            assert before==snapshot(target)
            url=start(target)
            exercise(url)
            measure(target)
            stable=snapshot(target)
            target('stop','web','worker','api')
            bad='drillbad'+secrets.token_hex(6)
            docker('build','-t',bad,'-',data=b'FROM aicoach-api:local\nLABEL drill=unhealthy\n')
            try:
                override=folder/'failed.yml'
                override.write_text('services:\n  api:\n    image: '+bad+'\n    healthcheck:\n      test: ["CMD","false"]\n      interval: 2s\n      retries: 4\n')
                target('-f',str(override),'up','-d','--no-build','--wait','api',ok=False)
                cid=target('-f',str(override),'ps','-q','api').decode().strip()
                assert docker('inspect','--format','{{.State.Health.Status}}',cid).strip()==b'unhealthy'
                url=start(target)
                assert stable==snapshot(target)
                exercise(url,submit=False)
                print('unhealthy release rolled back')
            finally:
                docker('image','rm',bad)
    finally:
        docker('stop','-t','1',box)
