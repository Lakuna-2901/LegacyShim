package demo;

import java.util.*;
import java.util.function.Supplier;
import org.bukkit.*;
import org.bukkit.craftbukkit.v1_8_R3.CraftServer;
import org.bukkit.entity.*;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.inventory.*;

public class OldPlugin {
    public static Object players(Player p, Projectile a, Projectile b, Inventory i) {
        Player[] x = Bukkit.getOnlinePlayers(), y = Bukkit.getServer().getOnlinePlayers();
        return x.length + "," + y.length + "," + x[0].getName();
    }
    public static Object methodRef(Player p, Projectile a, Projectile b, Inventory i) {
        Supplier<Player[]> s = Bukkit::getOnlinePlayers;
        return s.get().length;
    }
    public static Object health(Player p, Projectile a, Projectile b, Inventory i) {
        int h = p.getHealth(), max = p.getMaxHealth();
        p.setHealth(max);
        p.damage(3);
        return h + "/" + max;
    }
    public static Object event(Player p, Projectile a, Projectile b, Inventory i) {
        EntityDamageEvent e = new EntityDamageEvent();
        int before = e.getDamage();
        e.setDamage(before * 2);
        return before + "->" + e.getDamage();
    }
    public static Object shooter(Player p, Projectile a, Projectile b, Inventory i) {
        return a.getShooter().getHealth() + "," + b.getShooter();
    }
    public static Object inventory(Player p, Projectile a, Projectile b, Inventory i) {
        i.remove(264);
        return i.contains(1) + "," + i.first(264);
    }
    public static Object items(Player p, Projectile a, Projectile b, Inventory i) {
        long pad = 5; // forces existing locals next to the spill slots
        ItemStack s = new ItemStack(264, 2, (short) 1);
        return s.describe() + "," + pad;
    }
    public static Object sound(Player p, Projectile a, Projectile b, Inventory i) {
        return Sound.LEVEL_UP + "," + Sound.valueOf("CLICK");
    }
    public static Object target(Player p, Projectile a, Projectile b, Inventory i) {
        return p.getTargetBlock(new HashSet<>(Collections.singletonList((byte) 1)), 5).id;
    }
    public static Object reflect(Player p, Projectile a, Projectile b, Inventory i) throws Exception {
        return Class.forName("org.bukkit.craftbukkit.v1_8_R3.CraftServer").getSimpleName();
    }
    public static Object direct(Player p, Projectile a, Projectile b, Inventory i) {
        return CraftServer.brand();
    }
    public static Object gone(Player p, Projectile a, Projectile b, Inventory i) {
        Bukkit.vanished(); // no rule exists: must still fail
        return "silently-succeeded";
    }
}
