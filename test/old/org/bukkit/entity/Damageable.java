package org.bukkit.entity; public interface Damageable extends Entity { int getHealth(); void setHealth(int h); int getMaxHealth(); void damage(int d); }
