package dev.rsnpc;

import org.bukkit.plugin.java.JavaPlugin;

public class RsNpcPlugin extends JavaPlugin {
    private Economy economy;
    private ShopManager shop;
    private TownNpcManager towns;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        economy = new Economy(this);
        shop = new ShopManager(this);
        towns = new TownNpcManager(this);
        getServer().getPluginManager().registerEvents(shop, this);
        getServer().getPluginManager().registerEvents(towns, this);
        Commands commands = new Commands(this);
        for (String name : new String[]{"rs", "rsnpc", "spawntownnpc", "editnpc", "setresttime",
                "startpoint", "sidepoint", "endpoint", "pathconfirrm"}) {
            if (getCommand(name) != null) {
                getCommand(name).setExecutor(commands);
                getCommand(name).setTabCompleter(commands);
            }
        }
        shop.start();
        towns.start();
        if (!economy.available()) {
            getLogger().warning("Coins plugin not found: shop sales will be refused until it is installed.");
        }
    }

    @Override
    public void onDisable() {
        if (shop != null) shop.save();
        if (towns != null) {
            towns.shutdown();
            towns.save();
        }
    }

    public Economy economy() {
        return economy;
    }

    public ShopManager shop() {
        return shop;
    }

    public TownNpcManager towns() {
        return towns;
    }
}
