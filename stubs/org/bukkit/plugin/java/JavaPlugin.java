package org.bukkit.plugin.java;
public abstract class JavaPlugin {
    public void onEnable() {}
    public boolean onCommand(org.bukkit.command.CommandSender s, org.bukkit.command.Command c, String l, String[] a) { return false; }
    public java.io.File getDataFolder() { return dataFolder; }
    public final org.bukkit.Server getServer() { return server; }
    public java.util.logging.Logger getLogger() { return java.util.logging.Logger.getLogger("stub"); }
    public java.io.File dataFolder;
    public org.bukkit.Server server;
}
