#!/bin/bash
set -eu
cd "$(dirname "$0")/.."
export PATH="$ANDROID_HOME/platform-tools:$PATH"
pkg=net.syncthing.encrypted.fixture
if adb shell pm path "$pkg" | grep -q package: || adb reverse --list | grep -q tcp:26401; then
 echo "The fixture package or reverse port is already in use." >&2
 exit 1
fi
adb get-state >/dev/null
python - <<'CHECK'
import socket
for port in (26301, 26302, 26401, 26402):
    with socket.socket() as listener:
        listener.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            listener.bind(("127.0.0.1", port))
        except OSError as error:
            raise SystemExit(f"Fixture port {port} unavailable: {error}")
CHECK
bash build.sh
d=$(mktemp -d)
cleanup(){
  for p in ${origin:-} ${hub:-}; do kill "$p" || true; done
  if [ -n "${tunnel:-}" ]; then adb reverse --remove tcp:26401; fi
  if [ -n "${installed:-}" ]; then adb uninstall "$pkg"; fi
  wait || true
  rm -rf "$d"
}
trap cleanup EXIT
trap "exit 1" HUP INT TERM
adb install --no-incremental out/fixture.apk
installed=1
cp test/provision.py "$d/"
cd "$d"
python provision.py >/dev/null
mkdir -p private/origin/stage/Notes
mkdir -p private/origin/stage/Notes/Inner
printf "Nested file" >private/origin/stage/Notes/Inner/Note.txt
printf "%%PDF-1.5 fixture" >"private/origin/stage/Notes/One [test].pdf"
export STMONITORED=1
syncthing serve --home="$d/private/hub" --no-browser --no-upgrade --no-restart >hub.log 2>&1 &
hub=$!
syncthing serve --home="$d/private/origin" --no-browser --no-upgrade --no-restart >origin.log 2>&1 &
origin=$!
adb reverse --no-rebind tcp:26401 tcp:26401
tunnel=1
adb shell run-as "$pkg" mkdir -p files
for f in config.xml key.pem cert.pem; do
 adb shell run-as "$pkg" sh -c "'umask 077; cat > files/$f'" <private/phone/$f
done
adb shell am instrument -w "$pkg/net.syncthing.encrypted.Probe" | tee result
grep -q 'result=PASS' result
test -z "$(find private/hub/stage -name '*.bin' -print -quit)"
