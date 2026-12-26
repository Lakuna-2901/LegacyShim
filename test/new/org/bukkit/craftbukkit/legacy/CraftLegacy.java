package org.bukkit.craftbukkit.legacy; import org.bukkit.Material; public class CraftLegacy { public static Material fromLegacy(Material m){ return m==Material.LEGACY_STONE?Material.STONE:m; } }
