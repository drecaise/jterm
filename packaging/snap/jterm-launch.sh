#!/bin/sh
# Launcher for the snap build. The JRE is bundled via the openjdk-25-jre
# stage-package; resolve its java under $SNAP. The fat jar's manifest already
# carries Add-Opens: java.desktop/sun.awt.X11, so the WM_CLASS=jterm reflection
# in app.Main works with no extra JVM flag.
# The AOT cache is recorded through the installed snap and packed into it afterwards (release.yml,
# build-snap), so it is named only when present: the recording run starts without one.
JAVA="$(ls "$SNAP"/usr/lib/jvm/java-25-openjdk-*/bin/java 2>/dev/null | head -n1)"
CACHE="$SNAP/share/jterm/jterm.aot"
if [ -f "$CACHE" ]; then
    exec "$JAVA" "-XX:AOTCache=$CACHE" -jar "$SNAP/share/jterm/jterm.jar" "$@"
fi
exec "$JAVA" -jar "$SNAP/share/jterm/jterm.jar" "$@"
