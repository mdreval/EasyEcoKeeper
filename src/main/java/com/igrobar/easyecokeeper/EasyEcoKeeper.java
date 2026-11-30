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
 * Дополнение к EasyEco 1.6.2 / Add-on for EasyEco 1.6.2.
 *
 * 1. Чинит сброс баланса до стартового после рестарта: EasyEco при входе загружает из базы только
 *    группу "default", а балансы карт (virus_group, survival_group, ...) — нет. Плагин догружает их.
 * 2. При выключении сервера сразу сохраняет все несохранённые балансы.
 * 3. Переводы через Vault зачисляет на карту отправителя.
 * 4. Даёт администратору команды: вайп карты, изменение баланса игрока на карте, стартовый баланс.
 * Тексты — на английском или русском (config.yml: language, файлы lang/*.yml).
 */
public final class EasyEcoKeeper extends JavaPlugin {
    private static final DateTimeFormatter LOG_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private BalanceService service;
    private Messages messages;
    private final Map<String, Double> startingOverrides = new HashMap<>();

    @Override
    public void onEnable() {
        this.saveDefaultConfig();
        this.loadMessages();
        this.loadStartingOverrides();

        Plugin plugin = this.getServer().getPluginManager().getPlugin("EasyEco");
        if (!(plugin instanceof Main easyEco) || !plugin.isEnabled() || easyEco.getStorageManager() == null) {
            this.getLogger().severe(this.messages.get("log-easyeco-missing"));
            this.getServer().getPluginManager().disablePlugin(this);
            return;
        }
        String easyEcoVersion = plugin.getDescription().getVersion();
        if (!easyEcoVersion.startsWith("1.6")) {
            this.getLogger().warning(this.messages.get("log-easyeco-version", "%version%", easyEcoVersion));
        }
        this.service = new BalanceService(this, easyEco);
        if (!this.service.isWorldEconomyEnabled()) {
            this.getLogger().warning(this.messages.get("log-world-economy-off"));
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
        this.getLogger().info(this.messages.get("log-enabled", "%version%", this.getDescription().getVersion(),
                "%maps%", String.join(", ", this.service.groups())));
    }

    @Override
    public void onDisable() {
        if (this.service == null) {
            return;
        }
        // EasyEcoKeeper зависит от EasyEco, поэтому выключается раньше него — EasyEco ещё работает.
        try {
            this.service.flush();
            this.getLogger().info(this.messages().get("log-saved-on-shutdown"));
        } catch (Throwable throwable) {
            this.getLogger().log(Level.SEVERE, this.messages().get("log-save-failed-on-shutdown"), throwable);
        }
    }

    BalanceService service() {
        return this.service;
    }

    // ------------------------------------------------------------------ тексты / texts

    Messages messages() {
        if (this.messages == null) {
            this.messages = Messages.fallback();
        }
        return this.messages;
    }

    void loadMessages() {
        // В старом config.yml (до появления выбора языка) ключа language нет — тогда плагин был только на русском,
        // поэтому для такого конфига оставляем русский. Новый config.yml создаётся с language: en.
        // An old config.yml (before language selection) has no language key; the plugin was Russian-only then,
        // so such a config keeps Russian. A new config.yml is created with language: en.
        String language = this.getConfig().isSet("language") ? this.getConfig().getString("language") : "ru";
        this.messages = Messages.load(this, language);
    }

    // ------------------------------------------------------------------ переводы на карту отправителя

    boolean routeTransfers() {
        return this.getConfig().getBoolean("route-transfers-to-sender-map", true);
    }

    long transferWindowMillis() {
        return Math.max(100L, this.getConfig().getLong("transfer-match-window-ms", 2000L));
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
        this.loadMessages();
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
            this.getLogger().warning(this.messages().get("log-audit-write-failed", "%error%", exception.getMessage()));
        }
    }
}
