package dev.rsnpc;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.Arrays;

public final class Gui {
    public static final TextColor VIOLET = TextColor.color(0x8F00FF);

    private Gui() {
    }

    public enum Page {MAIN, ARMOR, HANDS, PATH}

    public static Component text(String s, TextColor c) {
        return Component.text(s, c).decoration(TextDecoration.ITALIC, false);
    }

    /** name may be null to keep the default item name. */
    public static ItemStack item(Material m, Component name, boolean glint, Component... lore) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        if (name != null) meta.displayName(name);
        if (lore != null && lore.length > 0) meta.lore(Arrays.asList(lore));
        if (glint) meta.setEnchantmentGlintOverride(true);
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ADDITIONAL_TOOLTIP);
        it.setItemMeta(meta);
        return it;
    }

    public static final class ShopHolder implements InventoryHolder {
        public final boolean canSell;
        private Inventory inv;

        public ShopHolder(boolean canSell) {
            this.canSell = canSell;
        }

        public void setInventory(Inventory inv) {
            this.inv = inv;
        }

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    public static final class EditHolder implements InventoryHolder {
        public final int npcId;
        public final Page page;
        private Inventory inv;

        public EditHolder(int npcId, Page page) {
            this.npcId = npcId;
            this.page = page;
        }

        public void setInventory(Inventory inv) {
            this.inv = inv;
        }

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }
}
