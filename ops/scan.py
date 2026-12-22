"""Value-free heuristic scan. Run from repository root with full Git history."""
import re, subprocess, pathlib, sys, zipfile
rules = {
    "provider": rb"AIza[\w-]{35}|(?:AKIA|ASIA)[A-Z0-9]{16}|gh[pousr]_[\w]{36}|sk-[\w-]{40,}",
    "private": rb"-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----",
    "assignment": rb"""(?im)^\s*(?:export\s+)?(?:spring\.datasource\.password|DB_PASSWORD|JWT_SECRET|GEMINI_API_KEY|MYSQL_ROOT_PASSWORD|AICOACH_(?:WORKER_KEY|CLEANUP_KEY|ADMIN_INITIAL_PASSWORD)|MIGRATION_PASSWORD)[ \t]*[:=][ \t]*["']?[a-zA-Z0-9+/_.!-]{4,}["']?[ \t]*\r?$""",
}
hits = set()
def check(name, data, bundle=False):
    for kind, pattern in rules.items():
        if re.search(pattern,data): hits.add((kind,name))
    if bundle and re.search(rb'localhost:8080|GEMINI_API_KEY|AICOACH_WORKER_KEY|DB_PASSWORD',data):
        hits.add(('bundle',name))

def git(*args):
    return subprocess.check_output(['git',*args])

history = ['git','-C',sys.argv[1]] if len(sys.argv)>1 else ['git']
objects = subprocess.check_output([*history,'rev-list','--objects','--all']).splitlines()
proc = subprocess.Popen([*history,'cat-file','--batch'],stdin=subprocess.PIPE,stdout=subprocess.PIPE)
count = 0
for item in objects:
    oid, _, path = item.partition(b' ')
    proc.stdin.write(oid+b'\n')
    proc.stdin.flush()
    _, kind, length = proc.stdout.readline().split()
    data = proc.stdout.read(int(length))
    if proc.stdout.read(1)!=b'\n': raise RuntimeError('bad git object')
    if kind in (b'blob',b'commit',b'tag'):
        count += 1
        check(oid[:10].decode()+' '+path.decode(errors='replace'),data)
proc.stdin.close()
if proc.wait(): raise RuntimeError('git cat-file failed')
for name in git('ls-files','-co','--exclude-standard','-z').split(b'\0'):
    if name: check(name.decode(),pathlib.Path(name.decode()).read_bytes())
dist = pathlib.Path('frontend/dist')
if not (dist/'index.html').exists(): raise RuntimeError('Build web first')
for file in dist.rglob('*'):
    if file.is_file(): check(str(file),file.read_bytes(),True)
for pattern in ('build/libs/backend-*.jar','judge-worker/build/libs/judge-worker.jar'):
    jars = list(pathlib.Path('backend').glob(pattern))
    if not jars: raise RuntimeError('Build jars first')
    for jar in jars:
        with zipfile.ZipFile(jar) as archive:
            for entry in archive.namelist():
                if not entry.startswith('BOOT-INF/lib/'):
                    check(str(jar)+'!'+entry, archive.read(entry))
print('history objects checked',count,'findings',len(hits))
for row in sorted(hits): print(*row)
sys.exit(bool(hits))
