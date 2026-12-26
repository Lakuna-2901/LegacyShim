import org.bukkit.*;
class SuperLoad extends ClassLoader { protected Class<?> loadClass(String n, boolean r) throws ClassNotFoundException { return super.loadClass(n, r); } }
class ForName { static Object go() throws Exception { return Class.forName("java.lang.String"); } }
class SoundOnly { static Object go() { return Sound.valueOf("X"); } }
class ExtendsGone extends Gone { static boolean t(Object o){ return o instanceof Gone; } }
class OverridesOld extends Api { public void overrideMe(int v){} }
class CtorMissing { static Object go() { return new Api(); } }
class CtorParent { static Object go() { return new Api("x"); } }
class Collide { static Object go() { Holder.api.fAa(1); Holder.api.fBB(1); return "done"; } }
class ReturnNarrow { static Object go() { return Holder.api.find(); } }
class StaticGone { static Object go() { Api.st(); return "ok"; } }
class SubOwner extends Api { Object go2() { return count(); } }
class NmsSend { static Object go() { new net.minecraft.server.Conn().a("packet"); return "ok"; } }
class Shooter { static Object go() { org.bukkit.entity.Arrow a = null; return a.getShooter(); } }
class Loads { static Object go() throws Exception { return Loads.class.getClassLoader().loadClass("java.lang.String"); } }
class InstanceofGone { static boolean t(Object o){ return o instanceof Gone; } }
class HandlerParamGone { public void on(Gone g){} }
class GenericGone { java.util.List<Gone> list; static Object go() { java.util.List<Gone> l = null; return l; } }
class OldTick extends Base { @Override public void tick(int v){} }
class BothTicks extends Base { @Override public void tick(int v){} public void tick(double v){} }
class GoodOverride extends Base { @Override public String val(){return "x";} public boolean has(StringBuilder own){return true;} }
class SubCall extends Base { static Object go() { return new SubCall().getDamage(); } }
class SubGone extends Base { static Object go() { return new SubGone().gone(); } }
class UseGone { static Object go() { return new Gone().size(); } }
class CallGone { static Object go(Gone g) { return g.size(); } }
class SoundOld { static Object go() { return Sound.OLDX + " " + Sound.valueOf("OLDX"); } }
class UseIds { static Object go() { return Ids.of(1); } }
class OwnReturn extends Base { public GoodOverride extra(int v){ return null; } }
class Pot {
  static Object go() { return "" + new org.bukkit.potion.Potion(org.bukkit.potion.PotionType.POISON).splash().toItemStack(2); }
  static Object read(org.bukkit.inventory.ItemStack i) { org.bukkit.potion.Potion p = org.bukkit.potion.Potion.fromItemStack(i); return p.getType() + " " + p.getLevel() + " " + p.hasExtendedDuration() + " " + p.isSplash(); }
  static Object flip(org.bukkit.inventory.ItemStack i) { org.bukkit.potion.Potion p = org.bukkit.potion.Potion.fromItemStack(i); p.setSplash(!p.isSplash()); p.apply(i); return "" + i; } }
class PotEffects { static Object go() { return new org.bukkit.potion.Potion(null).getEffects(); } }
class Yaml { static Object go() { return "" + org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(new java.io.ByteArrayInputStream(new byte[]{(byte)0xE3,(byte)0x81,(byte)0x82})); } }
class YamlNull { static Object go() { return org.bukkit.configuration.file.YamlConfiguration.loadConfiguration((java.io.InputStream) null); } }
class YamlOther { static Object go() { return org.bukkit.configuration.file.YamlConfiguration.loadOther(null); } }
class PotOwner extends Base { static org.bukkit.potion.Potion keep; org.bukkit.potion.Potion mine; PotOwner(org.bukkit.potion.Potion p) { mine = p; } static String show(org.bukkit.potion.Potion p) { return "" + p.getType(); } }
class PotUser { static Object go() { PotOwner.keep = new org.bukkit.potion.Potion(org.bukkit.potion.PotionType.POISON); return PotOwner.show(new PotOwner(PotOwner.keep).mine); } }
