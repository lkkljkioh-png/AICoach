"""Destructive scenarios are confined to qa-load's new --rm MySQL container."""
import collections
import itertools
import json
import subprocess
import sys
import time
import uuid

import psutil


def until(q, predicate, timeout=30):
    end = time.monotonic()+timeout
    while time.monotonic()<end and not q.halt.is_set():
        result = predicate()
        if result:
            return result
        time.sleep(.15)
    raise TimeoutError(q.phase)


def active(q):
    fmt = '{{.ID}} {{.Label "aicoach_worker"}} {{.Label "aicoach_job"}}'
    rows = q.docker('ps','--no-trunc','--filter','label=aicoach_env='+q.tag,'--format',fmt)
    return {job:(cid,worker) for cid,worker,job in (s.split() for s in rows.splitlines())}


def trace_claims(q):
    q.sql("""CREATE TABLE qa_claims (
        seq BIGINT AUTO_INCREMENT PRIMARY KEY, at_time DATETIME(6), kind CHAR(1),
        job CHAR(36), owner BIGINT, step_no INT, delay_ms BIGINT, lease CHAR(64) UNIQUE)""")
    for table,kind,running,step in [('judge_jobs','J','RUNNING','NEW.attempts'),
                                    ('problem_jobs','V','VALIDATING','NEW.passed')]:
        q.sql(f"""CREATE TRIGGER qa_{kind} AFTER UPDATE ON {table} FOR EACH ROW
            INSERT INTO qa_claims(at_time,kind,job,owner,step_no,delay_ms,lease)
            SELECT UTC_TIMESTAMP(6),'{kind}',NEW.id,NEW.user_id,{step},
            TIMESTAMPDIFF(MICROSECOND,OLD.ready_at,UTC_TIMESTAMP(6)) DIV 1000,
            SHA2(NEW.lease_token,256)
            WHERE NEW.state='{running}' AND OLD.state<>'{running}'""")


def pool_ready(q):
    row=q.jvm('api')[-1]
    return (int(row['active'])+int(row['idle'])==10 and int(row['pending'])==0
            and int(row['idle'])>=8 and time.time()-int(row['epochMs'])/1000<4)


def faults(q):
    # offline_mode denies clients without CONNECTION_ADMIN. The monitor and
    # recovery connection are local root in this exact disposable container.
    def disconnect(i,point):
        result=q.report['phases'][q.phase]
        if point=='commit':
            q.sql("""CREATE TRIGGER qa_pause BEFORE INSERT ON submissions
                FOR EACH ROW SET @qa_pause=IF(GET_LOCK('qa_in_result',0)=1,SLEEP(15),0)""")
        jid=str(uuid.UUID(q.enqueue(i,'submit',source='import time;time.sleep(1);'+q.code)))
        if point=='running':
            until(q,lambda:jid in active(q))
        if point=='commit':
            until(q,lambda:jid in active(q))
        state=q.sql(f"SELECT state,attempts,lease_until>UTC_TIMESTAMP(6) FROM judge_jobs WHERE id='{jid}'")
        result['before']=state
        q.check(state.startswith('QUEUED\t0' if point=='accepted' else 'RUNNING\t1\t1'),'fault window')
        q.check(q.sql("SELECT count(*) FROM submissions")==str(i),'early commit')
        clients="SELECT processlist_id FROM performance_schema.threads WHERE processlist_user='qa_app'"
        ids=q.sql(clients).splitlines()
        q.check(ids and all(x.isdigit() for x in ids),'no application connections')
        if point=='commit':
            # Avoid scanning information_schema.processlist while the trigger
            # sleeps. Validate the connection against the pre-fault pool.
            target=until(q,lambda:q.sql("SELECT COALESCE(IS_USED_LOCK('qa_in_result'),'')"),30)
            q.check(target in ids,'missing result transaction')
            result['insertObserved']=True
            q.sql('KILL CONNECTION '+target)
        t=time.monotonic()
        try:
            q.sql("SET GLOBAL offline_mode=ON")
            for conn in q.sql(clients).splitlines():
                q.check(conn.isdigit(),'connection id')
                try:
                    q.sql('KILL CONNECTION '+conn)
                except subprocess.CalledProcessError:
                    q.check(not q.sql('SELECT id FROM information_schema.processlist WHERE id='+conn),'kill failed')
            if point=='accepted':
                q.start()
            time.sleep(5)
            q.check(q.sql("SELECT count(*) FROM information_schema.processlist WHERE user='qa_app'")=='0',
                    'application still connected')
            q.check(q.sql("SELECT count(*) FROM submissions")==str(i),'partial result')
            result['dropped']=len(ids)
        finally:
            q.sql('SET GLOBAL offline_mode=OFF')
            if point=='commit':
                q.sql('DROP TRIGGER qa_pause')
        restored=time.monotonic()
        result['offlineSeconds']=round(restored-t,2)
        until(q,lambda:pool_ready(q),75)
        result['poolReadySeconds']=round(time.monotonic()-restored,2)
        until(q,lambda:q.sql(f"SELECT state FROM judge_jobs WHERE id='{jid}'")=='COMPLETED',110)
        q.wait(i,jid)
        result['completedAfterRestoreSeconds']=round(time.monotonic()-restored,2)
        res=q.sql(f"""SELECT attempts, lease_token IS NULL, active_slot IS NULL,
            (SELECT count(*) FROM qa_claims WHERE job='{jid}') FROM judge_jobs WHERE id='{jid}'""")
        expected=1 if point=='accepted' else 2
        result['after']=res
        q.check(res==f'{expected}\t1\t1\t{expected}','lease or retry mismatch')
        until(q,lambda:not q.containers())
        q.audit()

    for i,point in enumerate(('accepted','running','commit')):
        q.run(('db-' if i==0 else 'crash-db-')+point,lambda:disconnect(i,point))


def launch_peer(q,slots):
    q.secondary=q.launch('secondary','judge-worker/build/libs/judge-worker.jar',[],
        dict(q.base,AICOACH_WORKER_PORT='19337',AICOACH_WORKER_CAPACITY=str(slots)))
    time.sleep(1)
    q.check(q.secondary.poll() is None,'secondary failed')


def multi(q,expanded):
    # The first worker owns exactly one slot. Discover its signed worker label
    # before starting the second JVM. No process outside this test is killed.
    q.check(psutil.virtual_memory().available>(2100 if expanded else 1600)*1024**2,'worker headroom')
    q.base.update(AICOACH_WORKER_CAPACITY='2' if expanded else '1',
                  AICOACH_REAP_SECONDS='1',AICOACH_REAP_GRACE_SECONDS='1')
    q.start()
    slow='import time; time.sleep(3);'+q.code
    first=q.enqueue(0,'submit',source=slow)
    one=until(q,lambda:active(q).get(first))
    launch_peer(q,2)
    pending=[first]+q.parallel(7,lambda i:q.enqueue(i+1,'submit',source=slow if i<3 else q.code))
    def together():
        live=active(q)
        if first in live and len({a[1] for a in live.values()})==2:
            return live
    seen=until(q,together)
    protected=[j for j in seen if seen[j][1]!=one[1]]
    result=q.report['phases'][q.phase]
    result.update(workers=2,configuredSlots=4 if expanded else 3,apiLimit=3,
                  simultaneous=len(seen),protected=len(protected))
    if not expanded:
        q.stop(q.worker)
        q.check(q.secondary.poll() is None,'survivor lost')
    for i,j in enumerate(pending):
        until(q,lambda:q.sql(f"SELECT state FROM judge_jobs WHERE id='{j}'")=='COMPLETED',100)
        q.wait(i,j)
    q.check(q.sql("SELECT COUNT(*) FROM qa_claims")==str(8 if expanded else 9),'extra claim')
    q.check(q.sql("SELECT COUNT(*) FROM judge_jobs WHERE lease_token IS NOT NULL OR active_slot IS NOT NULL")=='0','lease not cleared')
    until(q,lambda:not q.containers())
    q.audit()

def fair(q):
    # A single pull stream isolates the 3:1 decision from in-flight work.
    q.base['AICOACH_WORKER_CAPACITY']='1'
    path='/learning/personalized-problems/'
    for user in (8,9):
        fixture=json.loads(subprocess.check_output(['node','--input-type=module','-e',
            "import {createProblem} from '../frontend/qa-tests/problemFixture.mjs'; console.log(JSON.stringify(createProblem()))"],encoding='utf8'))
        q.http(user,path+'save',fixture,'fair',(202,))
    assigned=collections.Counter()
    def batch():
        for i in range(8):
            q.enqueue(i)
            assigned[i+1]+=1
    batch()
    batch()
    q.start()
    deadline=time.monotonic()+600
    while time.monotonic()<deadline:
        remaining,queued=map(int,q.sql("""SELECT (SELECT COUNT(*) FROM problem_jobs WHERE finished_at IS NULL),
            COUNT(*) FROM judge_jobs WHERE state='QUEUED'""").split())
        if not remaining:
            break
        if queued<=8 and len(q.jobs)<168:
            batch()
        q.check(not q.halt.wait(.6),'stopped')
    for i in (8,9):
        v=q.http(i,path+'jobs/fair')
        q.check(v['jobStatus']=='COMPLETED' and v['result']['passed']==25,'validation did not complete')
    until(q,lambda:q.sql('SELECT COUNT(*) FROM judge_jobs WHERE finished_at IS NULL')=='0',90)
    q.check(q.sql("SELECT count(*) FROM judge_jobs WHERE JSON_UNQUOTE(JSON_EXTRACT(result_json,'$.status'))='SUCCESS'")==str(len(q.jobs)),'run verdict')
    records=claims(q)
    pattern=''.join(r[1] for r in records)
    users=collections.Counter(int(r[3]) for r in records if r[1]=='J')
    validations=collections.Counter(int(r[3]) for r in records if r[1]=='V')
    q.report['phases'][q.phase].update(
        ordinary=dict(users),validations=dict(validations),pattern=pattern,
        maxWaitMs={k:max(int(r[5]) for r in records if r[1]==k) for k in 'JV'},
        maxSameUserStreak=max(len(list(g)) for _,g in itertools.groupby(r[3] for r in records if r[1]=='J')))
    q.check(pattern.startswith('JJJV'*50) and pattern.count('V')==50,'dispatch pattern')
    q.check(assigned==users and validations=={9:25,10:25},'unequal service')
    q.check(q.sql('SELECT count(*) FROM personal_problem_owners')=='2','personal saves')
    q.audit()


def claims(q):
    data=q.sql('SELECT at_time,kind,job,owner,step_no,delay_ms FROM qa_claims ORDER BY seq')
    (q.out/'claims.tsv').write_text(data)
    return [line.split('\t') for line in data.splitlines()]


def exercise(q):
    trace_claims(q)
    try:
        if '--faults' in sys.argv:
            faults(q)
        elif '--fair' in sys.argv:
            q.run('fair',lambda:fair(q))
        else:
            expanded='--expanded' in sys.argv
            q.run('expanded' if expanded else 'multi',lambda:multi(q,expanded))
    finally:
        claims(q)
    q.check(not q.containers(),'stray containers')
