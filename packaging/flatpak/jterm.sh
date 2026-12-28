#!/bin/sh
# Launcher for the Flatpak build. /app/jre is the JRE installed by the
# org.freedesktop.Sdk.Extension.openjdk25 install.sh step.
# The AOT cache is recorded when the Flatpak is built (the jterm module in the manifest) and named
# only once it exists, so the training run that creates it starts without one.
cache=/app/share/jterm/jterm.aot
if [ -f "$cache" ]; then
    exec /app/jre/bin/java "-XX:AOTCache=$cache" -jar /app/share/jterm/jterm.jar "$@"
fi
exec /app/jre/bin/java -jar /app/share/jterm/jterm.jar "$@"
