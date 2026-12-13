package dev.rsnpc;

import net.citizensnpcs.api.npc.NPC;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class Commands implements CommandExecutor, TabCompleter {
    private static final String ADMIN = "rsnpc.admin";
    private final RsNpcPlugin plugin;

    public Commands(RsNpcPlugin plugin) {
        this.plugin = plugin;
    }

    private static void say(CommandSender s, String text, NamedTextColor c) {
        s.sendMessage(Gui.text(text, c));
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        switch (cmd.getName().toLowerCase(Locale.ROOT)) {
            case "rs":
                return rs(sender, args);
            case "rsnpc":
                return rsnpc(sender, args);
            default:
                break;
        }
        if (!(sender instanceof Player p)) {
            say(sender, "Only players can use this command.", NamedTextColor.RED);
            return true;
        }
        if (!p.hasPermission(ADMIN)) {
            say(p, "You don't have permission.", NamedTextColor.RED);
            return true;
        }
        switch (cmd.getName().toLowerCase(Locale.ROOT)) {
            case "spawntownnpc":
                plugin.towns().startCreate(p);
                return true;
            case "editnpc": {
                if (args.length == 0) {
                    say(p, "Usage: /editnpc <npc name>", NamedTextColor.RED);
                    return true;
                }
                NPC npc = plugin.towns().findTown(String.join(" ", args));
                if (npc == null) {
                    say(p, "No town NPC with that name.", NamedTextColor.RED);
                    return true;
                }
                plugin.towns().open(p, npc.getId(), Gui.Page.MAIN);
                return true;
            }
            case "setresttime":
                return plugin.towns().handleRestTime(p, args);
            case "startpoint":
                return plugin.towns().handlePathPoint(p, "start");
            case "sidepoint":
                return plugin.towns().handlePathPoint(p, "side");
            case "endpoint":
                return plugin.towns().handlePathPoint(p, "end");
            case "pathconfirrm":
                return plugin.towns().handlePathPoint(p, "confirm");
            default:
                return false;
        }
    }

    private boolean rs(CommandSender sender, String[] args) {
        if (args.length == 0) {
            if (sender instanceof Player p) plugin.shop().open(p, false);
            else say(sender, "Only players can open the shop.", NamedTextColor.RED);
            return true;
        }
        if (!sender.hasPermission(ADMIN)) {
            say(sender, "You don't have permission.", NamedTextColor.RED);
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "setitem": {
                if (args.length < 3) {
                    say(sender, "Usage: /rs setitem <item> <amount you get for selling 1>", NamedTextColor.RED);
                    return true;
                }
                Material m = Material.matchMaterial(args[1]);
                if (m == null || !m.isItem() || m.isAir()) {
                    say(sender, "Unknown item: " + args[1], NamedTextColor.RED);
                    return true;
                }
                double price;
                try {
                    price = Double.parseDouble(args[2]);
                } catch (NumberFormatException e) {
                    say(sender, "That is not a number: " + args[2], NamedTextColor.RED);
                    return true;
                }
                if (!(price > 0) || Double.isInfinite(price)) {
                    say(sender, "The price must be above 0.", NamedTextColor.RED);
                    return true;
                }
                plugin.shop().setItem(m, price);
                say(sender, ShopManager.pretty(m) + " can now be sold for " + ShopManager.fmt(price) + " coins each.",
                        NamedTextColor.GREEN);
                return true;
            }
            case "removeitem": {
                if (args.length < 2) {
                    say(sender, "Usage: /rs removeitem <item>", NamedTextColor.RED);
                    return true;
                }
                Material m = Material.matchMaterial(args[1]);
                if (m == null || !plugin.shop().removeItem(m)) {
                    say(sender, "That item is not in the shop pool.", NamedTextColor.RED);
                    return true;
                }
                say(sender, ShopManager.pretty(m) + " removed from the shop.", NamedTextColor.GREEN);
                return true;
            }
            case "rotate":
                plugin.shop().rotate();
                say(sender, "Rotation Shop rotated. The next natural rotation still happens at 12 am / 12 pm.",
                        NamedTextColor.GREEN);
                return true;
            default:
                say(sender, "Usage: /rs [setitem <item> <price>|removeitem <item>|rotate]", NamedTextColor.RED);
                return true;
        }
    }

    private boolean rsnpc(CommandSender sender, String[] args) {
        if (!(sender instanceof Player p)) {
            say(sender, "Only players can use this command.", NamedTextColor.RED);
            return true;
        }
        if (!p.hasPermission(ADMIN)) {
            say(p, "You don't have permission.", NamedTextColor.RED);
            return true;
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("spawn")) {
            plugin.towns().spawnViolet(p);
            say(p, "Shop NPC spawned.", NamedTextColor.GREEN);
            return true;
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("remove")) {
            say(p, plugin.towns().removeNearest(p) ? "NPC removed." : "No Violet or town NPC within 5 blocks.",
                    NamedTextColor.GREEN);
            return true;
        }
        say(p, "Usage: /rsnpc <spawn|remove>", NamedTextColor.RED);
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String label, String[] args) {
        List<String> out = new ArrayList<>();
        String name = cmd.getName().toLowerCase(Locale.ROOT);
        if (name.equals("rs") && sender.hasPermission(ADMIN)) {
            if (args.length == 1) {
                for (String s : new String[]{"setitem", "removeitem", "rotate"}) add(out, s, args[0]);
            } else if (args.length == 2 && args[0].equalsIgnoreCase("setitem")) {
                String prefix = args[1].toLowerCase(Locale.ROOT);
                for (Material m : Material.values()) {
                    if (!m.isItem() || m.isAir() || m.isLegacy()) continue;
                    String key = m.getKey().getKey();
                    if (key.startsWith(prefix)) out.add(key);
                    if (out.size() >= 50) break;
                }
            } else if (args.length == 2 && args[0].equalsIgnoreCase("removeitem")) {
                for (Material m : plugin.shop().pool().keySet()) add(out, m.getKey().getKey(), args[1]);
            }
        } else if (name.equals("rsnpc") && args.length == 1) {
            add(out, "spawn", args[0]);
            add(out, "remove", args[0]);
        } else if (name.equals("editnpc") && args.length >= 1 && sender.hasPermission(ADMIN)) {
            String typed = String.join(" ", args);
            for (String n : plugin.towns().townNames()) add(out, n, typed);
        }
        return out;
    }

    private static void add(List<String> out, String option, String typed) {
        if (option.toLowerCase(Locale.ROOT).startsWith(typed.toLowerCase(Locale.ROOT))) out.add(option);
    }
}
