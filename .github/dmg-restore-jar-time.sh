#!/bin/sh
# Puts jterm.jar's modification time back inside a jpackage-built .dmg
# (docs/superpowers/specs/2026-11-24-startup-aot-cache-design.md, section 3b).
#
#   dmg-restore-jar-time.sh <jterm.dmg> <seconds since the epoch>
#
# The JVM uses the AOT cache (Contents/app/jterm.aot) only while the jar's time is the one it was
# recorded with, and jpackage copies the app bundle into the image without its file times. So the
# image is converted to read-write, the one time is set, and it is converted back to its own
# format. The bundle's signature is unaffected: it seals file contents, not times (checked by the
# job's codesign --verify afterwards).
set -eu
dmg=${1:?usage: dmg-restore-jar-time.sh <dmg> <mtime>}
mtime=${2:?usage: dmg-restore-jar-time.sh <dmg> <mtime>}
case $mtime in *[!0-9]* | '') echo "not a time in seconds: $mtime" >&2; exit 2 ;; esac

work=$(mktemp -d "${TMPDIR:-/tmp}/jterm-dmg.XXXXXXXX")
mnt="$work/mnt"
cleanup() {
    hdiutil detach -quiet "$mnt" 2>/dev/null || true
    rm -rf "$work"
}
trap cleanup EXIT

format=$(hdiutil imageinfo -format "$dmg")
hdiutil convert -quiet "$dmg" -format UDRW -o "$work/rw.dmg"
mkdir "$mnt"
hdiutil attach -quiet -nobrowse -noverify -mountpoint "$mnt" "$work/rw.dmg"
jar="$mnt/jterm.app/Contents/app/jterm.jar"
[ -f "$jar" ] || { echo "no jterm.app/Contents/app/jterm.jar in $dmg" >&2; exit 1; }
touch -m -d "$(date -u -r "$mtime" +%Y-%m-%dT%H:%M:%SZ)" "$jar"
hdiutil detach -quiet "$mnt"
hdiutil convert -quiet "$work/rw.dmg" -format "$format" -o "$work/out.dmg"
mv "$work/out.dmg" "$dmg"
echo "restored jterm.jar's time in $dmg ($format)"
