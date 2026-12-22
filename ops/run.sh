#!/usr/bin/env bash
set -euo pipefail
umask 077
cd "$(dirname "$0")"
if [[ ${1:-} == init ]]; then
  mkdir -p backups tls
  chmod 700 backups
  if [[ ! -e prod.env ]]; then
    set -C
    while IFS= read -r line; do
      case "$line" in
        *_PASSWORD=) line+="$(openssl rand -hex 24)" ;;
        AICOACH_*_KEY=) line+="$(openssl rand -base64 32)" ;;
        DOCKER_GID=) line+="$(stat -c %g /var/run/docker.sock)" ;;
      esac
      echo "$line"
    done < prod.env.example > prod.env
  fi
  exit
fi
exec 9>.lock
flock -n 9
test "$(stat -c %a prod.env)" = 600
dc() { docker compose -p aicoach-prod --env-file prod.env -f compose.yml "$@"; }
dc config -q
backup() {
  recipient=$(sed -n 's/^AGE_RECIPIENT=//p' prod.env)
  [[ $recipient == age1* ]]
  file="backups/db-$(date -u +%Y%m%dT%H%M%SZ).sql.age"
  test ! -e "$file"
  test ! -e "$file.part"
  dc exec -T db sh -ec 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysqldump -uroot --single-transaction --no-tablespaces --set-gtid-purged=OFF aicoach' |
    bash archive.sh seal "$recipient" > "$file.part"
  mv "$file.part" "$file"
  echo "$file"
}
scan() {
  local failed=0
  trivy fs --scanners vuln --severity HIGH,CRITICAL --exit-code 1 --skip-dirs ../frontend/node_modules ../frontend || failed=1
  for img in $(dc config --images) "aicoach-relay:$(sed -n 's/^RELEASE=//p' prod.env)" aicoach-judge-{python,node,gcc,java}:52; do
    trivy image --scanners vuln,secret --severity HIGH,CRITICAL --exit-code 1 "$img" || failed=1
  done
  return "$failed"
}
case "$1" in
  build)
    (cd ../backend && bash gradlew clean bootJar :judge-worker:jar)
    (cd ../frontend && npm ci && npm run build)
    (cd .. && python3 ops/scan.py)
    dc build
    for language in python node java gcc; do
      docker build --pull -f judge.Dockerfile --target "$language" -t "aicoach-judge-$language:52" .
    done
    docker build -f relay.Dockerfile -t "aicoach-relay:$(sed -n 's/^RELEASE=//p' prod.env)" .
    ;;
  scan) scan ;;
  deploy|rollback)
    if [[ $1 == rollback ]]; then
      [[ $2 =~ ^[a-zA-Z0-9_.-]+$ ]]
      export RELEASE="$2"
    fi
    test -s tls/fullchain.pem && test -s tls/privkey.pem
    for img in aicoach-judge-{python,node,gcc,java}:52; do
      docker image inspect "$img" >/dev/null
    done
    for img in $(dc config --images); do docker image inspect "$img" >/dev/null; done
    if docker volume inspect aicoach-prod_mysql >/dev/null 2>&1 && [[ ! -f .migration-reviewed ]]; then
      echo "Existing 8.0 volume detected. Restore and review before cutover." >&2
      exit 1
    fi
    dc up -d --wait db
    dc stop web worker api
    backup
    dc up -d --no-build --pull never --wait --wait-timeout 240 api worker web
    ;;
  status)
    dc ps
    dc logs --no-log-prefix --tail 10 api | grep '^metrics ' || true
    dc logs --no-log-prefix --tail 1000 web | awk '/^[0-9][0-9][0-9] /{n++;t+=$2;e+=($1>=500)}END{if(n)print "meanSeconds",t/n,"5xxRatio",e/n}'
    dc exec -T db sh -ec 'MYSQL_PWD="$DB_PASSWORD" mysql -h127.0.0.1 -uruntime aicoach' <<'SQL'
SELECT state,COUNT(*),MAX(TIMESTAMPDIFF(SECOND,created_at,NOW())) age_seconds FROM judge_jobs WHERE finished_at IS NULL GROUP BY state;
SELECT state,COUNT(*),MAX(TIMESTAMPDIFF(SECOND,ready_at,NOW())) ready_seconds FROM problem_jobs WHERE finished_at IS NULL GROUP BY state;
SQL
    mapfile -t ids < <(dc ps -q)
    if (( ${#ids[@]} )); then docker stats --no-stream "${ids[@]}"; fi
    df -h . "$(docker info --format '{{.DockerRootDir}}')"
    ;;
  backup) backup ;;
  restore)
    # Restore only into a new, unpublished instance. Keep it for comparison.
    test -r "$3" && test -s "$2" || exit 1
    MYSQL_ROOT_PASSWORD="$(openssl rand -hex 24)"
    export MYSQL_ROOT_PASSWORD
    id=$(docker run -d --network none -e MYSQL_ROOT_PASSWORD -e MYSQL_DATABASE=aicoach aicoach-mysql:8.4.13-1)
    echo "Isolated restore container $id"
    sql() { docker exec -i "$id" sh -ec 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -BN aicoach'; }
    for i in {1..90}; do
      if docker exec "$id" mysqladmin -h127.0.0.1 ping --silent >/dev/null 2>&1; then break; fi
      sleep 1
    done
    test "$(sql <<< 'SELECT 1')" = 1
    bash archive.sh open "$3" "$2" | sql
    test "$(sql <<< 'SELECT COUNT(*) FROM flyway_schema_history WHERE success=1')" = 5
    sql <<< 'SELECT COUNT(*) FROM users; SELECT COUNT(*) FROM submissions; SELECT COUNT(*) FROM experience; CHECK TABLE judge_jobs,problem_jobs;'
    ;;
  stop) dc stop ;;
  *) echo "init | build | scan | deploy | status | backup | restore FILE IDENTITY | rollback TAG | stop"; exit 2 ;;
esac
