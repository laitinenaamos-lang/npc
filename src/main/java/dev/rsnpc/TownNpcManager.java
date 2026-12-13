package dev.rsnpc;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.citizensnpcs.api.CitizensAPI;
import net.citizensnpcs.api.ai.Navigator;
import net.citizensnpcs.api.ai.NavigatorParameters;
import net.citizensnpcs.api.event.NPCSpawnEvent;
import net.citizensnpcs.api.npc.NPC;
import net.citizensnpcs.api.trait.trait.Equipment;
import net.citizensnpcs.trait.LookClose;
import net.citizensnpcs.trait.SitTrait;
import net.citizensnpcs.trait.SkinTrait;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.type.Slab;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.FishHook;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.io.File;
import java.io.IOException;
import java.util.*;

public class TownNpcManager implements Listener {
    public enum SpeedMode {NONE, SLOW, SPRINT, FASTEST}

    public static class Settings {
        boolean sit;
        boolean useItem;
        ItemStack[] armor = new ItemStack[4]; // helmet, chestplate, leggings, boots
        ItemStack main;
        ItemStack off;
        SpeedMode speed = SpeedMode.NONE;
        int restSeconds;
        Location start;
        Location end;
        List<Location> sides = new ArrayList<>();

        boolean hasPath() {
            return start != null && end != null;
        }

        List<Location> route() {
            List<Location> r = new ArrayList<>();
            r.add(start);
            r.addAll(sides);
            r.add(end);
            return r;
        }
    }

    private enum PromptType {CREATE_NAME, CREATE_SKIN, REST, PATH}

    private static class Prompt {
        PromptType type;
        int npcId;
        String name;
        Location start, end;
        List<Location> sides = new ArrayList<>();
        BukkitTask timeout;
    }

    private static class Runner {
        int index = 1;
        boolean forward = true;
        long waitUntil = 0;
        Location faceLoc; // the point whose look direction the NPC keeps while waiting
    }

    private static class UseState {
        long nextCycle = 0; // other items: next use pair; fishing rod: when to pull the line in
        long secondAt = 0;  // other items: second use; fishing rod: when to throw again after pulling in
        long lastCast = 0;
        FishHook hook;
    }

    private static final int[] ARMOR_SLOTS = {9, 12, 14, 17};
    private static final int[] HAND_SLOTS = {11, 15};

    private final RsNpcPlugin plugin;
    private final File file;
    private final Map<Integer, Settings> settings = new HashMap<>();
    private final Map<UUID, Prompt> prompts = new HashMap<>();
    private final Map<Integer, Runner> runners = new HashMap<>();
    private final Map<Integer, UseState> useStates = new HashMap<>();
    private final Map<Integer, Location> lastSeen = new HashMap<>();
    private final Map<Integer, Boolean> wasNear = new HashMap<>();
    private long lookTicks = 0;
    private final Set<Integer> holding = new HashSet<>();

    public TownNpcManager(RsNpcPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "towns.yml");
    }

    // ---------------------------------------------------------------- lifecycle

    public void start() {
        load();
        Bukkit.getScheduler().runTaskTimer(plugin, this::tickRunners, 20L, 10L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::tickUseItem, 40L, 10L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::tickVioletLook, 40L, 5L);
        // re-apply settings once Citizens has spawned its NPCs
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            for (NPC npc : CitizensAPI.getNPCRegistry()) {
                if (settings.containsKey(npc.getId())) apply(npc);
                if (isViolet(npc)) applyViolet(npc);
            }
        }, 60L);
    }

    private void load() {
        settings.clear();
        if (!file.exists()) return;
        YamlConfiguration cfg = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection sec = cfg.getConfigurationSection("npcs");
        if (sec == null) return;
        for (String key : sec.getKeys(false)) {
            ConfigurationSection c = sec.getConfigurationSection(key);
            if (c == null) continue;
            Settings s = new Settings();
            s.sit = c.getBoolean("sit");
            s.useItem = c.getBoolean("use-item");
            for (int i = 0; i < 4; i++) s.armor[i] = c.getItemStack("armor." + i);
            s.main = c.getItemStack("main");
            s.off = c.getItemStack("off");
            try {
                s.speed = SpeedMode.valueOf(c.getString("speed", "NONE"));
            } catch (IllegalArgumentException ignored) {
            }
            s.restSeconds = c.getInt("rest");
            s.start = c.getLocation("start");
            s.end = c.getLocation("end");
            List<?> raw = c.getList("sides");
            if (raw != null) for (Object o : raw) if (o instanceof Location l) s.sides.add(l);
            try {
                settings.put(Integer.parseInt(key), s);
            } catch (NumberFormatException ignored) {
            }
        }
    }

    public void save() {
        YamlConfiguration cfg = new YamlConfiguration();
        for (Map.Entry<Integer, Settings> e : settings.entrySet()) {
            String p = "npcs." + e.getKey() + ".";
            Settings s = e.getValue();
            cfg.set(p + "sit", s.sit);
            cfg.set(p + "use-item", s.useItem);
            for (int i = 0; i < 4; i++) cfg.set(p + "armor." + i, s.armor[i]);
            cfg.set(p + "main", s.main);
            cfg.set(p + "off", s.off);
            cfg.set(p + "speed", s.speed.name());
            cfg.set(p + "rest", s.restSeconds);
            cfg.set(p + "start", s.start);
            cfg.set(p + "end", s.end);
            cfg.set(p + "sides", s.sides);
        }
        try {
            plugin.getDataFolder().mkdirs();
            cfg.save(file);
        } catch (IOException e) {
            plugin.getLogger().warning("Could not save towns.yml: " + e);
        }
    }

    // ---------------------------------------------------------------- npc creation

    /** The shop NPC's name tag: the configured name in the configured hex colour (default light pink). */
    private String shopName() {
        StringBuilder sb = new StringBuilder("\u00A7x");
        for (char c : plugin.shopColorHex().toCharArray()) sb.append('\u00A7').append(c);
        return sb + plugin.shopNameText();
    }

    private Location centered(Player p) {
        Location l = p.getLocation();
        return new Location(l.getWorld(), l.getBlockX() + 0.5, l.getY(), l.getBlockZ() + 0.5, l.getYaw(), l.getPitch());
    }

    /** Turns the NPC so it looks in the same direction (yaw and pitch) as the given location. */
    private void face(NPC npc, Location look) {
        if (npc == null || !npc.isSpawned() || look == null) return;
        Location eye = npc.getEntity().getLocation().add(0, 1.62, 0);
        Vector dir = look.getDirection().multiply(10);
        npc.faceLocation(eye.add(dir));
    }

    private void faceLater(NPC npc, Location look) {
        // skins reload by respawning the NPC, so turn it again a little later
        for (long delay : new long[]{2L, 40L}) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> face(npc, look), delay);
        }
    }

    public void spawnViolet(Player p) {
        String skin = plugin.shopSkin();
        NPC npc = CitizensAPI.getNPCRegistry().createNPC(EntityType.PLAYER, shopName());
        npc.data().setPersistent("rsnpc-kind", "violet");
        npc.getOrAddTrait(SkinTrait.class).setSkinName(skin);
        npc.setProtected(true);
        npc.data().setPersistent(NPC.Metadata.COLLIDABLE, false);
        applyViolet(npc);
        Location at = centered(p);
        npc.spawn(at);
        faceLater(npc, at);
    }

    private int lookRange() {
        return plugin.shopLookRange();
    }

    private boolean isViolet(NPC npc) {
        return "violet".equals(npc.data().get("rsnpc-kind"));
    }

    private void applyViolet(NPC npc) {
        String wantedName = shopName();
        if (!wantedName.equals(npc.getName())) npc.setName(wantedName);
        String skin = plugin.shopSkin();
        SkinTrait skinTrait = npc.getOrAddTrait(SkinTrait.class);
        if (skinTrait.getSkinName() == null || !skinTrait.getSkinName().equalsIgnoreCase(skin)) {
            skinTrait.setSkinName(skin);
        }
        LookClose look = npc.getOrAddTrait(LookClose.class);
        look.lookClose(true);
        look.setRange(lookRange());
    }

    /**
     * Violet only looks at players within the look range. When the last player leaves that radius she keeps
     * looking at the spot where that player was last seen inside it.
     */
    private void tickVioletLook() {
        double range = lookRange();
        double rangeSq = range * range;
        lookTicks++;
        for (NPC npc : CitizensAPI.getNPCRegistry()) {
            if (!isViolet(npc) || !npc.isSpawned()) continue;
            Location here = npc.getEntity().getLocation();
            Player nearest = null;
            double best = rangeSq;
            for (Player pl : here.getWorld().getPlayers()) {
                if (pl.getGameMode() == org.bukkit.GameMode.SPECTATOR) continue;
                double d = pl.getLocation().distanceSquared(here);
                if (d <= best) {
                    best = d;
                    nearest = pl;
                }
            }
            int id = npc.getId();
            if (nearest != null) {
                // Citizens' own look-close handles the turning while someone is near; just remember the spot
                lastSeen.put(id, nearest.getEyeLocation());
                wasNear.put(id, true);
            } else {
                Location seen = lastSeen.get(id);
                boolean justLeft = wasNear.getOrDefault(id, false);
                wasNear.put(id, false);
                if (seen != null && seen.getWorld() != null && seen.getWorld().equals(here.getWorld())
                        && (justLeft || lookTicks % 8 == 0)) {
                    npc.faceLocation(seen);
                }
            }
        }
    }

    private void createTownNpc(Player p, String name, String skin) {
        NPC npc = CitizensAPI.getNPCRegistry().createNPC(EntityType.PLAYER,
                ChatColor.translateAlternateColorCodes('&', name));
        npc.data().setPersistent("rsnpc-kind", "town");
        npc.getOrAddTrait(LookClose.class).lookClose(false);
        npc.getOrAddTrait(SkinTrait.class).setSkinName(skin);
        npc.setProtected(true);
        npc.data().setPersistent(NPC.Metadata.COLLIDABLE, false);
        Location at = centered(p);
        npc.spawn(at);
        faceLater(npc, at);
        settings.put(npc.getId(), new Settings());
        save();
        msg(p, "Created town NPC " + name + ". Use /editnpc " + name + " to edit it.", NamedTextColor.GREEN);
    }

    /** Removes the closest Violet or town NPC within 5 blocks. */
    public boolean removeNearest(Player p) {
        NPC best = null;
        double bestD = 25;
        for (NPC npc : CitizensAPI.getNPCRegistry()) {
            Object kind = npc.data().get("rsnpc-kind");
            if (kind == null || !npc.isSpawned()) continue;
            if (!npc.getEntity().getWorld().equals(p.getWorld())) continue;
            double d = npc.getEntity().getLocation().distanceSquared(p.getLocation());
            if (d < bestD) {
                bestD = d;
                best = npc;
            }
        }
        if (best == null) return false;
        settings.remove(best.getId());
        runners.remove(best.getId());
        best.destroy();
        save();
        return true;
    }

    public NPC findTown(String name) {
        for (NPC npc : CitizensAPI.getNPCRegistry()) {
            if (!"town".equals(npc.data().get("rsnpc-kind"))) continue;
            if (npc.getName().equalsIgnoreCase(name)
                    || ChatColor.stripColor(npc.getName()).equalsIgnoreCase(name)) return npc;
        }
        return null;
    }

    public List<String> townNames() {
        List<String> names = new ArrayList<>();
        for (NPC npc : CitizensAPI.getNPCRegistry()) {
            if ("town".equals(npc.data().get("rsnpc-kind"))) names.add(ChatColor.stripColor(npc.getName()));
        }
        return names;
    }

    // ---------------------------------------------------------------- applying settings

    @EventHandler
    public void onSpawn(NPCSpawnEvent e) {
        NPC npc = e.getNPC();
        if (isViolet(npc)) Bukkit.getScheduler().runTaskLater(plugin, () -> applyViolet(npc), 5L);
        if (!settings.containsKey(npc.getId())) return;
        Bukkit.getScheduler().runTaskLater(plugin, () -> apply(npc), 5L);
    }

    private ItemStack copy(ItemStack it) {
        return it == null ? null : it.clone();
    }

    public void apply(NPC npc) {
        Settings s = settings.get(npc.getId());
        if (s == null || !npc.isSpawned()) return;
        npc.getOrAddTrait(LookClose.class).lookClose(false);
        Equipment eq = npc.getOrAddTrait(Equipment.class);
        eq.set(Equipment.EquipmentSlot.HELMET, copy(s.armor[0]));
        eq.set(Equipment.EquipmentSlot.CHESTPLATE, copy(s.armor[1]));
        eq.set(Equipment.EquipmentSlot.LEGGINGS, copy(s.armor[2]));
        eq.set(Equipment.EquipmentSlot.BOOTS, copy(s.armor[3]));
        eq.set(Equipment.EquipmentSlot.HAND, copy(s.main));
        eq.set(Equipment.EquipmentSlot.OFF_HAND, copy(s.off));
        applySit(npc, s);
        restartRunner(npc.getId());
    }

    private void applySit(NPC npc, Settings s) {
        SitTrait sit = npc.getOrAddTrait(SitTrait.class);
        if (s.sit) {
            if (!sit.isSitting()) {
                sit.setSitting(seatLocation(npc.getEntity().getLocation()));
            }
        } else if (sit.isSitting()) {
            sit.setSitting(null);
        }
    }

    /** Finds the surface the NPC stands on and returns a seat at the middle of that block. */
    private Location seatLocation(Location loc) {
        Block here = loc.getBlock();
        Block support = here.isPassable() ? here.getRelative(BlockFace.DOWN) : here;
        double top = surfaceY(support);
        return new Location(loc.getWorld(), support.getX() + 0.5, top, support.getZ() + 0.5, loc.getYaw(), 0f);
    }

    private double surfaceY(Block b) {
        BlockData data = b.getBlockData();
        double y = b.getY();
        if (data instanceof Stairs st) {
            // stairs are treated like slabs so the NPC does not clip into them
            return st.getHalf() == Bisected.Half.TOP ? y + 1.0 : y + 0.5;
        }
        if (data instanceof Slab slab) {
            return slab.getType() == Slab.Type.BOTTOM ? y + 0.5 : y + 1.0;
        }
        if (b.getBoundingBox().getHeight() > 0) return b.getBoundingBox().getMaxY();
        return y + 1.0;
    }

    // ---------------------------------------------------------------- path walking

    private double speedFor(SpeedMode m) {
        return switch (m) {
            case NONE -> 1.0;
            case SLOW -> 1.0 / 1.6;
            case SPRINT -> 1.3;
            case FASTEST -> 1.3 * 1.5;
        };
    }

    private void restartRunner(int id) {
        runners.remove(id);
        NPC npc = CitizensAPI.getNPCRegistry().getById(id);
        if (npc != null && npc.isSpawned()) npc.getNavigator().cancelNavigation();
        Settings s = settings.get(id);
        if (s == null || s.sit || !s.hasPath()) return;
        runners.put(id, new Runner());
    }

    private void tickRunners() {
        long now = System.currentTimeMillis();
        for (Map.Entry<Integer, Runner> en : new ArrayList<>(runners.entrySet())) {
            NPC npc = CitizensAPI.getNPCRegistry().getById(en.getKey());
            Settings s = settings.get(en.getKey());
            Runner r = en.getValue();
            if (npc == null || s == null || !npc.isSpawned() || s.sit || !s.hasPath()) continue;
            if (r.waitUntil > now) continue;

            List<Location> route = s.route();
            if (r.index < 0 || r.index >= route.size()) r.index = Math.min(1, route.size() - 1);
            Location target = route.get(r.index);
            Location cur = npc.getEntity().getLocation();
            Navigator nav = npc.getNavigator();

            if (cur.getWorld() == null || !cur.getWorld().equals(target.getWorld())) {
                npc.teleport(target, PlayerTeleportEvent.TeleportCause.PLUGIN);
                continue;
            }
            if (cur.distanceSquared(target) <= 2.25) {
                nav.cancelNavigation();
                setSprint(npc, false);
                int last = r.forward ? route.size() - 1 : 0;
                // look the way the point was set up, whether it is an end or a side point
                r.faceLoc = target;
                face(npc, target);
                if (r.index == last) {
                    // reached an end: rest, then walk the same route back
                    r.forward = !r.forward;
                    r.index = r.forward ? Math.min(1, route.size() - 1) : Math.max(route.size() - 2, 0);
                    r.waitUntil = now + s.restSeconds * 1000L;
                } else {
                    r.index += r.forward ? 1 : -1;
                    // short pause so the look direction of side points is visible
                    r.waitUntil = now + (long) (plugin.getConfig().getDouble("side-point-pause-seconds", 2.0) * 1000L);
                }
                continue;
            }
            if (!nav.isNavigating()) {
                NavigatorParameters params = nav.getDefaultParameters();
                params.baseSpeed((float) speedFor(s.speed));
                params.range(300f);
                nav.setTarget(target);
            }
            setSprint(npc, s.speed == SpeedMode.SPRINT || s.speed == SpeedMode.FASTEST);
        }
    }

    private void setSprint(NPC npc, boolean on) {
        if (npc.getEntity() instanceof Player pl) pl.setSprinting(on);
    }

    /**
     * Fishing rod: the NPC casts and keeps the line out for a minute, then pulls it in and throws it again a
     * second later, so it is always fishing. Any other item: used twice, one second apart, every minute.
     */
    private void tickUseItem() {
        long now = System.currentTimeMillis();
        for (Map.Entry<Integer, Settings> en : settings.entrySet()) {
            int id = en.getKey();
            Settings s = en.getValue();
            if (!s.useItem) {
                stopUse(id);
                continue;
            }
            NPC npc = CitizensAPI.getNPCRegistry().getById(id);
            if (npc == null || !npc.isSpawned() || !(npc.getEntity() instanceof Player pl)) continue;
            UseState st = useStates.computeIfAbsent(id, k -> new UseState());
            boolean rod = s.main != null && s.main.getType() == Material.FISHING_ROD;
            if (rod) {
                tickFishing(pl, st, now);
                continue;
            }
            if (st.hook != null) {
                st.hook.remove();
                st.hook = null;
            }
            if (st.secondAt > 0) {
                if (now >= st.secondAt) {
                    pl.swingMainHand();
                    st.secondAt = 0;
                }
            } else if (now >= st.nextCycle) {
                pl.swingMainHand();
                st.secondAt = now + 1000L;
                st.nextCycle = now + 60_000L;
            }
        }
    }

    private void tickFishing(Player pl, UseState st, long now) {
        boolean out = st.hook != null && st.hook.isValid();
        if (st.secondAt > 0) { // the line was pulled in, waiting to throw it again
            if (now >= st.secondAt) {
                cast(pl, st, now);
                st.secondAt = 0;
            }
            return;
        }
        if (!out) { // nothing in the water yet, or the hook was lost
            if (now - st.lastCast >= 5000L) cast(pl, st, now);
            return;
        }
        if (now >= st.nextCycle) { // a minute passed: pull in, throw again a second later
            pl.swingMainHand();
            st.hook.remove();
            st.hook = null;
            st.secondAt = now + 1000L;
        }
    }

    private void cast(Player pl, UseState st, long now) {
        pl.swingMainHand();
        st.hook = pl.launchProjectile(FishHook.class);
        st.lastCast = now;
        st.nextCycle = now + 60_000L;
    }

    private void stopUse(int id) {
        UseState st = useStates.remove(id);
        if (st != null && st.hook != null) st.hook.remove();
    }

    public void shutdown() {
        for (Integer id : new ArrayList<>(useStates.keySet())) stopUse(id);
    }

    // ---------------------------------------------------------------- chat prompts

    private static void msg(Player p, String s, NamedTextColor c) {
        p.sendMessage(Gui.text(s, c));
    }

    private void setPrompt(Player p, Prompt prompt, long timeoutTicks, Runnable onTimeout) {
        clearPrompt(p.getUniqueId());
        prompt.timeout = Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (prompts.get(p.getUniqueId()) == prompt) {
                prompts.remove(p.getUniqueId());
                onTimeout.run();
            }
        }, timeoutTicks);
        prompts.put(p.getUniqueId(), prompt);
    }

    private void clearPrompt(UUID id) {
        Prompt old = prompts.remove(id);
        if (old != null && old.timeout != null) old.timeout.cancel();
    }

    public void startCreate(Player p) {
        Prompt pr = new Prompt();
        pr.type = PromptType.CREATE_NAME;
        setPrompt(p, pr, 1200L, () -> msg(p, "Town NPC creation timed out.", NamedTextColor.RED));
        msg(p, "Type the NPC's name in chat (you can use & colour codes).", NamedTextColor.GREEN);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncChatEvent e) {
        Player p = e.getPlayer();
        Prompt pr = prompts.get(p.getUniqueId());
        if (pr == null) return;
        if (pr.type != PromptType.CREATE_NAME && pr.type != PromptType.CREATE_SKIN) return;
        e.setCancelled(true);
        String text = PlainTextComponentSerializer.plainText().serialize(e.message()).trim();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (prompts.get(p.getUniqueId()) != pr || text.isEmpty()) return;
            if (pr.type == PromptType.CREATE_NAME) {
                pr.name = text;
                pr.type = PromptType.CREATE_SKIN;
                msg(p, "Now type the player name to use as the skin.", NamedTextColor.GREEN);
            } else {
                clearPrompt(p.getUniqueId());
                createTownNpc(p, pr.name, text);
            }
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        clearPrompt(e.getPlayer().getUniqueId());
    }

    // ---- /setresttime and path commands

    public boolean handleRestTime(Player p, String[] args) {
        Prompt pr = prompts.get(p.getUniqueId());
        if (pr == null || pr.type != PromptType.REST) {
            msg(p, "Click the clock in the path menu first.", NamedTextColor.RED);
            return true;
        }
        if (args.length < 1) {
            msg(p, "Usage: /setresttime <seconds>", NamedTextColor.RED);
            return true;
        }
        int sec;
        try {
            sec = Integer.parseInt(args[0]);
        } catch (NumberFormatException ex) {
            msg(p, "That is not a whole number of seconds.", NamedTextColor.RED);
            return true;
        }
        if (sec < 0) sec = 0;
        Settings s = settings.get(pr.npcId);
        clearPrompt(p.getUniqueId());
        if (s != null) {
            s.restSeconds = sec;
            save();
        }
        msg(p, "Rest time set to " + sec + " seconds.", NamedTextColor.GREEN);
        open(p, pr.npcId, Gui.Page.PATH);
        return true;
    }

    public boolean handlePathPoint(Player p, String which) {
        Prompt pr = prompts.get(p.getUniqueId());
        if (pr == null || pr.type != PromptType.PATH) {
            msg(p, "Click the path block in the path menu first.", NamedTextColor.RED);
            return true;
        }
        Location here = new Location(p.getWorld(), p.getLocation().getBlockX() + 0.5, p.getLocation().getY(),
                p.getLocation().getBlockZ() + 0.5, p.getLocation().getYaw(), p.getLocation().getPitch());
        switch (which) {
            case "start" -> {
                pr.start = here;
                msg(p, "Start point set.", NamedTextColor.GREEN);
            }
            case "side" -> {
                pr.sides.add(here);
                msg(p, "Side point " + pr.sides.size() + " added.", NamedTextColor.GREEN);
            }
            case "end" -> {
                pr.end = here;
                msg(p, "End point set.", NamedTextColor.GREEN);
            }
            default -> {
                if (pr.start == null || pr.end == null) {
                    msg(p, "You need both a /startpoint and an /endpoint first.", NamedTextColor.RED);
                    return true;
                }
                Settings s = settings.get(pr.npcId);
                clearPrompt(p.getUniqueId());
                if (s == null) return true;
                s.start = pr.start;
                s.end = pr.end;
                s.sides = new ArrayList<>(pr.sides);
                save();
                NPC npc = CitizensAPI.getNPCRegistry().getById(pr.npcId);
                if (npc != null && npc.isSpawned()) {
                    npc.teleport(s.start, PlayerTeleportEvent.TeleportCause.PLUGIN);
                    apply(npc);
                }
                msg(p, "Path saved.", NamedTextColor.GREEN);
                open(p, pr.npcId, Gui.Page.PATH);
            }
        }
        return true;
    }

    // ---------------------------------------------------------------- edit gui

    public void open(Player p, int npcId, Gui.Page page) {
        Settings s = settings.get(npcId);
        if (s == null) return;
        Gui.EditHolder holder = new Gui.EditHolder(npcId, page);
        NPC npc = CitizensAPI.getNPCRegistry().getById(npcId);
        String name = npc == null ? "NPC" : ChatColor.stripColor(npc.getName());
        Inventory inv = Bukkit.createInventory(holder, 27, Component.text("Edit " + name + " - " + page.name().toLowerCase()));
        holder.setInventory(inv);
        decorate(inv, holder, s, true);
        p.openInventory(inv);
    }

    private Component state(boolean on) {
        return on ? Gui.text("Enabled", NamedTextColor.GREEN) : Gui.text("Disabled", NamedTextColor.RED);
    }

    private ItemStack filler() {
        return Gui.item(Material.GRAY_STAINED_GLASS_PANE, Component.text(" "), false);
    }

    private void common(Inventory inv) {
        inv.setItem(8, Gui.item(Material.GREEN_CONCRETE, Gui.text("Save", NamedTextColor.GREEN), false));
        inv.setItem(26, Gui.item(Material.BARRIER, Gui.text("Close", NamedTextColor.RED), false));
    }

    private void decorate(Inventory inv, Gui.EditHolder h, Settings s, boolean initial) {
        switch (h.page) {
            case MAIN -> {
                common(inv);
                inv.setItem(10, Gui.item(Material.OAK_STAIRS, Gui.text("Sit", NamedTextColor.WHITE), s.sit, state(s.sit)));
                inv.setItem(12, Gui.item(Material.DIAMOND_CHESTPLATE, Gui.text("Armor", NamedTextColor.WHITE), false,
                        Gui.text("Click to edit armor and handhelds", NamedTextColor.GRAY)));
                inv.setItem(14, Gui.item(Material.FISHING_ROD, Gui.text("Use Item", NamedTextColor.WHITE), s.useItem,
                        state(s.useItem)));
                inv.setItem(16, Gui.item(Material.DIRT_PATH, Gui.text("Path", NamedTextColor.WHITE), s.hasPath(),
                        Gui.text("Click to edit the walking path", NamedTextColor.GRAY)));
            }
            case ARMOR -> {
                common(inv);
                inv.setItem(0, Gui.item(Material.IRON_SWORD, Gui.text("Handhelds", NamedTextColor.WHITE), false));
                inv.setItem(18, Gui.item(Material.OAK_DOOR, Gui.text("Back", NamedTextColor.WHITE), false));
                for (int i = 9; i <= 17; i++) inv.setItem(i, filler());
                for (int i = 0; i < 4; i++) inv.setItem(ARMOR_SLOTS[i], initial ? copy(s.armor[i]) : inv.getItem(ARMOR_SLOTS[i]));
            }
            case HANDS -> {
                common(inv);
                inv.setItem(0, Gui.item(Material.IRON_SWORD, Gui.text("Handhelds", NamedTextColor.WHITE), false));
                inv.setItem(18, Gui.item(Material.OAK_DOOR, Gui.text("Back", NamedTextColor.WHITE), false));
                inv.setItem(20, Gui.item(Material.DIAMOND_SWORD, Gui.text("Main Hand", NamedTextColor.WHITE), false));
                inv.setItem(24, Gui.item(Material.SHIELD, Gui.text("Off Hand", NamedTextColor.WHITE), false));
                for (int i = 9; i <= 17; i++) inv.setItem(i, filler());
                inv.setItem(HAND_SLOTS[0], initial ? copy(s.main) : inv.getItem(HAND_SLOTS[0]));
                inv.setItem(HAND_SLOTS[1], initial ? copy(s.off) : inv.getItem(HAND_SLOTS[1]));
            }
            case PATH -> {
                common(inv);
                inv.setItem(9, Gui.item(Material.DIRT_PATH, Gui.text("Set Path", NamedTextColor.WHITE), s.hasPath(),
                        Gui.text(s.hasPath() ? "Path set (" + s.route().size() + " points)" : "No path yet", NamedTextColor.GRAY)));
                inv.setItem(11, Gui.item(Material.LEATHER_BOOTS, Gui.text("Slow", NamedTextColor.WHITE),
                        s.speed == SpeedMode.SLOW, state(s.speed == SpeedMode.SLOW)));
                inv.setItem(12, Gui.item(Material.IRON_BOOTS, Gui.text("Sprint", NamedTextColor.WHITE),
                        s.speed == SpeedMode.SPRINT, state(s.speed == SpeedMode.SPRINT)));
                inv.setItem(13, Gui.item(Material.DIAMOND_BOOTS, Gui.text("Fastest", NamedTextColor.WHITE),
                        s.speed == SpeedMode.FASTEST, state(s.speed == SpeedMode.FASTEST)));
                if (s.restSeconds > 0) {
                    inv.setItem(15, Gui.item(Material.CLOCK, Gui.text("Rest Time", NamedTextColor.WHITE), true,
                            Gui.text("Waits " + s.restSeconds + " seconds", NamedTextColor.GRAY)));
                } else {
                    inv.setItem(15, Gui.item(Material.CLOCK, Gui.text("Rest Time", NamedTextColor.WHITE), false));
                }
            }
        }
    }

    private boolean isEditSlot(Gui.Page page, int slot) {
        int[] slots = page == Gui.Page.ARMOR ? ARMOR_SLOTS : page == Gui.Page.HANDS ? HAND_SLOTS : new int[0];
        for (int s : slots) if (s == slot) return true;
        return false;
    }

    /** Copies the items in the editable slots into the NPC's settings and equips them. */
    private void readBack(Gui.EditHolder h, Inventory inv) {
        Settings s = settings.get(h.npcId);
        if (s == null) return;
        if (h.page == Gui.Page.ARMOR) {
            for (int i = 0; i < 4; i++) s.armor[i] = copy(inv.getItem(ARMOR_SLOTS[i]));
        } else if (h.page == Gui.Page.HANDS) {
            s.main = copy(inv.getItem(HAND_SLOTS[0]));
            s.off = copy(inv.getItem(HAND_SLOTS[1]));
        } else {
            return;
        }
        NPC npc = CitizensAPI.getNPCRegistry().getById(h.npcId);
        if (npc != null) apply(npc);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        Inventory top = e.getView().getTopInventory();
        if (!(top.getHolder() instanceof Gui.EditHolder h)) return;
        if (!(e.getWhoClicked() instanceof Player p)) return;
        int raw = e.getRawSlot();
        if (raw < 0) return;
        boolean editPage = h.page == Gui.Page.ARMOR || h.page == Gui.Page.HANDS;
        ClickType click = e.getClick();
        if (raw >= top.getSize()) {
            if (!editPage || click.isShiftClick() || click == ClickType.DOUBLE_CLICK) e.setCancelled(true);
            return;
        }
        if (editPage && isEditSlot(h.page, raw)) {
            if (click.isShiftClick() || click == ClickType.DOUBLE_CLICK) {
                e.setCancelled(true);
                return;
            }
            Bukkit.getScheduler().runTask(plugin, () -> readBack(h, top));
            return;
        }
        e.setCancelled(true);
        button(p, h, top, raw);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        Inventory top = e.getView().getTopInventory();
        if (!(top.getHolder() instanceof Gui.EditHolder h)) return;
        boolean editPage = h.page == Gui.Page.ARMOR || h.page == Gui.Page.HANDS;
        for (int raw : e.getRawSlots()) {
            if (raw < top.getSize() && !(editPage && isEditSlot(h.page, raw))) {
                e.setCancelled(true);
                return;
            }
        }
        if (editPage) Bukkit.getScheduler().runTask(plugin, () -> readBack(h, top));
    }

    @EventHandler
    public void onClose(InventoryCloseEvent e) {
        Inventory top = e.getView().getTopInventory();
        if (top.getHolder() instanceof Gui.EditHolder h) {
            readBack(h, top);
            save();
        }
    }

    private void button(Player p, Gui.EditHolder h, Inventory inv, int slot) {
        Settings s = settings.get(h.npcId);
        NPC npc = CitizensAPI.getNPCRegistry().getById(h.npcId);
        if (s == null || npc == null) {
            p.closeInventory();
            return;
        }
        if (slot == 26) {
            p.closeInventory();
            return;
        }
        if (slot == 8) {
            readBack(h, inv);
            save();
            if (h.page == Gui.Page.MAIN) p.closeInventory();
            else open(p, h.npcId, Gui.Page.MAIN);
            return;
        }
        switch (h.page) {
            case MAIN -> {
                switch (slot) {
                    case 10 -> {
                        s.sit = !s.sit;
                        apply(npc);
                        decorate(inv, h, s, false);
                    }
                    case 12 -> open(p, h.npcId, Gui.Page.ARMOR);
                    case 14 -> {
                        s.useItem = !s.useItem;
                        decorate(inv, h, s, false);
                    }
                    case 16 -> open(p, h.npcId, Gui.Page.PATH);
                    default -> {
                    }
                }
            }
            case ARMOR -> {
                if (slot == 0) open(p, h.npcId, Gui.Page.HANDS);
                // slot 18 (back) does nothing: this is already the first page
            }
            case HANDS -> {
                if (slot == 18) open(p, h.npcId, Gui.Page.ARMOR);
                // slot 0 (sword) does nothing: this is already the handhelds page
            }
            case PATH -> {
                switch (slot) {
                    case 9 -> startPathPrompt(p, h.npcId);
                    case 11 -> toggleSpeed(s, SpeedMode.SLOW, npc, inv, h);
                    case 12 -> toggleSpeed(s, SpeedMode.SPRINT, npc, inv, h);
                    case 13 -> toggleSpeed(s, SpeedMode.FASTEST, npc, inv, h);
                    case 15 -> startRestPrompt(p, h.npcId);
                    default -> {
                    }
                }
            }
        }
    }

    private void toggleSpeed(Settings s, SpeedMode mode, NPC npc, Inventory inv, Gui.EditHolder h) {
        s.speed = (s.speed == mode) ? SpeedMode.NONE : mode;
        npc.getNavigator().cancelNavigation();
        decorate(inv, h, s, false);
    }

    private void startRestPrompt(Player p, int npcId) {
        p.closeInventory();
        Prompt pr = new Prompt();
        pr.type = PromptType.REST;
        pr.npcId = npcId;
        setPrompt(p, pr, 1800L, () -> {
            msg(p, "Rest time setup timed out.", NamedTextColor.RED);
            open(p, npcId, Gui.Page.PATH);
        });
        msg(p, "do /setresttime <seconds> to set the amount of time the npc waits until it moves on", NamedTextColor.GREEN);
    }

    private void startPathPrompt(Player p, int npcId) {
        p.closeInventory();
        Prompt pr = new Prompt();
        pr.type = PromptType.PATH;
        pr.npcId = npcId;
        setPrompt(p, pr, 3600L, () -> {
            msg(p, "Path setup timed out.", NamedTextColor.RED);
            open(p, npcId, Gui.Page.PATH);
        });
        msg(p, "do /startpoint to set the starting place, do /sidepoint to set a point inside the path, "
                + "do /endpoint to set the place where the route ends, do /pathconfirrm to save it", NamedTextColor.GREEN);
    }
}
