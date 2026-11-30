package com.igrobar.easyecokeeper;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;
import java.util.logging.Level;
import org.bukkit.command.PluginCommand;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import pl.materiz66.easyeco.Main;

/**
 * Дополнение к EasyEco 1.6.2.
 *
 * 1. Чинит сброс баланса до стартового после рестарта: EasyEco при входе загружает из базы только
 *    группу "default", а балансы карт (virus_group, survival_group, ...) — нет. Плагин догружает их.
 * 2. При выключении сервера сразу сохраняет все несохранённые балансы.
 * 3. Даёт администратору команды: вайп карты (всем поставить сумму), изменение баланса игрока на
 *    конкретной карте, стартовый баланс для новых игроков на карте.
 */
public final class EasyEcoKeeper extends JavaPlugin {
    private static final DateTimeFormatter LOG_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private BalanceService service;
    private final Map<String, Double> startingOverrides = new HashMap<>();

    @Override
    public void onEnable() {
        this.saveDefaultConfig();
        this.loadStartingOverrides();

        Plugin plugin = this.getServer().getPluginManager().getPlugin("EasyEco");
        if (!(plugin instanceof Main easyEco) || !plugin.isEnabled() || easyEco.getStorageManager() == null) {
            this.getLogger().severe("EasyEco не найден или не включён — EasyEcoKeeper отключается.");
            this.getServer().getPluginManager().disablePlugin(this);
            return;
        }
        String easyEcoVersion = plugin.getDescription().getVersion();
        if (!easyEcoVersion.startsWith("1.6")) {
            this.getLogger().warning("EasyEcoKeeper проверен с EasyEco 1.6.2, у вас " + easyEcoVersion
                    + ". Если что-то работает не так — проверьте совместимость. / Tested with EasyEco 1.6.2.");
        }
        this.service = new BalanceService(this, easyEco);
        if (!this.service.isWorldEconomyEnabled()) {
            this.getLogger().warning("В EasyEco выключена world-economy: отдельных балансов по картам нет, "
                    + "загрузка карт не нужна. Команды работают с группой default.");
        }

        this.getServer().getPluginManager().registerEvents(new JoinListener(this), this);
        this.getServer().getPluginManager().registerEvents(new TransferRouter(this), this);
        KeeperCommand command = new KeeperCommand(this);
        PluginCommand pluginCommand = this.getCommand("ecokeeper");
        if (pluginCommand != null) {
            pluginCommand.setExecutor(command);
            pluginCommand.setTabCompleter(command);
        }

        // Если плагин включили на работающем сервере (PlugMan и т.п.) — догружаем тех, кто уже онлайн
        for (Player player : this.getServer().getOnlinePlayers()) {
            this.service.prepareAllGroups(player.getUniqueId());
        }
        this.getLogger().info("EasyEcoKeeper " + this.getDescription().getVersion() + " включён. Карты: "
                + String.join(", ", this.service.groups()));
    }

    @Override
    public void onDisable() {
        if (this.service == null) {
            return;
        }
        // EasyEcoKeeper зависит от EasyEco, поэтому выключается раньше него — EasyEco ещё работает.
        try {
            this.service.flush();
            this.getLogger().info("Все несохранённые балансы EasyEco записаны в базу.");
        } catch (Throwable throwable) {
            this.getLogger().log(Level.SEVERE, "Не удалось сохранить балансы EasyEco при выключении", throwable);
        }
    }

    BalanceService service() {
        return this.service;
    }

    // ------------------------------------------------------------------ переводы на карту отправителя

    boolean routeTransfers() {
        return this.getConfig().getBoolean("route-transfers-to-sender-map", true);
    }

    long transferWindowMillis() {
        return Math.max(100L, this.getConfig().getLong("transfer-match-window-ms", 2000L));
    }

    String transferMessage() {
        return this.getConfig().getString("messages.transfer-moved",
                "&6[Экономика] &7Перевод &e%amount% &7зачислен на карту &f%map% &7— туда, откуда его отправили.");
    }

    /** Красивое название карты для сообщений игрокам (group-names в config.yml), иначе имя группы. */
    String displayName(String group) {
        String name = this.getConfig().getString("group-names." + group);
        return name == null || name.isBlank() ? group : name;
    }

    // ------------------------------------------------------------------ стартовый баланс по картам

    Double startingBalanceOverride(String group) {
        return this.startingOverrides.get(group);
    }

    Map<String, Double> startingOverrides() {
        return this.startingOverrides;
    }

    void loadStartingOverrides() {
        this.startingOverrides.clear();
        ConfigurationSection section = this.getConfig().getConfigurationSection("starting-balance");
        if (section == null) {
            return;
        }
        for (String group : section.getKeys(false)) {
            if (section.isDouble(group) || section.isInt(group) || section.isLong(group)) {
                this.startingOverrides.put(group, section.getDouble(group));
            }
        }
    }

    void setStartingOverride(String group, Double amount) {
        this.getConfig().set("starting-balance." + group, amount);
        this.saveConfig();
        this.loadStartingOverrides();
    }

    void reload() {
        this.reloadConfig();
        this.loadStartingOverrides();
    }

    // ------------------------------------------------------------------ журнал действий админов

    void audit(String line) {
        String entry = "[" + LocalDateTime.now().format(LOG_TIME) + "] " + line;
        this.getLogger().info(line);
        try {
            File file = new File(this.getDataFolder(), "admin-actions.log");
            Files.createDirectories(file.getParentFile().toPath());
            Files.writeString(file.toPath(), entry + System.lineSeparator(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException exception) {
            this.getLogger().warning("Не удалось записать admin-actions.log: " + exception.getMessage());
        }
    }
}
