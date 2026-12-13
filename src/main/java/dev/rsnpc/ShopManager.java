package dev.rsnpc;

import net.citizensnpcs.api.event.NPCRightClickEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.*;

public class ShopManager implements Listener {
    private final RsNpcPlugin plugin;
    private final File file;
    private final Map<Material, Double> pool = new LinkedHashMap<>();
    private final List<Material> current = new ArrayList<>();
    private long slotId = Long.MIN_VALUE;
    private final Random random = new Random();

    public ShopManager(RsNpcPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "shop.yml");
    }

    // ---------------------------------------------------------------- time

    private ZoneId zone() {
        try {
            return ZoneId.of(plugin.getConfig().getString("timezone", "Europe/Paris"));
        } catch (Exception e) {
            return ZoneId.of("Europe/Paris");
        }
    }

    /** Identifies the current 12 hour block (00:00-11:59 or 12:00-23:59). */
    private long currentSlot() {
        ZonedDateTime n = ZonedDateTime.now(zone());
        return n.toLocalDate().toEpochDay() * 2 + (n.getHour() >= 12 ? 1 : 0);
    }

    private ZonedDateTime nextRotation() {
        ZoneId z = zone();
        ZonedDateTime n = ZonedDateTime.now(z);
        if (n.getHour() < 12) return n.toLocalDate().atTime(12, 0).atZone(z);
        return n.toLocalDate().plusDays(1).atStartOfDay(z);
    }

    private String timeLeft() {
        Duration d = Duration.between(ZonedDateTime.now(zone()), nextRotation());
        long s = Math.max(0, d.getSeconds());
        return (s / 3600) + "h " + ((s % 3600) / 60) + "m " + (s % 60) + "s";
    }

    // ---------------------------------------------------------------- data

    public void start() {
        load();
        long now = currentSlot();
        if (slotId != now) {
            slotId = now;
            rotate();
        } else {
            topUp();
        }
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
    }

    private void tick() {
        long now = currentSlot();
        if (now != slotId) {
            slotId = now;
            rotate();
        } else {
            refreshOpen();
        }
    }

    private void load() {
        pool.clear();
        current.clear();
        if (!file.exists()) return;
        YamlConfiguration cfg = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection sec = cfg.getConfigurationSection("pool");
        if (sec != null) {
            for (String key : sec.getKeys(false)) {
                Material m = Material.matchMaterial(key);
                if (m != null) pool.put(m, sec.getDouble(key));
            }
        }
        for (String s : cfg.getStringList("current")) {
            Material m = Material.matchMaterial(s);
            if (m != null && pool.containsKey(m)) current.add(m);
        }
        slotId = cfg.getLong("slot", Long.MIN_VALUE);
    }

    public void save() {
        YamlConfiguration cfg = new YamlConfiguration();
        for (Map.Entry<Material, Double> e : pool.entrySet()) {
            cfg.set("pool." + e.getKey().name(), e.getValue());
        }
        List<String> cur = new ArrayList<>();
        for (Material m : current) cur.add(m.name());
        cfg.set("current", cur);
        cfg.set("slot", slotId);
        try {
            plugin.getDataFolder().mkdirs();
            cfg.save(file);
        } catch (IOException e) {
            plugin.getLogger().warning("Could not save shop.yml: " + e);
        }
    }

    public Map<Material, Double> pool() {
        return pool;
    }

    public void setItem(Material m, double price) {
        pool.put(m, price);
        // a new item normally enters play at the next rotation, but free slots are filled right away
        topUp();
        refreshOpen();
        save();
    }

    public boolean removeItem(Material m) {
        if (pool.remove(m) == null) return false;
        current.remove(m);
        topUp();
        refreshOpen();
        save();
        return true;
    }

    /** Fills empty shop slots (up to 4) with pool items that are not already on sale. */
    private void topUp() {
        List<Material> spare = new ArrayList<>(pool.keySet());
        spare.removeAll(current);
        Collections.shuffle(spare, random);
        for (Material m : spare) {
            if (current.size() >= 4) break;
            current.add(m);
        }
    }

    /** Picks 4 items, preferring ones that were not in the previous set. */
    public void rotate() {
        List<Material> previous = new ArrayList<>(current);
        List<Material> fresh = new ArrayList<>(pool.keySet());
        fresh.removeAll(previous);
        Collections.shuffle(fresh, random);
        List<Material> next = new ArrayList<>();
        for (Material m : fresh) {
            if (next.size() >= 4) break;
            next.add(m);
        }
        if (next.size() < 4) {
            List<Material> rest = new ArrayList<>(pool.keySet());
            rest.removeAll(next);
            Collections.shuffle(rest, random);
            for (Material m : rest) {
                if (next.size() >= 4) break;
                next.add(m);
            }
        }
        current.clear();
        current.addAll(next);
        refreshOpen();
        save();
    }

    // ---------------------------------------------------------------- gui

    public void open(Player p, boolean canSell) {
        Gui.ShopHolder holder = new Gui.ShopHolder(canSell);
        Inventory inv = Bukkit.createInventory(holder, 9, Component.text("Rotation Shop", TextColor.color(Integer.parseInt(plugin.shopColorHex(), 16))));
        holder.setInventory(inv);
        fill(inv, canSell);
        p.openInventory(inv);
    }

    private void fill(Inventory inv, boolean canSell) {
        inv.clear();
        String left = timeLeft();
        for (int i = 0; i < current.size() && i < 4; i++) {
            Material m = current.get(i);
            Double price = pool.get(m);
            if (price == null) continue;
            List<Component> lore = new ArrayList<>();
            lore.add(Gui.text("Sell 1: " + fmt(price) + " coins", NamedTextColor.GOLD));
            lore.add(Component.empty());
            if (canSell) {
                lore.add(Gui.text("Left/Right click: sell 1", NamedTextColor.GRAY));
                lore.add(Gui.text("Shift click: sell all", NamedTextColor.GRAY));
            } else {
                lore.add(Gui.text("Visit Violet to sell items", NamedTextColor.RED));
            }
            lore.add(Component.empty());
            lore.add(Gui.text("Resets in: " + left, NamedTextColor.AQUA));
            inv.setItem(1 + 2 * i, Gui.item(m, null, false, lore.toArray(new Component[0])));
        }
    }

    private void refreshOpen() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            Inventory top = p.getOpenInventory().getTopInventory();
            if (top.getHolder() instanceof Gui.ShopHolder h) fill(top, h.canSell);
        }
    }

    // ---------------------------------------------------------------- events

    @EventHandler
    public void onNpcClick(NPCRightClickEvent e) {
        if ("violet".equals(e.getNPC().data().get("rsnpc-kind"))) {
            open(e.getClicker(), true);
        }
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        Inventory top = e.getView().getTopInventory();
        if (!(top.getHolder() instanceof Gui.ShopHolder h)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p)) return;
        if (!top.equals(e.getClickedInventory())) return;
        int slot = e.getSlot();
        if (slot < 1 || slot > 7 || slot % 2 == 0) return;
        int index = (slot - 1) / 2;
        if (index >= current.size()) return;
        ClickType click = e.getClick();
        if (click != ClickType.LEFT && click != ClickType.RIGHT
                && click != ClickType.SHIFT_LEFT && click != ClickType.SHIFT_RIGHT) return;
        if (!h.canSell) {
            p.sendMessage(Gui.text("You can only sell items by talking to Violet.", NamedTextColor.RED));
            return;
        }
        Material m = current.get(index);
        Double price = pool.get(m);
        if (price == null) return;
        sell(p, m, price, click.isShiftClick());
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Gui.ShopHolder) e.setCancelled(true);
    }

    // ---------------------------------------------------------------- selling

    private boolean isCustom(ItemStack it) {
        if (!it.hasItemMeta()) return false;
        ItemMeta meta = it.getItemMeta();
        return meta.hasDisplayName() || meta.hasLore();
    }

    private void sell(Player p, Material m, double price, boolean all) {
        if (!plugin.economy().available()) {
            p.sendMessage(Gui.text("The Coins plugin is not installed, selling is unavailable.", NamedTextColor.RED));
            return;
        }
        PlayerInventory inv = p.getInventory();
        ItemStack[] contents = inv.getStorageContents();
        int need = all ? Integer.MAX_VALUE : 1;
        int taken = 0;
        for (int i = 0; i < contents.length && taken < need; i++) {
            ItemStack it = contents[i];
            // items with a custom name or lore are never sold
            if (it == null || it.getType() != m || isCustom(it)) continue;
            int take = Math.min(it.getAmount(), need - taken);
            taken += take;
            if (take >= it.getAmount()) contents[i] = null;
            else it.setAmount(it.getAmount() - take);
        }
        if (taken == 0) {
            p.sendMessage(Gui.text("You don't have any " + pretty(m) + " to sell.", NamedTextColor.RED));
            return;
        }
        double total = price * taken;
        if (!plugin.economy().deposit(p.getUniqueId(), total)) {
            p.sendMessage(Gui.text("Payment failed, nothing was sold.", NamedTextColor.RED));
            return;
        }
        inv.setStorageContents(contents);
        p.sendMessage(Gui.text("Sold " + taken + "x " + pretty(m) + " for " + fmt(total) + " coins.", NamedTextColor.GREEN));
        p.playSound(p.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 1.2f);
    }

    static String pretty(Material m) {
        return m.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    static String fmt(double v) {
        if (v == Math.floor(v)) return String.format(Locale.US, "%,d", (long) v);
        return String.format(Locale.US, "%,.2f", v);
    }
}
