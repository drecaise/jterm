#!/bin/sh
# Records, builds and verifies jterm's AOT cache on Linux and macOS
# (docs/superpowers/specs/2026-11-24-startup-aot-cache-design.md, section 3). The Windows twin is
# build-aot-cache.ps1; keep the two in step.
#
#   build-aot-cache.sh <launcher> <cache file> [<jpackage .cfg>]
#   build-aot-cache.sh --record-only <launcher> <cache file>
#   build-aot-cache.sh --verify-only <launcher>
#
# --record-only stops after creating the cache, for a package that gets the file added afterwards
# (the Snap: recorded through the installed snap, then packed into it); verify that package with
# --verify-only once the cache is in place.
#
# <launcher> is what users start: a jpackage app image's bin/jterm (Linux) or
# jterm.app/Contents/MacOS/jterm (macOS), or the Flatpak/Snap launcher script. With a .cfg, the
# cache must sit in the .cfg's folder ($APPDIR), and the script names it there after creating it. A
# launcher script without a .cfg must add -XX:AOTCache itself, and only once the file exists, so
# the steps below never run against a cache that isn't there yet.
#
# Needs a display (xvfb-run in CI): jterm shows its window, starts a terminal and leaves by itself
# (-Djterm.aotTraining=true). Run it after the last change to the jar or runtime: the JVM drops a
# cache whose jar's size or modification time changed.
set -eu

verify_only=0
record_only=0
case "${1:-}" in
    --verify-only) verify_only=1; shift ;;
    --record-only) record_only=1; shift ;;
esac
launcher=${1:?usage: build-aot-cache.sh [--verify-only|--record-only] <launcher> [<cache file> [<jpackage .cfg>]]}
cache=${2:-}
cfg=${3:-}
[ -x "$launcher" ] || { echo "not executable: $launcher" >&2; exit 2; }
if [ "$record_only" = 1 ] && [ -n "$cfg" ]; then
    echo "--record-only takes no .cfg" >&2
    exit 2
fi
if [ "$verify_only" = 0 ]; then
    [ -n "$cache" ] || { echo "no cache file given" >&2; exit 2; }
    [ ! -e "$cache" ] || { echo "already exists: $cache" >&2; exit 2; }
    if [ -n "$cfg" ]; then
        [ -f "$cfg" ] || { echo "not found: $cfg" >&2; exit 2; }
        ! grep -q AOTCache "$cfg" || { echo "$cfg already names an AOT cache" >&2; exit 2; }
        [ "$(cd "$(dirname "$cache")" && pwd)" = "$(cd "$(dirname "$cfg")" && pwd)" ] \
            || { echo "the cache must be in the .cfg's folder (\$APPDIR)" >&2; exit 2; }
    fi
fi

# macOS has no timeout(1); there the CI job's own time limit is the bound.
if command -v timeout >/dev/null 2>&1; then
    bounded="timeout 300"
else
    bounded=""
fi

work=$(mktemp -d "${TMPDIR:-/tmp}/jterm-aot.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
conf="$work/jterm.aotconf"

# One launch of the launcher with a throwaway home and config: the vault is never opened, nothing
# user-specific can reach the cache, and no real config is read or written. POSIX sh has no
# pipefail, so the output goes to a file and is shown afterwards.
run_jterm() {
    step=$1
    shift
    home="$work/home-$step"
    mkdir -p "$home"
    status=0
    env HOME="$home" XDG_CONFIG_HOME="$home/.config" XDG_DATA_HOME="$home/.local/share" \
        XDG_CACHE_HOME="$home/.cache" XDG_STATE_HOME="$home/.local/state" \
        JAVA_TOOL_OPTIONS="-Duser.home=$home $*" \
        $bounded "$launcher" </dev/null >"$work/$step.log" 2>&1 || status=$?
    echo "---- $step (exit $status)"
    # The JVM lists every class it leaves out of the cache (JFR events, proxies): noise here.
    grep -v '\[aot\] Skipping ' "$work/$step.log" || true
    [ "$status" = 0 ] || { echo "$step failed with exit status $status" >&2; exit 1; }
}

if [ "$verify_only" = 1 ]; then
    run_jterm verify -Djterm.aotTraining=true -XX:AOTMode=on
    echo "AOT cache in use for $launcher"
    exit 0
fi

run_jterm record -Djterm.aotTraining=true -XX:AOTMode=record "-XX:AOTConfiguration=$conf"
# Create mode builds the cache and exits without running jterm: no window.
run_jterm create -XX:AOTMode=create "-XX:AOTConfiguration=$conf" "-XX:AOTCache=$cache"
if [ "$record_only" = 1 ]; then
    echo "AOT cache: $cache ($(wc -c <"$cache" | tr -d " ") bytes), not verified yet"
    exit 0
fi
if [ -n "$cfg" ]; then
    # Only now, so that the steps above never ran against a cache that did not exist yet.
    printf '%s\n' "java-options=-XX:AOTCache=\$APPDIR/$(basename "$cache")" >>"$cfg"
fi
# AOTMode=on refuses to start when the cache cannot be used (the default, auto, would start
# without it): a release can't ship a cache that is never used.
run_jterm verify -Djterm.aotTraining=true -XX:AOTMode=on
echo "AOT cache: $cache ($(wc -c <"$cache" | tr -d " ") bytes)"
