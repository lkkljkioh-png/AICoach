"""Local-only mTLS probes on an internal bridge. Keys exist only in RAM."""
import datetime, secrets, subprocess as sp, time
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization as ser
from cryptography.hazmat.primitives.asymmetric import ec
from contextlib import ExitStack

def docker(*args,data=None):
    return sp.check_output(['docker',*args],input=data,timeout=35).decode().strip()

def identity(name,issuer=None):
    key=ec.generate_private_key(ec.SECP256R1())
    host=name+'.aicoach.internal'
    dn=x509.Name([x509.NameAttribute(x509.NameOID.COMMON_NAME,host)])
    now=datetime.datetime.utcnow()
    cert=(x509.CertificateBuilder().subject_name(dn).issuer_name(issuer[1].subject if issuer else dn)
          .public_key(key.public_key()).serial_number(x509.random_serial_number())
          .not_valid_before(now-datetime.timedelta(minutes=5)).not_valid_after(now+datetime.timedelta(hours=1))
          .add_extension(x509.BasicConstraints(ca=not issuer,path_length=None),True)
          .add_extension(x509.SubjectAlternativeName([x509.DNSName(host)]),False)
          .sign(issuer[0] if issuer else key,hashes.SHA256()))
    return key,cert

with ExitStack() as stack:
    ca=identity('ca')
    net='bridge'+secrets.token_hex(6)
    docker('network','create','--internal',net)
    stack.callback(docker,'network','rm',net)
    def run(*args):
        cid=docker('run','-d','--pull=never',*args)
        stack.callback(docker,'rm','-f',cid)
        return cid
    def host(port):
        cid=run('--network',net,'python:3.12-alpine','python','-u','-c',
            'import socketserver as s\nclass Handler(s.BaseRequestHandler):\n def handle(self): self.request.sendall(self.request.recv(20))\n'
            +'s.TCPServer(("127.0.0.1",'+str(port)+'),Handler).serve_forever()')
        return cid,docker('inspect','-f','{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}',cid)
    def relay(role,local,remote,name):
        cid=run('--network','container:'+local[0],'--read-only','--cap-drop','ALL',
            '--tmpfs','/tmp:mode=1777','--tmpfs','/identity:mode=0700,uid=10001,gid=10001',
            '-e','ROLE='+role,'-e','BIND_IP='+local[1],'-e','PEER_IP='+remote[1],
            '--entrypoint','sh','aicoach-relay:local','-c','while ! test -s /identity/chain.pem; do sleep 1; done; exec sh /relay.sh')
        key,cert=identity(name,ca)
        for file,content in [('ca.pem',ca[1].public_bytes(ser.Encoding.PEM)),
                             ('key.pem',key.private_bytes(ser.Encoding.PEM,ser.PrivateFormat.PKCS8,ser.NoEncryption())),
                             ('chain.pem',cert.public_bytes(ser.Encoding.PEM))]:
            docker('exec','-i',cid,'sh','-c','umask 077; cat >/identity/'+file,data=content)
        return cid
    api,worker,wrong=host(19126),host(19125),host(19125)
    relays=[relay('api',api,worker,'api'),relay('worker',worker,api,'worker'),relay('worker',wrong,api,'intruder')]
    time.sleep(3)
    for cid in relays:
        if docker('inspect','-f','{{.State.Running}}',cid)!='true':
            raise RuntimeError(docker('logs',cid))
    for local,port,expected in [(worker,19126,'accepted'),(api,19125,'accepted'),(wrong,19126,'rejected')]:
        answer=docker('exec',local[0],'python','-c',
            'import socket\ns=socket.create_connection(("127.0.0.1",'+str(port)+'),5)\ns.sendall(b"test")\n'
            +'try: print("accepted" if s.recv(20)==b"test" else "rejected")\nexcept ConnectionResetError: print("rejected")')
        if answer!=expected: raise RuntimeError('unexpected mTLS result')
        print(port,answer)
