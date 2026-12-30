#!/usr/bin/env bash
# Builds the AOT cache at /app/beyou.aot. Runs in the Dockerfile's `aot` stage, never in the
# image that ships.
#
# The JVM learns which classes to store by watching a real run, so this starts a throwaway
# Postgres, boots the app on it, sends it the traffic in train.py and stops it.
set -euo pipefail

pgbin=$(echo /usr/lib/postgresql/*/bin)
install -d -o postgres /tmp/pg
su postgres -c "$pgbin/initdb -D /tmp/pg -A trust" > /dev/null
su postgres -c "$pgbin/pg_ctl -D /tmp/pg -w -l /tmp/pg/log -o '-c listen_addresses=localhost -c unix_socket_directories=/tmp -c fsync=off' start" > /dev/null
su postgres -c "$pgbin/createdb -h localhost beyou_e2e"

# What prod runs with (be-infra, apps/beyou/backend.yaml). The collector decides whether the
# stored heap objects can be used, and with C1 alone there are no compiler profiles to keep.
jvm=(-XX:+UseG1GC -XX:TieredStopAtLevel=1)

# The e2e profile, because it can register an account without a mailbox. The rest puts back
# what that profile fakes or turns off and prod has on, so their classes are stored too. The
# addresses are dead ends: nothing here reaches the network.
app=(
  --spring.profiles.active=e2e
  --spring.datasource.url=jdbc:postgresql://localhost:5432/beyou_e2e
  --spring.datasource.username=postgres
  --spring.datasource.password=unused
  --management.server.address=127.0.0.1
  --sentry.enabled=true
  --sentry.logging.enabled=true
  --sentry.dsn=http://key@127.0.0.1:9/1
  --connections.google.fake=false
  --connections.befree.fake=false
  --connections.befree.url=http://127.0.0.1:9
  --connections.notion.fake=false
  --push.fake=false
  --ai.llm.base-url=http://127.0.0.1:8000/v1
  --ai.llm.api-key=unused
  --ai.llm.model=mock
  --briefing.narration-enabled=true
  --notebook.embedding.base-url=http://127.0.0.1:8000/v1
  --notebook.embedding.api-key=unused
)

cd /app
java -XX:AOTMode=record -XX:AOTConfiguration=/tmp/beyou.aotconf "${jvm[@]}" \
  -jar app.jar "${app[@]}" > /tmp/app.log 2>&1 &
pid=$!
if ! python3 "$(dirname "$0")/train.py" "$pid"; then
  tail -n 60 /tmp/app.log
  exit 1
fi
kill -TERM "$pid"
wait "$pid" || true   # 143, the SIGTERM. The recording is written on the way out.
test -s /tmp/beyou.aotconf || { tail -n 60 /tmp/app.log; exit 1; }

# A step of its own: laying the cache out needs far more heap than the app does.
java -XX:AOTMode=create -XX:AOTConfiguration=/tmp/beyou.aotconf @/app/cache.options \
  "${jvm[@]}" -Xmx2g -cp app.jar 2>&1 | grep -v "Skipping" || true
test -s /app/beyou.aot
