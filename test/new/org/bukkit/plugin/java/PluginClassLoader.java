package org.bukkit.plugin.java;
public final class PluginClassLoader extends java.net.URLClassLoader {
    public PluginClassLoader(java.net.URL jar) { super(new java.net.URL[]{jar}, PluginClassLoader.class.getClassLoader()); }
    @Override public java.net.URL getResource(String name) { return findResource(name); } // same as the real one
}
