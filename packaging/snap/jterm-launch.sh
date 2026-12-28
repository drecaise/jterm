#!/bin/sh
# Launcher for the snap build. The JRE is bundled via the openjdk-25-jre
# stage-package; resolve its java under $SNAP. The fat jar's manifest already
# carries Add-Opens: java.desktop/sun.awt.X11, so the WM_CLASS=jterm reflection
# in app.Main works with no extra JVM flag.
JAVA="$(ls "$SNAP"/usr/lib/jvm/java-25-openjdk-*/bin/java 2>/dev/null | head -n1)"

# JNA must load core24's libraries, not the host's. The JRE runs on core24's libc (snapcraft's
# patchelf points its interpreter and RPATH at /snap/core24/current), but JNA looks libraries up
# by name: core24 has no libutil.so, so pty4j's "util" resolved to the host's libutil.so.1, which
# on a host newer than core24 (Ubuntu 26.04) needs a newer libc: "GLIBC_ABI_DT_X86_64_PLT not
# found", and the local terminal never started. core24 is a read-only snap owned by root.
case "$(uname -m)" in
    x86_64) TRIPLET=x86_64-linux-gnu ;;
    aarch64) TRIPLET=aarch64-linux-gnu ;;
    *) TRIPLET="$(uname -m)-linux-gnu" ;;
esac
JNA_PATH="-Djna.library.path=/snap/core24/current/lib/$TRIPLET"

# The AOT cache is recorded through the installed snap and packed into it afterwards (release.yml,
# build-snap), so it is named only when present: the recording run starts without one.
CACHE="$SNAP/share/jterm/jterm.aot"
if [ -f "$CACHE" ]; then
    exec "$JAVA" "$JNA_PATH" "-XX:AOTCache=$CACHE" -jar "$SNAP/share/jterm/jterm.jar" "$@"
fi
exec "$JAVA" "$JNA_PATH" -jar "$SNAP/share/jterm/jterm.jar" "$@"
