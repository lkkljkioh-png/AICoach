"""Disposable local Compose project. Requires trusted local images and Docker."""
if not __debug__: raise RuntimeError("Run without -O")
import os, pathlib, secrets, shutil, ssl, subprocess as sp, tempfile, base64, urllib.request
here = pathlib.Path(__file__).resolve().parent
project = 'coachtest'+secrets.token_hex(6)
env = dict(os.environ, RELEASE='local', DOCKER_GID=os.environ.get('DOCKER_GID','0'),
           AICOACH_ADMIN_EMAIL='admin@example.invalid', AICOACH_FRONTEND_ORIGIN='https://localhost:8443',
           GEMINI_API_KEY='offline-test')
for k in ['MYSQL_ROOT_PASSWORD','DB_PASSWORD','MIGRATION_PASSWORD']:
    env[k] = secrets.token_hex(24)
for k in ['AICOACH_WORKER_KEY','AICOACH_CLEANUP_KEY']:
    env[k] = base64.b64encode(secrets.token_bytes(32)).decode()
with tempfile.TemporaryDirectory(dir=here) as tmp:
    folder = pathlib.Path(tmp)
    shutil.copy(here/'init.sh',folder)
    (folder/'compose.yml').write_text((here/'compose.yml').read_text().replace('127.0.0.1:8443:8443','127.0.0.1::8443'))
    tls = folder/'tls'
    tls.mkdir()
    (tls/'test.cnf').write_text('[req]\ndistinguished_name=dn\n[dn]\n')
    sp.run(['openssl','req','-config','test.cnf','-x509','-newkey','rsa:2048','-nodes','-days','1','-subj','/CN=localhost',
            '-keyout','privkey.pem','-out','fullchain.pem'],cwd=tls,check=True)
    (tls/'privkey.pem').chmod(0o644)  # disposable inside private test directory only
    def dc(*args, **kw):
        return sp.run(['docker','compose','-p',project,'-f','compose.yml',*args],cwd=tmp,env=env,**kw)
    try:
        dc('up','--wait','--wait-timeout','155','--no-build','--pull','never',check=True)
        addr=dc('port','web','8443',capture_output=True,text=True,check=True).stdout.strip()
        assert addr.startswith('127.0.0.1:')
        for path,code in [('/',200),('/internal/ready',404),('/api/auth/me',401),('/api/rankings',200)]:
            try: response=urllib.request.urlopen('https://'+addr+path,context=ssl._create_unverified_context(),timeout=8)
            except urllib.error.HTTPError as error: response=error
            assert response.status==code,(path,response.status)
        print('HTTPS smoke passed')
    finally:
        dc('ps','-a')
        dc('down','-v',check=True)
