#!/bin/sh
set -eu
case "$ROLE" in
  api) peer=worker; local=19125; service=19126 ;;
  worker) peer=api; local=19126; service=19125 ;;
  *) exit 1 ;;
esac
# Both endpoints must use distinct RFC1918 addresses. Never accept an arbitrary config line.
for addr in "$BIND_IP" "$PEER_IP"; do
  case "$addr" in *[!0-9.]*) exit 1;; esac
  echo "$addr" | awk -F. 'NF!=4{exit 1} {for(i=1;i<=4;i++) if ($i=="" || $i>255 || $i~/^0[0-9]/) exit 1}
    !($1==10 || ($1==172 && $2>=16 && $2<=31) || ($1==192 && $2==168)){exit 1}'
done
test "$BIND_IP" != "$PEER_IP"
umask 077
cat >/tmp/tunnel.conf <<EOF
foreground = yes
pid =
debug = warning
cert = /identity/chain.pem
key = /identity/key.pem
CAfile = /identity/ca.pem
verifyChain = yes
checkHost = $peer.aicoach.internal
sslVersionMin = TLSv1.3
TIMEOUTconnect = 3
TIMEOUTidle = 90
[inbound]
accept = 0.0.0.0:29443
connect = 127.0.0.1:$service
[outbound]
client = yes
accept = 127.0.0.1:$local
connect = $PEER_IP:29443
EOF
exec stunnel /tmp/tunnel.conf
