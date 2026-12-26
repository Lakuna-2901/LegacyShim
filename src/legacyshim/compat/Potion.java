package legacyshim.compat;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionType;

/**
 * Stand-in for the removed org.bukkit.potion.Potion, copied into converted jars that need it.
 * Independent implementation on top of PotionMeta. Only members whose old meaning can be kept exist here;
 * every other member of the old class stays UNRESOLVED (for example getEffects: splash durations differ by version).
 *
 * The server rewrites getType() and Material constants inside old plugins to LEGACY_ values, and this class is loaded
 * as part of such a plugin. Those few accesses use reflection so that they always see the real material.
 */
public final class Potion {
    /** As the plugin sees it: null for bottles without an effect that were read from an item. */
    private final PotionType type;
    /** As the server stores it, including LONG_ and STRONG_ variants. */
    private final PotionType stored;
    private boolean splash;

    public Potion(PotionType type) { this(type, type, false); }

    private Potion(PotionType type, PotionType stored, boolean splash) {
        if (stored == null) throw new IllegalArgumentException("Potion type cannot be null");
        this.type = type;
        this.stored = stored;
        this.splash = splash;
    }

    public static Potion fromItemStack(ItemStack item) {
        if (item == null) throw new IllegalArgumentException("item cannot be null");
        String material = material(item);
        // Lingering potions did not exist in the old API and have no truthful representation.
        if (!material.equals("POTION") && !material.equals("SPLASH_POTION")) throw new IllegalArgumentException("item is not a potion: " + material);
        PotionType stored = item.getItemMeta() instanceof PotionMeta m ? m.getBasePotionType() : null;
        if (stored == null) stored = PotionType.WATER;
        return new Potion(noEffect(stored) ? null : plain(stored), stored, material.equals("SPLASH_POTION"));
    }

    public PotionType getType() { return type; }

    public int getLevel() { return noEffect(stored) ? 0 : stored.name().startsWith("STRONG_") ? 2 : 1; }

    public boolean hasExtendedDuration() { return stored.name().startsWith("LONG_"); }

    public boolean isSplash() { return splash; }

    public void setSplash(boolean splash) { this.splash = splash; }

    public Potion splash() { setSplash(true); return this; }

    public ItemStack toItemStack(int amount) {
        ItemStack item = new ItemStack(real(splash ? "SPLASH_POTION" : "POTION"), amount);
        write(item);
        return item;
    }

    /** Makes an existing potion item this potion. */
    public void apply(ItemStack item) {
        if (item == null) throw new IllegalArgumentException("itemstack can't be null");
        String now = material(item), wanted = splash ? "SPLASH_POTION" : "POTION";
        if (!now.equals("POTION") && !now.equals("SPLASH_POTION")) throw new IllegalArgumentException("given itemstack is not a potion");
        if (!now.equals(wanted)) {
            try {
                ItemStack.class.getMethod("setType", Material.class).invoke(item, real(wanted));
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("legacyshim: cannot change the potion item", e);
            }
        }
        write(item);
    }

    private void write(ItemStack item) {
        if (!(item.getItemMeta() instanceof PotionMeta meta)) throw new IllegalStateException("legacyshim: server gave no potion data");
        meta.setBasePotionType(stored);
        item.setItemMeta(meta);
    }

    private static boolean noEffect(PotionType t) {
        return switch (t.name()) {
            case "WATER", "MUNDANE", "THICK", "AWKWARD" -> true;
            default -> false;
        };
    }

    private static PotionType plain(PotionType t) {
        String n = t.name();
        return n.startsWith("LONG_") ? PotionType.valueOf(n.substring(5)) : n.startsWith("STRONG_") ? PotionType.valueOf(n.substring(7)) : t;
    }

    private static String material(ItemStack item) {
        try {
            return ((Enum<?>) ItemStack.class.getMethod("getType").invoke(item)).name();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("legacyshim: cannot read the item type", e);
        }
    }

    private static Material real(String name) {
        try {
            return (Material) Material.class.getField(name).get(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("legacyshim: no material " + name, e);
        }
    }
}
