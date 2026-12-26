package org.bukkit.entity; public interface Damageable extends Entity { double getHealth(); void setHealth(double h); double getMaxHealth(); void damage(double d); }
