package dev.rsnpc;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.util.UUID;

/** Pays players through the Coins plugin using reflection, so no compile-time dependency is needed. */
public class Economy {
    private final RsNpcPlugin plugin;

    public Economy(RsNpcPlugin plugin) {
        this.plugin = plugin;
    }

    private Plugin coins() {
        Plugin p = Bukkit.getPluginManager().getPlugin("Coins");
        return (p != null && p.isEnabled()) ? p : null;
    }

    public boolean available() {
        return coins() != null;
    }

    public boolean deposit(UUID id, double amount) {
        Plugin coins = coins();
        if (coins == null) return false;
        try {
            Object balances = coins.getClass().getMethod("getBalances").invoke(coins);
            balances.getClass().getMethod("deposit", UUID.class, double.class).invoke(balances, id, amount);
            return true;
        } catch (ReflectiveOperationException e) {
            plugin.getLogger().warning("Could not pay through Coins: " + e);
            return false;
        }
    }
}
