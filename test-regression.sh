#!/bin/sh
# Safety regressions (fake API). Needs a finished build (./build.sh).
set -eu
cd "$(dirname "$0")"
D=build/r; T=test/regression
rm -rf $D && mkdir -p $D/old $D/new $D/plug $D/tmp
javac --release 8 -Xlint:-options -d $D/old $(find $T/old -name '*.java')
javac --release 21 -d $D/new $(find $T/new -name '*.java')
javac --release 8 -Xlint:-options -cp $D/old -d $D/plug $T/plug/*.java
cp -r build/agent $D/run
javac -cp $D/run -d $D/run $T/run/Regress.java
java -Xverify:all -cp $D/run legacyshim.Regress $D/new $D/plug $D/tmp
