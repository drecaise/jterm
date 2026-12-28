#!/bin/sh
# Puts jterm.jar's modification time back inside a jpackage-built .deb
# (docs/superpowers/specs/2026-11-24-startup-aot-cache-design.md, section 3b).
#
#   deb-restore-jar-time.sh <jterm.deb> <seconds since the epoch>
#
# The JVM uses the AOT cache (lib/app/jterm.aot) only while the jar's time is the one it was
# recorded with, and jpackage copies the app image without its file times. jpackage has no hook
# between that copy and dpkg-deb, so the finished package is unpacked, the one time is set, and it
# is packed again. Nothing else changes: the control files (md5sums included, which hold no
# times) are reused as they are.
set -eu
deb=${1:?usage: deb-restore-jar-time.sh <deb> <mtime>}
mtime=${2:?usage: deb-restore-jar-time.sh <deb> <mtime>}
case $mtime in *[!0-9]* | '') echo "not a time in seconds: $mtime" >&2; exit 2 ;; esac

work=$(mktemp -d "${TMPDIR:-/tmp}/jterm-deb.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
dpkg-deb -R "$deb" "$work/root"
jar="$work/root/opt/jterm/lib/app/jterm.jar"
[ -f "$jar" ] || { echo "no /opt/jterm/lib/app/jterm.jar in $deb" >&2; exit 1; }
touch -m -d "@$mtime" "$jar"
# jpackage builds under fakeroot, so every file is root's; keep it that way.
dpkg-deb --root-owner-group -b "$work/root" "$work/repacked.deb" >/dev/null
mv "$work/repacked.deb" "$deb"
echo "restored jterm.jar's time in $deb"
