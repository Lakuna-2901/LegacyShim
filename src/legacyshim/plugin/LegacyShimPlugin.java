package legacyshim.plugin;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.List;
import legacyshim.Converter;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

public final class LegacyShimPlugin extends JavaPlugin {
    @Override public void onEnable() {
        new File(getDataFolder(), "in").mkdirs();
        new File(getDataFolder(), "rules").mkdirs();
        getLogger().info("Put old jars into " + new File(getDataFolder(), "in") + " and run /legacyshim scan <file>");
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        boolean scan = args.length == 2 && args[0].equals("scan");
        boolean convert = args.length >= 2 && args[0].equals("convert")
                && (args.length == 2 || args.length == 3 && args[2].equals("force"));
        if (!scan && !convert) {
            sender.sendMessage("/legacyshim scan <file.jar> | convert <file.jar> [force]  (ファイル名に空白は使えません)");
            return true;
        }
        try {
            run(sender, args[1], convert, args.length == 3);
        } catch (Exception | LinkageError e) {
            sender.sendMessage("失敗しました(何も出力していません): " + e.getMessage());
            getLogger().warning(e.toString());
        }
        return true;
    }

    /**
     * The very conversion the server applies when it loads this plugin (UnsafeValues.processClass), or null if
     * this server has none. Reflection keeps the plugin loadable on servers without that method.
     */
    private Converter.ServerPass serverPass(Path source) throws Exception {
        Object server = getServer(), unsafe;
        java.lang.reflect.Method process;
        Class<?> descriptionType;
        try {
            descriptionType = Class.forName("org.bukkit.plugin.PluginDescriptionFile", true, JavaPlugin.class.getClassLoader());
            unsafe = Class.forName("org.bukkit.Server", true, JavaPlugin.class.getClassLoader()).getMethod("getUnsafe").invoke(server);
            process = Class.forName("org.bukkit.UnsafeValues", true, JavaPlugin.class.getClassLoader())
                    .getMethod("processClass", descriptionType, String.class, byte[].class);
        } catch (ReflectiveOperationException e) {
            return null;
        }
        Object description;
        try (var jar = new java.util.jar.JarFile(source.toFile()); var in = jar.getInputStream(jar.getEntry("plugin.yml"))) {
            description = descriptionType.getConstructor(InputStream.class).newInstance(in);
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw new IOException("サーバーがこの plugin.yml を読めません: " + e.getCause().getMessage(), e.getCause());
        }
        return (path, bytes) -> (byte[]) process.invoke(unsafe, description, path, bytes);
    }

    private void run(CommandSender sender, String file, boolean convert, boolean force) throws Exception {
        if (!file.matches("[^/\\\\]+\\.jar")) throw new IOException("in フォルダ内の jar 名だけを指定してください");
        Path data = getDataFolder().toPath().toAbsolutePath();
        Path source = data.resolve("in").resolve(file), plugins = data.getParent();
        if (!Files.isRegularFile(source)) throw new IOException("ありません: " + source);
        Path target = null;
        if (convert) {
            String name = Converter.pluginName(source);
            try (var jars = Files.newDirectoryStream(plugins, "*.jar")) {
                for (Path p : jars) {
                    String other;
                    try { other = Converter.pluginName(p); } catch (IOException ignored) { continue; }
                    if (other.equalsIgnoreCase(name)) throw new IOException(name + " は既にあります: " + p.getFileName());
                }
            }
            target = plugins.resolve(file.replaceFirst("\\.jar$", "-shim.jar"));
        }
        var server = getServer().getClass();
        Converter.pluginName(source); // clear message for jars that are not Bukkit plugins
        var pass = serverPass(source);
        Path rules = data.resolve("rules");
        if (pass == null) sender.sendMessage("Paper自身の変換を確認できないため、Paperが直せる箇所も未解決と数えます");
        var outcome = new Converter(server.getClassLoader(), server.getPackageName(), pass, Files.isDirectory(rules) ? rules : null).convert(source, target, force);
        Path report = data.resolve(file + ".report.txt");
        Files.write(report, outcome.lines(), StandardCharsets.UTF_8);
        sender.sendMessage("変換できる箇所=" + outcome.rewritten() + " Paperが対応=" + outcome.byServer()
                + " 危険なため拒否=" + outcome.refused() + " 未解決=" + outcome.unresolved() + " 詳細: " + report);
        if (outcome.userRules() > 0) sender.sendMessage("追加ルール: " + outcome.userRules() + " 件を読み込みました"
                + (outcome.unusableRules() > 0 ? "。うち " + outcome.unusableRules() + " 件は変換先がこのサーバーにないため使えません(詳細の NOTE)" : ""));
        long ids = outcome.lines().stream()
                .filter(l -> l.matches("REWRITE .* : \\S*Inventory\\.(contains|first|all|remove)\\(I.*")).count();
        if (ids > 0) sender.sendMessage("注意: 数値IDでアイテムを探す処理が " + ids + " 箇所あります。変換後は色違いなどに一致せず、旧版と結果が変わることがあります");
        if (outcome.lines().stream().anyMatch(l -> l.endsWith("-> legacyshim/compat/Potion"))) {
            sender.sendMessage("注意: 消えた Potion クラスを代替クラスで補います。旧データ値(8196など)で作ったポーションは、Paperで種類が失われ水入り瓶になります");
        }
        if (!convert) return;
        if (outcome.written() != null) {
            sender.sendMessage("出力: " + outcome.written().getFileName() + " (再起動で読み込みます。先にバックアップを)"
                    + (outcome.blocking() > 0 ? " ※部分変換です。動作は保証できません" : " ※読み込めても、機能の動作は別に確認してください"));
        } else if (outcome.rewritten() == 0) {
            sender.sendMessage("変換する箇所がないため出力していません。そのまま試す場合は元の jar をコピーしてください");
        } else {
            sender.sendMessage((outcome.unresolved() > 0 ? "未解決" : "拒否した箇所") + "があるため出力していません。承知で出力するには convert " + file + " force");
        }
    }
}
