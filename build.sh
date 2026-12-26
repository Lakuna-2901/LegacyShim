#!/bin/sh
# Needs JDK 21 and ASM 9.x core + commons.
set -eu
cd "$(dirname "$0")"
ASM=${ASM_JAR:-/usr/share/java/asm.jar}
COMMONS=${ASM_COMMONS_JAR:-/usr/share/java/asm-commons.jar}
rm -rf build && mkdir -p build/agent build/tools build/stubs
javac --release 21 -d build/stubs $(find stubs -name '*.java')
javac --release 21 -cp "$ASM:$COMMONS:build/stubs" -d build/agent $(find src/legacyshim -name '*.java' ! -path '*/compat/*')
javac --release 21 -cp "$ASM:$COMMONS" -d build/tools tools/Relocate.java
# stand-ins for removed server classes: only ever loaded from a converted jar, hence .bin
mkdir -p build/stubs-compat build/compat build/agent/legacyshim-support
javac --release 21 -d build/stubs-compat $(find stubs-compat -name '*.java')
javac --release 21 -cp build/stubs-compat -d build/compat src/legacyshim/compat/*.java
for c in build/compat/legacyshim/compat/*.class; do cp "$c" "build/agent/legacyshim-support/$(basename "$c" .class).bin"; done
# ASM core and commons are both relocated into the agent
mkdir -p build/asm && (cd build/asm && jar xf "$ASM" org && jar xf "$COMMONS" org) && jar --create --file build/asm.jar -C build/asm org
java -cp "build/tools:$ASM:$COMMONS" Relocate build/asm.jar build/agent
cp src/resources/* NOTICE-ASM.txt LICENSE build/agent/
printf 'Premain-Class: legacyshim.Agent\nMain-Class: legacyshim.Agent\nBoot-Class-Path: legacyshim.jar\n' > build/manifest
jar --create --file build/legacyshim.jar --manifest build/manifest -C build/agent .
# same classes, packaged as a converter plugin
cp plugin/plugin.yml build/agent/
jar --create --file build/LegacyShim-plugin.jar -C build/agent .
echo "built build/LegacyShim-plugin.jar"
echo "built build/legacyshim.jar (do not rename it: Boot-Class-Path uses the file name)"
