#!/usr/bin/env bash
# Website checks against the real proxy configuration (backend/Caddyfile, backend/compose.proxy.yaml) in Docker,
# with a stub gateway. Needs Docker and a built web/dist. Usage: web/tests/e2e.sh [playwright args]
# Several runs may share one Docker (verify.sh in parallel checkouts): each run gets its own compose project,
# network and free host ports, and removes only those. E2E_HTTP_PORT/E2E_HTTPS_PORT pin the ports instead.
set -euo pipefail
cd "$(dirname "$0")/../.."
ROOT=$(pwd)
RUN=$$-$RANDOM
PROJECT=quervia-e2e-$RUN
export E2E_NETWORK=quervia-e2e-$RUN-edge
# The production proxy's image, also for the stub gateway (compose.e2e.yaml).
E2E_IMAGE=$(sed -n 's/^ *image: *\(caddy:[^ ]*\)$/\1/p' backend/compose.proxy.yaml)
[ -n "$E2E_IMAGE" ] || { echo "Kein Caddy-Image in backend/compose.proxy.yaml gefunden"; exit 1; }
export E2E_IMAGE

export OPEN_MAPS_HOST=api.localhost
export OPEN_MAPS_WEB_HOST=web.localhost
export OPEN_MAPS_WEB_USER=e2e
export E2E_PASSWORD=e2e-$RANDOM-$RANDOM
# 0 lets Docker pick a free port when the container starts, so two runs never race for one.
export OPEN_MAPS_HTTP_PORT=${E2E_HTTP_PORT:-0}
export OPEN_MAPS_HTTPS_PORT=${E2E_HTTPS_PORT:-0}
OPEN_MAPS_WEB_PASSWORD_HASH=$(docker run --rm "$E2E_IMAGE" caddy hash-password --plaintext "$E2E_PASSWORD")
export OPEN_MAPS_WEB_PASSWORD_HASH

[ -f web/dist/index.html ] || { echo "web/dist fehlt: zuerst npm --prefix web run build"; exit 1; }

# The proxy's /downloads folder (compose.proxy.yaml); filled below, removed with the rest.
export E2E_DOWNLOADS=$ROOT/web/.e2e-downloads-$RUN
export OPEN_MAPS_DOWNLOADS=$E2E_DOWNLOADS

# Absolute paths: the EXIT trap runs after the cd into web/ below (it used to remove nothing from there).
compose() { docker compose -p "$PROJECT" -f "$ROOT/backend/compose.proxy.yaml" -f "$ROOT/web/tests/compose.e2e.yaml" "$@"; }
cleanup() {
  compose down -v --remove-orphans >/dev/null 2>&1 || true
  docker network rm "$E2E_NETWORK" >/dev/null 2>&1 || true
  rm -rf "$E2E_DOWNLOADS" "$E2E_TMP"
}
E2E_TMP=$(mktemp -d)
trap cleanup EXIT
trap 'exit 130' INT TERM HUP

# A published tester APK as scripts/publish-apk.sh leaves it, plus an upload still in progress that must stay hidden.
mkdir -p "$E2E_DOWNLOADS/.upload-e2e"
printf 'PK\003\004 e2e-apk-%s\n' "$RUN" > "$E2E_DOWNLOADS/quervia-9.8.7.apk"
echo "unfinished" > "$E2E_DOWNLOADS/.upload-e2e/quervia-9.8.8.apk"
APK_SHA=$( (sha256sum "$E2E_DOWNLOADS/quervia-9.8.7.apk" 2>/dev/null || shasum -a 256 "$E2E_DOWNLOADS/quervia-9.8.7.apk") | awk '{print $1}')
APK_BYTES=$(wc -c < "$E2E_DOWNLOADS/quervia-9.8.7.apk" | tr -d ' ')
echo "$APK_SHA  quervia-9.8.7.apk" > "$E2E_DOWNLOADS/quervia-9.8.7.apk.sha256"
printf '{"version": "9.8.7", "versionCode": 42, "date": "2026-11-28", "file": "quervia-9.8.7.apk", "bytes": %s, "sha256": "%s", "changes": "E2E-Neuerungen: \\"Zitat\\" & <b>kein HTML</b>"}\n' \
  "$APK_BYTES" "$APK_SHA" > "$E2E_DOWNLOADS/latest.json"
chmod -R a+rX "$E2E_DOWNLOADS"
# compose.proxy.yaml bind-mounts backend/data/state. If it is missing, the Docker daemon creates it as root, and a CI
# runner that is not root can then not remove it on its next checkout. Create it as the calling user first.
mkdir -p "$ROOT/backend/data/state"
docker network create "$E2E_NETWORK" >/dev/null
compose up -d --wait 2>&1 | tail -n 5
if [ "$OPEN_MAPS_HTTPS_PORT" = 0 ]; then
  OPEN_MAPS_HTTPS_PORT=$(compose port proxy 443 | tail -n 1 | sed 's/.*://')
  [ -n "$OPEN_MAPS_HTTPS_PORT" ] || { echo "Proxy-Port nicht ermittelbar"; exit 1; }
fi
echo "web-e2e: Projekt $PROJECT, https://web.localhost:$OPEN_MAPS_HTTPS_PORT"

# Caddy issues its local certificates on first use; wait until both sites answer.
for host in "$OPEN_MAPS_HOST" "$OPEN_MAPS_WEB_HOST"; do
  answered=""
  for _ in $(seq 1 30); do
    if curl -ksS -m 10 -o /dev/null --resolve "$host:$OPEN_MAPS_HTTPS_PORT:127.0.0.1" "https://$host:$OPEN_MAPS_HTTPS_PORT/" 2>"$E2E_TMP/curl"; then
      answered=1
      break
    fi
    sleep 1
  done
  if [ -z "$answered" ]; then
    echo "https://$host:$OPEN_MAPS_HTTPS_PORT antwortet nicht: $(cat "$E2E_TMP/curl")"
    compose ps -a || true
    compose logs --tail 50 || true
    exit 1
  fi
done

# Chromium drops its requests (ERR_NETWORK_CHANGED) whenever an address of the machine comes or goes, as with every Docker
# network of another run, and has no switch against it. So the browser tests run in a network namespace of their own.
# The page reads navigator.onLine, which needs an interface besides lo that is up; IPv6 is off because its addresses
# appear only seconds later, which would be such a change again.
OWN_NETWORK='echo 1 > /proc/sys/net/ipv6/conf/all/disable_ipv6 && ip link set lo up &&
  ip link add e2e0 type veth peer name e2e1 && ip addr add 192.0.2.1/24 dev e2e0 && ip link set e2e1 up && ip link set e2e0 up &&
  exec "$@"'
as_user=(unshare --user --map-root-user --net sh -c "$OWN_NETWORK" sh)
# Ubuntu (GitHub's runners) lets only root set up a network in there; the tests still run as the caller. Not every sudo
# can pass the environment on, so a file does.
as_root=(sudo -n unshare --net sh -c "$OWN_NETWORK" sh setpriv --reuid "$(id -u)" --regid "$(id -g)" --init-groups
  bash -c '. "$0" && exec "$@"' "$E2E_TMP/environment")

cd web
export E2E_HTTPS_PORT=$OPEN_MAPS_HTTPS_PORT
export -p > "$E2E_TMP/environment"
if "${as_user[@]}" true 2>"$E2E_TMP/as_user"; then
  isolated=("${as_user[@]}")
elif "${as_root[@]}" true 2>"$E2E_TMP/as_root"; then
  isolated=("${as_root[@]}")
else
  echo "web-e2e: no network of its own for the browser; a change of the machine's network can fail the tests"
  cat "$E2E_TMP/as_user" "$E2E_TMP/as_root"
  [ -z "${VERIFY_REQUIRE_WEB:-}" ] || exit 1
  npx playwright test "$@"
  exit
fi
echo "web-e2e: the browser has its own network (${isolated[0]})"
# The proxy's port is out of reach in there, a socket file is not.
node tests/forward.mjs "$E2E_TMP/proxy" "$E2E_HTTPS_PORT" \
  "${isolated[@]}" node tests/forward.mjs "$E2E_HTTPS_PORT" "$E2E_TMP/proxy" npx playwright test "$@"
