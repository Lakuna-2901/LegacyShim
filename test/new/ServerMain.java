import java.io.File;
import java.lang.reflect.*;
import java.util.*;
import org.bukkit.*;
import org.bukkit.entity.*;
import org.bukkit.inventory.*;

public class ServerMain {
    static Object fake(Class<?> type, Map<String, Object> values, List<String> calls) {
        return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, m, a) -> {
            if (a != null) calls.add(m.getName() + Arrays.toString(a));
            return values.get(m.getName());
        });
    }
    /** Drives the real converter plugin the way the server would: command in, jar out. */
    static void convert(String old, String pluginJar) throws Exception {
        var plugins = new File(System.getProperty("plugins"));
        Bukkit.server = () -> List.of();
        try (var loader = new org.bukkit.plugin.java.PluginClassLoader(new File(pluginJar).toURI().toURL())) {
            var type = loader.loadClass("legacyshim.plugin.LegacyShimPlugin");
            var plugin = type.getConstructor().newInstance();
            type.getField("dataFolder").set(plugin, new File(plugins, "LegacyShim"));
            type.getField("server").set(plugin, Bukkit.server);
            var sender = new org.bukkit.command.CommandSender() {
                public void sendMessage(String m) { System.out.println("MSG " + m); }
            };
            var onCommand = type.getMethod("onCommand", org.bukkit.command.CommandSender.class,
                    org.bukkit.command.Command.class, String.class, String[].class);
            for (String line : System.getProperty("commands").split(";")) {
                onCommand.invoke(plugin, sender, null, "legacyshim", line.split(" "));
            }
        }
    }

    public static void run(String jar) throws Exception {
        String converter = System.getProperty("converter");
        if (converter != null) { convert(jar, converter); return; }
        List<String> calls = new ArrayList<>();
        var player = (Player) fake(Player.class, Map.of("getName", "alice", "getHealth", 7.2, "getMaxHealth", 20.0,
                "getTargetBlock", new org.bukkit.block.Block("b")), calls);
        var dispenser = new org.bukkit.projectiles.ProjectileSource() {};
        var fromPlayer = (Projectile) fake(Projectile.class, Map.of("getShooter", player), calls);
        var fromBlock = (Projectile) fake(Projectile.class, Map.of("getShooter", dispenser), calls);
        var inventory = (Inventory) fake(Inventory.class, Map.of("contains", true, "first", 3), calls);
        Bukkit.server = () -> List.of(player);
        try (var loader = new org.bukkit.plugin.java.PluginClassLoader(new File(jar).toURI().toURL())) {
            var type = loader.loadClass("demo.OldPlugin");
            for (String test : List.of("players", "methodRef", "health", "event", "shooter", "inventory", "items",
                    "sound", "target", "reflect", "direct", "gone")) {
                try {
                    Object r = type.getMethod(test, Player.class, Projectile.class, Projectile.class, Inventory.class)
                            .invoke(null, player, fromPlayer, fromBlock, inventory);
                    System.out.println("T " + test + "=" + r);
                } catch (InvocationTargetException e) {
                    System.out.println("T " + test + " threw " + e.getCause().getClass().getSimpleName());
                }
            }
        }
        calls.forEach(c -> System.out.println("CALL " + c.replaceAll("@\\w+", "")));
    }
}
