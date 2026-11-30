#!/bin/sh
# --isolated owns the SSH daemon, TUI session and core. A supplied directory uses
# the original external sshd/named-TUI harness.
set -eu
cd "$(dirname "$0")/.."
export OPENHERDR_IT_PORT="${OPENHERDR_IT_PORT:-22022}"

if [ "${1:-}" != --isolated ]; then
    export OPENHERDR_IT_DIR="${1:-/tmp/oh-it}"
    [ $# -eq 0 ] || shift
    export OPENHERDR_IT_HERDR_SESSION="${OPENHERDR_IT_HERDR_SESSION:-ohdev}"
    [ "$OPENHERDR_IT_HERDR_SESSION" != default ] || exit 2
    exec ./gradlew :app:testDebugUnitTest --tests 'dev.cambraia.openherdr.it.*' --rerun-tasks "$@"
fi
shift
desktop=false
if [ "${1:-}" = --desktop ]; then
    shift
    command -v xvfb-run >/dev/null && command -v herdr-app >/dev/null && command -v dbus-run-session >/dev/null || exit 2
    desktop=true
fi
umask 077
scratch=$(mktemp -d /tmp/oh-it-XXXXXX)
export OPENHERDR_IT_DIR="$scratch"
export OPENHERDR_IT_SFTP_HOME="$scratch/home"
export OPENHERDR_IT_HERDR_SESSION="oh-it"
export OPENHERDR_IT_CORE_SOCKET="$scratch/run/herdr-core/fixture.sock"
tui_bin=$(command -v herdr)
core_bin=$(command -v herdr-core)
mkdir -p "$scratch/home/.config/herdr-core" "$scratch/run" "$scratch/state"
# Never inherit a terminal's socket, session, parent address or agent environment.
isolated() {
    env -i PATH="$PATH" HOME="$scratch/home" USER="$(id -un)" SHELL=/bin/sh TERM=xterm-256color \
        XDG_CONFIG_HOME="$scratch/home/.config" XDG_RUNTIME_DIR="$scratch/run" XDG_STATE_HOME="$scratch/state" \
        HC_SESSION=fixture HC_SOCKET="$OPENHERDR_IT_CORE_SOCKET" "$@"
}
tui() { isolated "$tui_bin" --session "$OPENHERDR_IT_HERDR_SESSION" "$@"; }

sshd_pid='' core_pid='' tui_pid='' desktop_pid=''
cleanup() {
    if [ -n "$desktop_pid" ]; then
        kill -TERM "-$desktop_pid" 2>/dev/null || :
        wait "$desktop_pid" 2>/dev/null || :
    fi
    if [ -n "$core_pid" ]; then
        isolated "$core_bin" server stop >/dev/null 2>&1 || kill "$core_pid" 2>/dev/null || :
        wait "$core_pid" 2>/dev/null || :
    fi
    if [ -n "$tui_pid" ]; then
        tui server stop >/dev/null 2>&1 || kill "$tui_pid" 2>/dev/null || :
        wait "$tui_pid" 2>/dev/null || :
    fi
    if [ -n "$sshd_pid" ]; then kill "$sshd_pid" 2>/dev/null || :; wait "$sshd_pid" 2>/dev/null || :; fi
    rm -rf "$scratch"
}
trap cleanup EXIT
trap 'exit 1' INT TERM
scripts/it-sshd.sh "$scratch" "$OPENHERDR_IT_PORT" >"$scratch/sshd.log" 2>&1 & sshd_pid=$!
# Launch the executable directly so the PID belongs to the daemon, not a shell function.
env -i HOME="$scratch/home" PATH="$PATH" SHELL=/bin/sh XDG_CONFIG_HOME="$scratch/home/.config" \
    XDG_RUNTIME_DIR="$scratch/run" XDG_STATE_HOME="$scratch/state" HC_SESSION=fixture \
    HC_SOCKET="$OPENHERDR_IT_CORE_SOCKET" "$core_bin" serve >"$scratch/core.log" 2>&1 & core_pid=$!
env -i HOME="$scratch/home" PATH="$PATH" USER="$(id -un)" SHELL=/bin/sh TERM=xterm-256color \
    XDG_CONFIG_HOME="$scratch/home/.config" XDG_RUNTIME_DIR="$scratch/run" XDG_STATE_HOME="$scratch/state" \
    "$tui_bin" --session "$OPENHERDR_IT_HERDR_SESSION" server >"$scratch/tui.log" 2>&1 & tui_pid=$!
for socket in "$OPENHERDR_IT_CORE_SOCKET" "$scratch/home/.config/herdr/sessions/$OPENHERDR_IT_HERDR_SESSION/herdr.sock"; do
    attempts=0
    while [ ! -S "$socket" ]; do
        attempts=$((attempts+1))
        if [ "$attempts" -gt 100 ]; then cat "$scratch/core.log" "$scratch/tui.log" >&2; exit 1; fi
        sleep 0.1
    done
done
kill -0 "$sshd_pid" || { cat "$scratch/sshd.log" >&2; exit 1; }
printf "socket = '%s'\n" "$OPENHERDR_IT_CORE_SOCKET" >"$scratch/home/.config/herdr-core/config.toml"
# Seed a desktop tab with no panes, and record the core identity before any SSH mutation.
OPENHERDR_IT_CORE_ID=$(python3 - <<'PY'
import json, os, socket
with socket.socket(socket.AF_UNIX) as stream:
    stream.connect(os.environ["OPENHERDR_IT_CORE_SOCKET"])
    reader = stream.makefile("rb")
    def rpc(method, params):
        stream.sendall((json.dumps(dict(jsonrpc="2.0", id=1, method=method, params=params))+"\n").encode())
        return json.loads(reader.readline())["result"]
    print(rpc("hello", {"generation":1})["core"]["id"])
    tab = {"id":"tb1","name":"Shell","root":{"id":"row","type":"row","children":[]}}
    space = {"id":"sp1","name":"Integration","folder":os.environ["OPENHERDR_IT_SFTP_HOME"],"tabs":[tab]}
    rpc("doc.set", {"name":"herdr-app","version":0,"value":{"spaces":[space]}})
PY
)
export OPENHERDR_IT_CORE_ID
if "$desktop"; then
    export OPENHERDR_IT_APP_HOME="$scratch/desktop"
    mkdir "$OPENHERDR_IT_APP_HOME" "$scratch/tmp"
    printf '%s\n' '{"telemetry":false}' > "$OPENHERDR_IT_APP_HOME/settings.json"
    # Own the window, its control socket, virtual display and desktop bus as one process group.
    # The test opens the window only after it has verified the closed-desktop create.
    # shellcheck disable=SC2016 # The child expands its isolated environment.
    setsid env -i PATH="$PATH" HOME="$scratch/home" SHELL=/bin/sh USER="$(id -un)" TMPDIR="$scratch/tmp" \
        XDG_RUNTIME_DIR="$scratch/run" XDG_STATE_HOME="$scratch/state" XDG_CONFIG_HOME="$scratch/home/.config" \
        HC_SESSION=fixture HC_SOCKET="$OPENHERDR_IT_CORE_SOCKET" HERDR_APP_HOME="$OPENHERDR_IT_APP_HOME" \
        HERDR_TELEMETRY=0 DO_NOT_TRACK=1 HERDR_RELEASES_URL=http://127.0.0.1:1 \
        sh -c 'cd "$HOME" && while [ ! -e "$HERDR_APP_HOME/open-window" ]; do sleep 0.1; done
               exec xvfb-run -a dbus-run-session -- herdr-app' >"$scratch/desktop.log" 2>&1 & desktop_pid=$!
fi
tui workspace create --cwd "$scratch/home" --label demo --no-focus >/dev/null
tui pane run w1:p1 "$PWD/scripts/fake-agent.sh $OPENHERDR_IT_HERDR_SESSION" >/dev/null
./gradlew :app:testDebugUnitTest --tests 'dev.cambraia.openherdr.it.*' --rerun-tasks "$@"
