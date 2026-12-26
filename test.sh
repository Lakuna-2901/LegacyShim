#!/bin/sh
# Simulated server only. This does NOT test Paper.
set -eu
cd "$(dirname "$0")"
./build.sh >/dev/null
# independent of the rest: only reads build/agent, writes build/r
./test-regression.sh > build/regression.log 2>&1 & regression=$!
rm -rf build/t && mkdir -p build/t/old build/t/new build/t/plugin build/t/launch
javac --release 8 -Xlint:-options -d build/t/old $(find test/common test/old -name '*.java')
javac --release 8 -Xlint:-options -cp build/t/old -d build/t/plugin test/plugin/*.java
printf 'name: OldPlugin\nversion: 1\nmain: demo.OldPlugin\n' > build/t/plugin/plugin.yml
jar --create --file build/t/OldPlugin.jar -C build/t/plugin .
javac --release 21 -d build/t/new $(find test/common test/new stubs -name '*.java' ! -path 'stubs/org/bukkit/Server.java')
jar --create --file build/t/server.jar -C build/t/new .
javac --release 21 -d build/t/launch test/harness/Launch.java
before=$(sha256sum build/t/OldPlugin.jar)
fail=0
has() { if printf '%s' "$2" | grep -qF -- "$3"; then echo "PASS $1"; else echo "FAIL $1 (wanted: $3)"; fail=1; fi; }
run() { java -Xverify:all $1 -cp build/t/launch Launch build/t/server.jar build/t/OldPlugin.jar 2>&1; }
R=build/t/report.txt

run "" > build/t/off.log & a1=$!
run "-javaagent:build/legacyshim.jar=report=$R.r" > build/t/rep.log & a2=$!
run "-javaagent:build/legacyshim.jar=mode=rewrite,report=$R" > build/t/o.log & a3=$!
wait $a1; wait $a2; wait $a3
off=$(cat build/t/off.log); rep=$(cat build/t/rep.log); o=$(cat build/t/o.log)
has "no agent breaks" "$off" "T players threw NoSuchMethodError"
has "report mode changes nothing" "$rep" "T players threw NoSuchMethodError"
has "report mode lists" "$rep" "WOULD-REWRITE"
has players "$o" "T players=1,1,alice"
has method-ref "$o" "T methodRef=1"
has health-rounds-up "$o" "T health=8/20"
has int-args-widened "$o" "CALL setHealth[20.0]"
has damage "$o" "CALL damage[3.0]"
has event "$o" "T event=3->6"
has shooter-or-null "$o" "T shooter=8,null"
has inventory "$o" "T inventory=true,3"
has inventory-id "$o" "CALL remove[DIAMOND]"
has constructor "$o" "T items=DIAMONDx2:1,5"
has sounds "$o" "T sound=ENTITY_PLAYER_LEVELUP,UI_BUTTON_CLICK"
has byte-set "$o" "CALL getTargetBlock[[STONE], 5]"
has reflection "$o" "T reflect=CraftServer"
has relocated-class "$o" "T direct=modern-cb"
has no-fake-success "$o" "T gone threw NoSuchMethodError"
has unresolved-reported "$(cat $R)" "UNRESOLVED [OldPlugin.jar]"
a=$(java -jar build/legacyshim.jar analyze --api build/t/server.jar build/t/OldPlugin.jar)
has offline-analyze "$a" "unresolved=1"
printf 'class org/bukkit/A org/bukkit/B\nfield org/bukkit/Sound LEVEL_UP UI_BUTTON_CLICK\nfield org/bukkit/Sound CLICK ENTITY_PLAYER_LEVELUP\n' > build/t/user.rules
u=$(run "-javaagent:build/legacyshim.jar=mode=rewrite,report=$R.u,rules=build/t/user.rules")
has "agent: user rule for constant and valueOf" "$u" "T sound=UI_BUTTON_CLICK,ENTITY_PLAYER_LEVELUP"
has "agent: unusable rule reported" "$u" "NOTE rule cannot apply: user.rules:1"
printf 'clas x y\n' > build/t/bad.rules
u=$(java -jar build/legacyshim.jar analyze --api build/t/server.jar --rules build/t/bad.rules build/t/OldPlugin.jar 2>&1) || true
has "analyze: bad rule stops" "$u" "bad.rules:1"
[ "$before" = "$(sha256sum build/t/OldPlugin.jar)" ] && echo "PASS jar unchanged" || { echo "FAIL jar changed"; fail=1; }
# --- converter plugin: convert, then run the COPY with no agent ---
P=build/t/plugins; mkdir -p $P/LegacyShim/in; cp build/t/OldPlugin.jar $P/LegacyShim/in/
cat > build/t/C.java <<'J'
public class C {
    public static void main(String[] a) throws Exception {
        var s = new java.net.URLClassLoader(new java.net.URL[]{new java.io.File("build/t/server.jar").toURI().toURL()}, ClassLoader.getPlatformClassLoader());
        Thread.currentThread().setContextClassLoader(s);
        s.loadClass("ServerMain").getMethod("run", String.class).invoke(null, a[0]);
    }
}
J
javac -d build/t/launch build/t/C.java
conv() { java -Dstdout.encoding=UTF-8 -Dconverter=build/LegacyShim-plugin.jar -Dplugins=$P "-Dcommands=$1" -cp build/t/launch C build/t/OldPlugin.jar 2>&1; }
c=$(conv "scan OldPlugin.jar;convert OldPlugin.jar")
has "plugin refuses partial conversion" "$c" "未解決があるため出力していません"
[ ! -e $P/OldPlugin-shim.jar ] && echo "PASS nothing written without force" || { echo "FAIL written without force"; fail=1; }
mkdir -p $P/LegacyShim/rules; cp build/t/bad.rules $P/LegacyShim/rules/
c=$(conv "convert OldPlugin.jar force")
has "plugin: bad rule stops conversion" "$c" "bad.rules:1"
[ ! -e $P/OldPlugin-shim.jar ] && echo "PASS nothing written with a bad rule" || { echo "FAIL written with a bad rule"; fail=1; }
rm $P/LegacyShim/rules/bad.rules
printf 'class org/bukkit/A org/bukkit/B\n' > $P/LegacyShim/rules/ok.rules
c=$(conv "scan OldPlugin.jar")
has "plugin: rule count and unusable shown" "$c" "追加ルール: 1 件を読み込みました。うち 1 件"
rm $P/LegacyShim/rules/ok.rules
c=$(conv "convert OldPlugin.jar force;convert OldPlugin.jar force")
has "plugin converts with force" "$c" "出力: OldPlugin-shim.jar"
has "plugin warns about numeric id matching" "$c" "注意: 数値IDでアイテムを探す処理が 3 箇所"
has "plugin refuses duplicate" "$c" "は既にあります"
c=$(java -Xverify:all -cp build/t/launch C $P/OldPlugin-shim.jar 2>&1)
for w in "players=1,1,alice" "methodRef=1" "health=8/20" "event=3->6" "shooter=8,null" "inventory=true,3" "items=DIAMONDx2:1,5" \
         "sound=ENTITY_PLAYER_LEVELUP,UI_BUTTON_CLICK" "reflect=CraftServer" "direct=modern-cb" "gone threw NoSuchMethodError"; do
  has "converted copy: $w" "$c" "T $w"
done
has "converted copy: byte-set" "$c" "CALL getTargetBlock[[STONE], 5]"
cmp -s build/t/OldPlugin.jar $P/LegacyShim/in/OldPlugin.jar && echo "PASS source jar unchanged" || { echo "FAIL source changed"; fail=1; }
if [ $fail != 0 ]; then echo "$c" | head -40; fi

if [ $fail != 0 ]; then echo "$o"; echo "--- report"; echo "$rep" | head -30; fi
echo "--- safety regressions"
wait $regression || fail=1
cat build/regression.log
exit $fail
