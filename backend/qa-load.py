"""Local, disposable STEP 3 runner. Invoke via qa-load.ps1."""
import ctypes, csv
import collections, concurrent.futures as cf, json, math, os, secrets, shutil
import socket, statistics, subprocess as sp, sys, tempfile, threading, time, uuid
from pathlib import Path
import base64, bcrypt, psutil, requests

out = Path(sys.argv[1]).resolve()
out.mkdir(exist_ok=True)
tag = 'qa-' + uuid.uuid4().hex
secret = secrets.token_hex(24)
base = {k:v for k,v in os.environ.items() if k.upper() in
        'PATH SYSTEMROOT USERPROFILE APPDATA LOCALAPPDATA HOME TEMP TMP'.split()}
base.update(AICOACH_ENV=tag, AICOACH_WORKER_KEY=base64.b64encode(secrets.token_bytes(32)).decode(),
            AICOACH_QUEUE_ENABLED='true', AICOACH_WORKER_PORT='19335', AICOACH_QUEUE_PORT='19336')
db = app = worker = monitor = secondary = None
events, samples, jobs, failures = [], [], {}, []
phase = 'setup'
halt = threading.Event()
clock = time.perf_counter
origin = clock()
report = dict(run=tag, phases={}, failures=failures)
tmp = tempfile.TemporaryDirectory(prefix=tag)
base['TEMP'] = base['TMP'] = tmp.name

def check(ok, reason):
    if not ok:
        raise RuntimeError(reason)

def docker(*args, data=None):
    return sp.check_output(['docker', *args], input=data, text=True, encoding='utf8',
                           timeout=30, env=dict(os.environ, MYSQL_ROOT_PASSWORD=secret)).strip()

def sql(q):
    return docker('exec','-i',db,'sh','-c',
                  'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --default-character-set=utf8mb4 -BN -uroot aicoach',data=q)

def containers():
    return docker('ps','-aq','--no-trunc','--filter','label=aicoach_env='+tag).split()

def stop(p):
    if p and p.poll() is None:
        p.kill()
        p.wait(10)

def compile_sampler():
    src=Path(tmp.name)
    manifest=src/'MANIFEST.MF'
    manifest.write_text('Premain-Class: LoadMetrics'+chr(10))
    sp.run(['javac','-d',tmp.name,'LoadMetrics.java'],check=True,timeout=30)
    sp.run(['jar','cfm',str(src/'metrics.jar'),str(manifest),'-C',tmp.name,'LoadMetrics.class'],check=True,timeout=30)

def pulse():
    prev=None
    with (out/'heartbeat.jsonl').open('a') as f:
        while not halt.is_set():
            wall,mono=time.time(),time.monotonic()
            beat=dict(wall=wall,mono=mono,phase=phase,pid=os.getpid())
            if prev:
                delta=max(wall-prev[0],mono-prev[1])
                if delta>3:
                    gap=dict(start=prev[0],end=wall,seconds=delta,phase=phase)
                    report.setdefault('gaps',[]).append(gap)
                    beat['gap']=gap
            print(json.dumps(beat),file=f,flush=True)
            prev=wall,mono
            halt.wait(1)

def docker_samples():
    with (out/'docker.jsonl').open('a') as f:
        while not halt.wait(12):
            try:
                ids=[db]+containers()
                # --rm runners can exit while the CLI waits for its CPU sample.
                # Preserve successful rows and explicitly count missing IDs.
                result=sp.run(['docker','stats','--no-stream','--format','{{json .}}',*ids],
                              text=True,capture_output=True,timeout=30)
                stats=[json.loads(line) for line in result.stdout.splitlines() if line.strip()]
                sample=dict(wall=time.time(),phase=phase,stats=stats,requested=len(ids))
                if result.returncode or len(stats)!=len(ids):
                    sample['error']='partial' if stats else 'unavailable'
                print(json.dumps(sample),file=f,flush=True)
            except Exception as e:
                print(json.dumps(dict(wall=time.time(),error=type(e).__name__)),file=f,flush=True)

def jvm(name):
    with (out/(name+'.csv')).open() as f:
        return list(csv.DictReader(f))

def launch(name, jar, args, env):
    with (out/(name+'.log')).open('ab') as log:
        return sp.Popen(['java','-XX:NativeMemoryTracking=summary',
            '-javaagent:'+str(Path(tmp.name)/'metrics.jar')+'='+str(out/(name+'.csv')),'-jar',jar,*args],env=env,stdout=log,stderr=sp.STDOUT)

def api():
    global app
    addr = docker('port',db,'3306/tcp')
    check(addr.startswith('127.0.0.1:') and addr[10:].isdigit(),'DB binding')
    username,pw='root',secret
    if '--faults' in sys.argv:
        username='qa_app'
        pw=sql("CREATE USER 'qa_app'@'%' IDENTIFIED BY RANDOM PASSWORD").split(chr(9))[2]
        sql("GRANT ALL ON aicoach.* TO 'qa_app'@'%'")
    app = launch('api','build/libs/backend-0.0.1-SNAPSHOT.jar',[
        '--spring.config.location=classpath:/application.properties','--spring.profiles.active=migration-qa',
        '--spring.datasource.hikari.register-mbeans=true','--server.port=18335','--server.address=127.0.0.1',
        '--spring.flyway.locations=classpath:db/migration,classpath:db/judge-queue'],
        dict(base, SPRING_DATASOURCE_URL='jdbc:mysql://'+addr+'/aicoach?allowPublicKeyRetrieval=true&useSSL=false',
             SPRING_DATASOURCE_USERNAME=username, SPRING_DATASOURCE_PASSWORD=pw))
    for _ in range(90):
        check(app.poll() is None,'API stopped')
        try:
            if sessions[0].get(url+'/problems',timeout=2).status_code==200:
                return
        except requests.RequestException:
            pass
        time.sleep(1)
    raise TimeoutError('API')

def start():
    global worker
    worker = launch('worker','judge-worker/build/libs/judge-worker.jar',[],base)
    time.sleep(1)
    check(worker.poll() is None,'Worker stopped')

def guard():
    high = 0
    while not halt.wait(4):
        try:
            vm = psutil.virtual_memory()
            cpu = psutil.cpu_percent()
            high = high+1 if cpu>97 else 0
            check(vm.available>1100*1024**2 and high<5 and shutil.disk_usage(out).free>2*1024**3,f'resource stop CPU={cpu} available={vm.available} disk={shutil.disk_usage(out).free}')
            row = dict(t=round(clock()-origin,2),wall=time.time(),phase=phase,cpu=cpu,ram=vm.percent,
                       availableMB=vm.available//1024**2,containers=len(containers()),
                       logs=sum(p.stat().st_size for p in out.glob('*.log')),
                       temp=sum(1 for p in Path(tmp.name).rglob('*')))
            for name,p in [('api',app),('worker',worker),('secondary',secondary)]:
                if p and p.poll() is None:
                    try:
                        proc=psutil.Process(p.pid)
                        row[name+'MB']=proc.memory_info().rss//1024**2
                        row[name+'Threads']=proc.num_threads()
                    except psutil.NoSuchProcess:
                        pass
            values=sql('''select (select variable_value from performance_schema.global_status
                    where variable_name='Threads_connected'),
                    (select variable_value from performance_schema.global_status where variable_name='Threads_running'),
                    count(*),coalesce(max(timestampdiff(microsecond,ready_at,utc_timestamp(6))) div 1000,0),
                    (select count(*) from problem_jobs where finished_at is null),
                    (select count(*) from judge_jobs where state='RUNNING')
                    from judge_jobs where state='QUEUED' ''')
            row.update(zip(('connections','mysqlRunning','queued','oldestReadyMs','problemActive','running'),map(int,values.split())))
            check(row['containers']<=6 and row['logs']<100_000_000,'container or log limit')
            if phase.startswith('burst') and '--probe' in sys.argv:
                row['dbState']=sql("select command,coalesce(state,''),count(*),max(time) from information_schema.processlist group by command,state")
                row['states']=sql('select state,count(*) from judge_jobs group by state')
                if len(samples)>0 and samples[-1].get('phase')==phase and not (out/(phase+'.txt')).exists():
                    with (out/(phase+'.txt')).open('w') as f:
                        sp.run(['jcmd',str(app.pid),'Thread.print'],stdout=f,timeout=10)
            samples.append(row)
            with (out/'resources.jsonl').open('a') as f:
                print(json.dumps(row),file=f)
        except Exception as e:
            failures.append('monitor '+str(e))
            halt.set()
            stop(worker)
            stop(secondary)
            return

url='http://127.0.0.1:18335/api'
sessions=[requests.Session() for _ in range(50)]
password=secrets.token_hex(12)
for s in sessions:
    s.trust_env=False
    s.headers.update(Origin='http://localhost:5173')

def http(i,path,body=None,key=None,want=(200,),group='api'):
    check(not halt.is_set() and len(events)<150000,'stopped or request limit')
    t=clock()
    headers={'Prefer':'respond-async','Idempotency-Key':key} if key else {}
    try:
        r=sessions[i].request('GET' if body is None else 'POST',url+path,json=body,
                          headers=headers,timeout=15,allow_redirects=False)
    except requests.RequestException:
        events.append((phase,group,0,round((clock()-t)*1000,2),round(clock()-origin,2)))
        raise
    status=r.status_code
    events.append((phase,group,status,round((clock()-t)*1000,2),round(clock()-origin,2)))
    check(status in want,f'{path} HTTP {status}')
    if status>=400:
        if status in (429,503):
            check(r.headers.get('Retry-After')=='3','retry header')
        error=r.json()
        check(error.get('status')==status and set(error)<=set('timestamp status error path'.split()),'error payload '+str(list(error)))
        return None
    return r.json()

def parallel(n,fn):
    with cf.ThreadPoolExecutor(n) as pool:
        return list(pool.map(fn,range(n)))

def login(n):
    for offset in range(0,n,10):
        if offset:
            check(not halt.wait(61),'monitor stop')
        parallel(min(n-offset,10),lambda j:http(j+offset,'/auth/login',
            dict(email=f'qa{j+offset}@example.invalid',password=password),group='login'))
    check(len({s.cookies.get('AICOACH_MIGRATION_QA_SESSION') for s in sessions[:n]})==n,'session collision')

code='print(sum(map(int,input().split())))'
def enqueue(i,kind='run',problem=1,source=code,key=None,want=(202,)):
    key=key or uuid.uuid4().hex
    value=http(i,f'/problems/{problem}/{kind}',dict(language='Python',code=source),key,want,'admission')
    if value:
        jid=value['jobId']
        check(jobs.setdefault(jid,(phase,i,kind,key))==(phase,i,kind,key),'duplicate id')
        return jid

def wait(i,jid,target='COMPLETED'):
    running=False
    for _ in range(360):
        v=http(i,'/judge/jobs/'+jid,group='poll')
        state=v['jobStatus']
        if state==target:
            if state=='COMPLETED':
                check(v['result']['status']==('SUCCESS' if jobs[jid][2]=='run' else 'ACCEPTED'),'verdict '+v['result']['status'])
            return
        check(state in ('QUEUED','RUNNING') and not (running and state=='QUEUED' and not phase.startswith('crash')),'transition '+state)
        running=state=='RUNNING'
        time.sleep(.8)
    raise TimeoutError(jid)

def summary(values):
    v=sorted(values)
    return dict(count=len(v),mean=round(statistics.mean(v),2),
                **{f'p{k}':v[math.ceil(k*len(v)/100)-1] for k in (50,95,99)}) if v else {}

def save():
    report['http']=collections.Counter(e[2] for e in events)
    report['requests']=len(events)
    report['latencyMs']={g:summary(e[3] for e in events if e[1]==g) for g in {e[1] for e in events}}
    report['peaks']={k:max((row.get(k,0) for row in samples),default=0) for k in
                     ('cpu','ram','connections','apiMB','workerMB','apiThreads','workerThreads','containers')}
    (out/'report.json').write_text(json.dumps(report,indent=2),encoding='utf8')
    (out/'requests.json').write_text(json.dumps(events))

def run(name,fn):
    global phase
    phase=name
    print(name,flush=True)
    t=clock()
    result=report['phases'][name]={'status':'FAIL'}
    try:
        fn()
        check(not halt.is_set(),'monitor')
        result['status']='PASS'
    finally:
        rows=[e for e in events if e[0]==name]
        elapsed=clock()-t
        result.update(seconds=round(elapsed,2),http=collections.Counter(e[2] for e in rows),
                      rps=round(len(rows)/elapsed,3),ms={g:summary(e[3] for e in rows if e[1]==g) for g in {e[1] for e in rows}})
        save()

def recovery(both):
    jid=enqueue(0,'submit',source='import time;time.sleep(2);'+code)
    wait(0,jid,'RUNNING')
    for _ in range(60):
        active=containers()
        if active:
            break
        time.sleep(.1)
    check(active,'missing running container')
    t=clock()
    if both:
        stop(app)
    stop(worker)
    if both:
        api()
        login(10)
    start()
    lease=sql(f"select state,lease_until>utc_timestamp(6) from judge_jobs where id='{uuid.UUID(jid)}'")
    if both:
        check(lease=='RUNNING\t1','lost live lease')
    wait(0,jid)
    report['phases'][phase]['recoverySeconds']=round(clock()-t,2)
    check(not set(active).intersection(containers()),'orphan')
    check(int(sql(f"select attempts from judge_jobs where id='{uuid.UUID(jid)}'"))==2,'lease retry')

def saturation():
    stop(worker)
    a=parallel(4,lambda _:enqueue(0,key='same'))
    check(len(set(a))==1,'duplicate replay')
    for _ in range(5):
        enqueue(0)
    enqueue(0,want=(429,))
    for i in range(1,5):
        for _ in range(6):
            enqueue(i)
    parallel(5,lambda i:enqueue(i+5,want=(503,)))
    check(sql("select count(*) from judge_jobs where state='QUEUED'")=='30','capacity')
    start()
    for jid,(p,i,_,_) in jobs.copy().items():
        if p==phase:
            wait(i,jid)

def security():
    fixture=json.loads(sp.check_output(['node','--input-type=module','-e',
        "import {createProblem} from '../frontend/qa-tests/problemFixture.mjs'; console.log(JSON.stringify(createProblem()))"],encoding='utf8'))
    path='/learning/personalized-problems/'
    http(0,path+'save',fixture,'personal',(202,))
    jid=enqueue(0,source='import time;time.sleep(2);'+code)
    sub=sql('select min(id) from submissions')
    def probe(i):
        i+=1
        http(i,'/judge/jobs/'+jid,want=(404,))
        http(i,'/judge/jobs/'+jid+'/cancel',{},want=(404,))
        http(i,'/submissions/'+sub,want=(404,))
        http(i,'/admin/problems/jobs/personal',want=(403,))
    parallel(9,probe)
    wait(0,jid)
    for _ in range(240):
        v=http(0,path+'jobs/personal')
        if v['jobStatus']=='COMPLETED':
            break
        check(v['jobStatus'] not in ('FAILED','TIMEOUT','CANCELLED'),'validation failed')
        time.sleep(1)
    check(v['jobStatus']=='COMPLETED' and v['result']['passed']==25,'validation timeout')
    pid=int(sql('select problem_id from personal_problem_owners'))
    http(0,f'/problems/{pid}')
    parallel(9,lambda i:http(i+1,f'/problems/{pid}',want=(404,)))
    wait(0,enqueue(0,'submit',pid))
    check(sql(f'select count(*) from experience where problem_id={pid}')=='0','personal XP')
    check(sql('select count(*) from problem_jobs')=='1','unauthorized change')

def wave(n,burst):
    barrier=threading.Barrier(n,timeout=25)
    def visit(i):
        if not burst:
            time.sleep(i*0.32)
        http(i,'/problems')
        http(i,'/problems/1')
        for kind in ['run','submit']:
            if burst:
                barrier.wait(timeout=180)
            for attempt in range(36):
                jid=enqueue(i,kind,want=(202,503))
                if jid:
                    break
                time.sleep(3+i*.01)
            check(jid,'starvation')
            wait(i,jid)
        http(i,'/submissions/me')
        http(i,'/learning/dashboard')
    def guarded(i):
        try:
            visit(i)
        except Exception:
            barrier.abort()
            raise
    parallel(n,guarded)

def check_continuity(minutes, waves, stamps):
    gap=max(b-a for a,b in zip(stamps,stamps[1:]))
    report['phases'][phase].update(waves=waves,maxSampleGapSeconds=round(gap,2))
    check(not any(g['seconds']>15 and g['phase']==phase for g in report.get('gaps',[])),'heartbeat gap')
    check(gap<=15 and waves>=minutes*4,'interrupted soak or missed load cycles')

def soak(minutes):
    begin=clock()
    end=begin+60*minutes
    waves=0
    for _ in range(minutes*5):
        t=clock()
        if t>=end:
            break
        wave(3,False)
        waves+=1
        check(not halt.wait(max(0,min(end,t+15)-clock())),'monitor stop')
    check(clock()>=end,'short soak')
    stamps=[begin-origin]+[r['t'] for r in samples if r['phase']==phase]+[clock()-origin]
    check_continuity(minutes,waves,stamps)

def audit():
    rows=sql("""select id,state,attempts,kind,request_key,user_id,problem_id,
        timestampdiff(microsecond,created_at,started_at) div 1000,
        timestampdiff(microsecond,started_at,finished_at) div 1000,
        submission_id from judge_jobs""").splitlines()
    (out/'job-states.tsv').write_text('\n'.join(rows))
    check(len(rows)==len(jobs),'job count')
    paid=set()
    submissions=0
    timings=collections.defaultdict(list)
    for line in rows:
        jid,state,tries,kind,key,user,pid,q,x,sid=line.split('\t')
        p,i,k,request=jobs[jid]
        check((state,kind,key,int(user))==('COMPLETED',k.upper(),request,i+1),'job mismatch')
        check(int(tries)==(2 if p.startswith('crash') or (p=='multi' and i==0) else 1),'extra execution '+p)
        check((sid!='NULL')==(k=='submit'),'result linkage')
        if k=='submit':
            submissions+=1
            if pid=='1':
                paid.add(int(user))
        timings[p+'-'+k].append((int(q),int(x)))
    check(int(sql('select count(*) from submissions'))==submissions,'submission count')
    check(sql("""select count(*) from judge_jobs j left join submissions s on s.id=j.submission_id
        where j.kind='SUBMIT' and (s.id is null or s.user_id<>j.user_id or s.problem_id<>j.problem_id
        or s.status<>'ACCEPTED')""")=='0','submission owner')
    xp=sql('select user_id,problem_id,xp from experience').splitlines()
    check(sorted(xp)==sorted(f'{i}\t1\t10' for i in paid),'XP mismatch')
    report['phases'][phase]['innodbDeadlocksCumulative']=int(sql("SELECT COUNT FROM information_schema.innodb_metrics WHERE name='lock_deadlocks'").split()[-1])
    report.update(jobs=len(rows),submissions=submissions,xp=len(xp)*10,
        timingsMs={p:dict(queue=summary(a for a,b in v),execution=summary(b for a,b in v),
                          total=summary(a+b for a,b in v)) for p,v in timings.items()})
    save()

def main():
    global db,monitor
    compile_sampler()
    if '--repeat30' in sys.argv:
        check(psutil.virtual_memory().available>1536*1024**2,'low memory before repeat')
    for port in [18335,19335,19336,19337]:
        with socket.socket() as s:
            s.bind(('127.0.0.1',port))
    db=docker('run','--rm','--pull=never','-d','-p','127.0.0.1::3306','-e','MYSQL_ROOT_PASSWORD',
              '-e','MYSQL_DATABASE=aicoach','mysql:8.0')
    check(len(db)==64,'mysql')
    for _ in range(80):
        try:
            docker('exec',db,'mysqladmin','ping','-h127.0.0.1','--silent')
            break
        except sp.CalledProcessError:
            time.sleep(1)
    else:
        raise TimeoutError('mysql readiness')
    api()
    sql(Path('../database/seed.sql').read_text(encoding='utf8'))
    hashed=bcrypt.hashpw(password.encode(),bcrypt.gensalt(10,prefix=b'2a')).decode()
    sql('insert into users(id,created_at,email,nickname,password_hash) values '+
        ','.join(f"({i+1},now(),'qa{i}@example.invalid','qa{i}','{hashed}')" for i in range(50)))
    monitor=threading.Thread(target=guard,daemon=True)
    monitor.start()
    for fn in (pulse,docker_samples):
        sampler=threading.Thread(target=fn,daemon=True)
        samplers.append(sampler)
        sampler.start()
    run('login10',lambda:login(10))
    if any(arg in sys.argv for arg in ('--faults','--multi','--fair','--expanded')):
        import qa_ops
        qa_ops.exercise(sys.modules[__name__])
        return
    if '--repeat30' in sys.argv:
        start()
        run('soak30',lambda:soak(30))
        audit()
        run('idle',lambda:halt.wait(90))
        check(int(jvm('api')[-1]['idle'])>0 and int(jvm('worker')[-1]['nmtCommittedKiB'])>0,'missing JVM metrics')
        check(not containers(),'residual containers')
        return
    if '--probe' in sys.argv:
        start()
        run('burst10',lambda:wave(10,True))
        audit()
        return
    run('capacity',saturation)
    audit()
    run('crashWorker',lambda:recovery(False))
    audit()
    run('crashBoth',lambda:recovery(True))
    audit()
    run('isolation',security)
    audit()
    for n in (10,30,50):
        if n>10:
            run('login'+str(n),lambda:extend(n-20,n))
        for burst in (True,False):
            run(('burst' if burst else 'mixed')+str(n),lambda:wave(n,burst))
            audit()
    for minutes in (10,30):
        if minutes==30:
            short=[r for r in samples if r['phase']=='soak10']
            if not short or min(r['availableMB'] for r in short)<1536 or max(r['cpu'] for r in short)>95 or short[-1]['connections']>short[0]['connections']+2:
                report['soak30Skipped']='insufficient resource headroom after 10 minutes'
                break
        run('soak'+str(minutes),lambda:soak(minutes))
        audit()
        check(not containers(),'residual containers')

def extend(begin,end):
    for offset in range(begin,end,10):
        check(not halt.wait(61),'monitor stop')
        parallel(10,lambda j:http(j+offset,'/auth/login',
            dict(email=f'qa{j+offset}@example.invalid',password=password),group='login'))
    check(len({s.cookies.get('AICOACH_MIGRATION_QA_SESSION') for s in sessions[:end]})==end,'session collision')

samplers=[]
power=ctypes.windll.kernel32.SetThreadExecutionState
try:
    check(power(0x80000001)!=0,'temporary sleep inhibition failed')
    report['sleepInhibited']=True
    main()
except Exception as e:
    if phase in report['phases']:
        report['phases'][phase]['status']='FAIL'
    if db and app and app.poll() is None:
        try:
            # Stop sending work but let accepted jobs settle. Preserve the failure.
            def states():
                return sql('select state,attempts,count(*) from judge_jobs group by state,attempts')
            report['dbAtFailure']=states()
            if not halt.is_set() and worker and worker.poll() is None:
                for _ in range(60):
                    if halt.is_set() or sql('select count(*) from judge_jobs where finished_at is null')=='0':
                        break
                    time.sleep(2)
            info=sql('show engine innodb status').replace('\\n','\n')
            lines=info.partition('LATEST DETECTED DEADLOCK')[2].partition('TRANSACTIONS')[0].splitlines()
            report['deadlock']=[line.split(' WHERE')[0].split(' SET')[0][:100] for line in lines
                if line.startswith(('***','RECORD LOCKS','UPDATE ','SELECT ','INSERT INTO '))]
            report['dbFinal']=states()
            report['failedRunCounts']=sql('select (select count(*) from submissions), (select sum(xp) from experience)')
        except Exception:
            report['diagnostics']='unavailable'
    failures.append(str(e))
    raise
finally:
    halt.set()
    for sampler in samplers:
        sampler.join(65)
    if monitor is not None:
        monitor.join(65)
    stop(secondary)
    stop(worker)
    stop(app)
    try:
        if db:
            residual=[]
            try:
                residual=containers()
                report['beforeCleanup']=len(residual)
                for cid in residual:
                    docker('rm','-f',cid)
            finally:
                docker('stop',db)
            report['remaining']=len(containers())+bool(docker('ps','-aq','--filter','id='+db))
            if residual or report['remaining']:
                failures.append('cleanup required')
                if sys.exc_info()[0] is None:
                    raise RuntimeError('cleanup required')
    finally:
        save()
        power(0x80000000)
        tmp.cleanup()
