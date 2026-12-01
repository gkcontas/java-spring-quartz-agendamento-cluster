#!/bin/bash
# Reproduces the README measurements: three nodes of the packaged jar against the
# compose PostgreSQL, one experiment after the other, in a single session.
#
#   ./gradlew bootJar && ./gradlew --stop
#   JAVA=/path/to/jdk-21/bin/java bench/run.sh | tee bench/results.txt
#
# Nodes listen on 8091-8093 (and 8094 for the duplicate instanceId experiment).
set -u
cd "$(dirname "$0")/.."
JAR=build/libs/quartz-cluster-scheduling-1.0.0.jar
JAVA=${JAVA:-java}
RUN=$(mktemp -d)
PSQL="docker exec -i quartz-postgres psql -U scheduling -d scheduling -At"

start_node() {
  local id=$1 port=$2; shift 2
  NODE_ID=$id nohup $JAVA -jar $JAR --server.port=$port "$@" > $RUN/$id-$port.log 2>&1 &
  echo $! > $RUN/$id-$port.pid
}
wait_up() { for p in "$@"; do until curl -sf localhost:$p/actuator/health >/dev/null; do sleep 0.3; done; done; }
pid_of() { cat $RUN/$1.pid; }
stop_all() {
  ps -eo pid,args | grep "$JAR" | grep -v grep | awk '{print $1}' | while read p; do kill "$p"; done
  while ps -eo args | grep "$JAR" | grep -v grep >/dev/null; do sleep 0.3; done
}
now_ms() { date +%s%3N; }
port_of() { case $1 in node-a) echo 8091;; node-b) echo 8092;; node-c) echo 8093;; esac; }
start3() { start_node node-a 8091 "$@"; start_node node-b 8092 "$@"; start_node node-c 8093 "$@"; wait_up 8091 8092 8093; }
kill9() { local n=$1; kill -9 $(pid_of $n-$(port_of $n)); }
probe() { # name cron policy duration serial recoverable
  curl -s -o /dev/null -w "probe $1 %{http_code}\n" -X POST localhost:8091/schedules -H 'Content-Type: application/json' \
    -d "{\"name\":\"$1\",\"cron\":\"$2\",\"misfirePolicy\":\"$3\",\"durationMs\":$4,\"serial\":$5,\"recoverable\":$6}"; }
summ() { curl -s "localhost:${PORT:-8091}/executions/summary?job=$1${2:+&periodSeconds=$2}"; echo; }
running_node() { $PSQL -c "select node from job_execution where job_name='$1' and outcome='RUNNING' order by id desc limit 1"; }
x() { $PSQL -c "select xact_commit+xact_rollback from pg_stat_database where datname='scheduling'"; }
ts() { date -u +"%F %T.%3N+00"; }
clear_exec() { curl -s -o /dev/null -X DELETE localhost:8091/executions; }

stop_all; docker compose down -v >/dev/null; docker compose up -d --wait >/dev/null; rm -f $RUN/node-*.log
echo "SESSAO $(ts)"

echo "== S1 carga ociosa"
sleep 5; a=$(x); sleep 60; b=$(x); echo "0 nos 60s: $((b-a))"
start3; sleep 5; a=$(x); sleep 60; b=$(x); echo "3 nos quartz ocioso 60s: $((b-a))"
grep -ho "Started QuartzClusterApplication in [0-9.]* seconds" $RUN/node-*.log
grep -ho "declared job.*" $RUN/node-*.log
stop_all

echo "== S2 distribuicao, atraso, custo"
start3 "--scheduling.shedlock.cron=*/5 * * * * *" --scheduling.shedlock.duration-ms=200
sleep 3; a=$(x); sleep 60; b=$(x); echo "quartz ocioso + shedlock */5 60s: $((b-a))"
probe dist "*/5 * * * * ?" FIRE_ONCE_NOW 200 false false
sleep 2; a=$(x); sleep 120; b=$(x); echo "quartz */5 + shedlock */5 120s: $((b-a))"
curl -s -o /dev/null -X DELETE localhost:8091/schedules/probe/dist; sleep 1
summ dist 5; summ shedlock-probe 5
echo "-- lembretes, 20 amostras via API"
for i in $(seq 1 20); do at=$(date -u -d '+2 seconds' +%Y-%m-%dT%H:%M:%S.%3NZ); p=$((8091 + i % 3)); curl -s -o /dev/null -X POST localhost:$p/invoices -H 'Content-Type: application/json' -d "{\"customer\":\"wake-$i\",\"amount\":1,\"remindAt\":\"$at\"}"; sleep 1.$((RANDOM % 9)); done
sleep 35
$PSQL -c "select count(*), count(*) filter (where r.sent_at - i.remind_at > interval '1 second'), round(max(extract(epoch from r.sent_at - i.remind_at))::numeric*1000), round(percentile_cont(0.5) within group (order by extract(epoch from r.sent_at - i.remind_at))::numeric*1000) from invoice i join invoice_reminder r on r.invoice_id=i.id"
stop_all

echo "== S3 failover quartz (kill -9)"
A=(--scheduling.settlement.batch-delay-ms=30)
start3 "${A[@]}"; clear_exec
probe failover "0/30 * * * * ?" FIRE_ONCE_NOW 15000 true true
probe failover-lost "0/30 * * * * ?" FIRE_ONCE_NOW 15000 true false
until [ -n "$(running_node failover)" ]; do sleep 0.2; done
n=$(running_node failover); m=$(running_node failover-lost); echo "failover em $n, failover-lost em $m"
sleep 3; t=$(now_ms); kill9 $n; [ "$m" != "$n" ] && [ -n "$m" ] && kill9 $m; echo "kill -9 $n $m"
until [ "$($PSQL -c "select count(*) from job_execution where job_name='failover' and recovering")" = 1 ]; do sleep 0.2; done
$PSQL -c "select job_name, node, recovering, outcome, (extract(epoch from started_at)*1000)::bigint - $t as ms_after_kill, to_char(scheduled_at,'MI:SS') from job_execution where job_name like 'failover%' order by id"
start_node $n $(port_of $n) "${A[@]}"; [ "$m" != "$n" ] && [ -n "$m" ] && start_node $m $(port_of $m) "${A[@]}"; wait_up 8091 8092 8093
sleep 20
$PSQL -c "select job_name, count(*) filter (where to_char(scheduled_at,'MI:SS') = (select to_char(min(scheduled_at),'MI:SS') from job_execution where job_name like 'failover%')) from job_execution where job_name like 'failover%' group by 1"
for j in failover failover-lost; do curl -s -o /dev/null -X DELETE localhost:8091/schedules/probe/$j; done
echo "-- settlement"
curl -s -X POST "localhost:8091/payments/seed?count=30000"; echo
curl -s -o /dev/null -X POST localhost:8092/schedules/declared/settlement/run
until [ -n "$(running_node settlement)" ]; do sleep 0.2; done
n=$(running_node settlement); echo "settlement em $n"; sleep 4; t=$(now_ms); kill9 $n
$PSQL -c "select 'liquidados antes do kill', count(*) from payment where status='SETTLED'"
until [ "$($PSQL -c "select count(*) from job_execution where job_name='settlement' and outcome='SUCCEEDED'")" = 1 ]; do sleep 0.3; done
$PSQL -c "select node, recovering, outcome, (extract(epoch from started_at)*1000)::bigint - $t as start_ms, (extract(epoch from finished_at)*1000)::bigint - $t as end_ms from job_execution where job_name='settlement' order by id"
curl -s localhost:8091/payments/summary 2>/dev/null || curl -s localhost:8093/payments/summary; echo
stop_all

echo "== S4 failover shedlock (kill -9)"
A=("--scheduling.shedlock.cron=0/20 * * * * *" --scheduling.shedlock.duration-ms=15000 --scheduling.shedlock.lock-at-most-for=PT60S --scheduling.shedlock.lock-at-least-for=PT1S)
start3 "${A[@]}"; clear_exec
until [ -n "$(running_node shedlock-probe)" ]; do sleep 0.2; done
n=$(running_node shedlock-probe); echo "rodando em $n"; sleep 3; t=$(now_ms); kill9 $n
start_node $n $(port_of $n) "${A[@]}"; wait_up $(port_of $n)
sleep 110
$PSQL -c "select node, outcome, to_char(scheduled_at,'MI:SS'), (extract(epoch from started_at)*1000)::bigint - $t as ms_after_kill from job_execution where job_name='shedlock-probe' order by id"
stop_all

echo "== S5 job de 15 s a cada 10 s"
A=("--scheduling.shedlock.cron=0/10 * * * * *" --scheduling.shedlock.duration-ms=15000 --scheduling.shedlock.lock-at-most-for=PT5S --scheduling.shedlock.lock-at-least-for=PT1S)
start3 "${A[@]}"; clear_exec
probe longconc "0/10 * * * * ?" FIRE_ONCE_NOW 15000 false false
probe longserial "0/10 * * * * ?" FIRE_ONCE_NOW 15000 true false
sleep 90
for j in longconc longserial; do curl -s -o /dev/null -X DELETE localhost:8091/schedules/probe/$j; done
stop_all; start_node node-a 8091; wait_up 8091
summ longconc 10; summ longserial 10; summ shedlock-probe 10
$PSQL -c "select job_name, max(c) from (select a.job_name, a.id, count(*) c from job_execution a join job_execution b on a.job_name=b.job_name and b.started_at <= a.started_at and b.finished_at > a.started_at group by 1,2) t group by 1"
stop_all

echo "== S6 cluster inteiro fora"
A=("--scheduling.shedlock.cron=*/5 * * * * *" --scheduling.shedlock.duration-ms=0)
q() { $PSQL -c "select job_name, count(*) filter (where scheduled_at >= '$1' and scheduled_at < '$2') as executados_do_periodo_fora, count(*) from job_execution group by 1 order by 1"; }
start3 "${A[@]}"; clear_exec
probe mis-ignore "*/5 * * * * ?" IGNORE_MISFIRES 0 false false
probe mis-once "*/5 * * * * ?" FIRE_ONCE_NOW 0 false false
probe mis-nothing "*/5 * * * * ?" DO_NOTHING 0 false false
sleep 20; stop_all; down=$(ts); sleep 60; start3 "${A[@]}"; up=$(ts); sleep 20
echo "fora de $down a $up"; q "$down" "$up"
for j in mis-ignore mis-once mis-nothing shedlock-probe; do summ $j 5; done
echo "-- fora por pouco tempo (abaixo do threshold de 10 s, contando o startup)"
clear_exec; stop_all; down=$(ts); sleep 1; start3 "${A[@]}"; up=$(ts); sleep 15
echo "fora de $down a $up"; q "$down" "$up"
$PSQL -c "select coalesce(sum(c-1),0) as duplicadas from (select job_name, scheduled_at, count(*) c from job_execution group by 1,2) t"
for j in mis-ignore mis-once mis-nothing; do curl -s -o /dev/null -X DELETE localhost:8091/schedules/probe/$j; done
stop_all

echo "== S7 rajada de restarts: lock na aquisicao"
dups() { $PSQL -c "select coalesce(sum(c-1),0) from (select job_name, scheduled_at, count(*) c from job_execution where job_name like 'burst-%' group by 1,2) t"; }
runcfg() { local lock=$1
  start3 --spring.quartz.properties.org.quartz.jobStore.acquireTriggersWithinLock=$lock; clear_exec
  for i in $(seq 1 10); do probe burst-$i "*/5 * * * * ?" FIRE_ONCE_NOW 0 false false >/dev/null; done
  for r in 1 2 3 4 5; do sleep 12; stop_all; sleep 1; start3 --spring.quartz.properties.org.quartz.jobStore.acquireTriggersWithinLock=$lock; done
  sleep 12
  echo "acquireTriggersWithinLock=$lock: execucoes $($PSQL -c "select count(*) from job_execution where job_name like 'burst-%'"), duplicadas $(dups)"
  for i in $(seq 1 10); do curl -s -o /dev/null -X DELETE localhost:8091/schedules/probe/burst-$i; done
  stop_all
}
runcfg false; runcfg true

echo "== S8 instanceId duplicado"
start3; clear_exec
probe dupid "0/30 * * * * ?" FIRE_ONCE_NOW 15000 true true
until [ -n "$(running_node dupid)" ]; do sleep 0.2; done
n=$(running_node dupid); echo "rodando em $n; subindo outro processo com NODE_ID=$n"
start_node $n 8094; wait_up 8094; sleep 15
$PSQL -c "select node, recovering, outcome, to_char(scheduled_at,'MI:SS'), to_char(started_at,'MI:SS.MS') from job_execution where job_name='dupid' order by id"
curl -s -o /dev/null -X DELETE localhost:8091/schedules/probe/dupid
stop_all
echo "FIM $(ts)"
