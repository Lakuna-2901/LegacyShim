package org.bukkit.inventory; import org.bukkit.Material; import org.bukkit.inventory.meta.*; import org.bukkit.potion.PotionType;
public class ItemStack { Material type; public int amount; PotionType base;
 public ItemStack(Material t, int n){type=t;amount=n;} public ItemStack(Material t, PotionType b){type=t;amount=1;base=b;}
 public Material getType(){return type;} public void setType(Material t){type=t;}
 public ItemMeta getItemMeta(){ if(!type.name().endsWith("POTION")) return null; final PotionType[] b={base}; return new PotionMeta(){ public void setBasePotionType(PotionType t){b[0]=t;} public PotionType getBasePotionType(){return b[0];} }; }
 public boolean setItemMeta(ItemMeta m){ base=((PotionMeta)m).getBasePotionType(); return true; }
 public String toString(){return type+"x"+amount+":"+base;} }
