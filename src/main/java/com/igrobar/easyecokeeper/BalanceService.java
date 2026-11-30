package com.igrobar.easyecokeeper;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.DoubleUnaryOperator;
import java.util.function.Predicate;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import pl.materiz66.easyeco.Main;
import pl.materiz66.easyeco.config.ConfigManager;
import pl.materiz66.easyeco.economy.EasyEconomy;
import pl.materiz66.easyeco.storage.EconomyStorage;
import pl.materiz66.easyeco.storage.StorageManager;

/**
 * Вся работа с балансами EasyEco.
 *
 * Главное правило: любые изменения делаются через кеш EasyEco (getCachedBalances + markAsDirty),
 * а не напрямую в базу. Тогда автосохранение EasyEco ничего не перезапишет старым значением.
 * Методы, помеченные "главный поток", вызывать только из главного потока сервера.
 */
final class BalanceService {
    static final String DEFAULT_GROUP = "default";

    /** Онлайн ли игрок. Вынесено отдельно только для тестов без сервера. */
    static Predicate<UUID> onlineCheck = uuid -> Bukkit.getPlayer(uuid) != null;

    private final EasyEcoKeeper plugin;
    private final Main easyEco;

    BalanceService(EasyEcoKeeper plugin, Main easyEco) {
        this.plugin = plugin;
        this.easyEco = easyEco;
    }

    StorageManager storage() {
        return this.easyEco.getStorageManager();
    }

    EasyEconomy economy() {
        return this.easyEco.getEconomyManager();
    }

    ConfigManager easyEcoConfig() {
        return this.easyEco.getConfiguration();
    }

    String currency() {
        return this.economy().getDefaultCurrency();
    }

    boolean isWorldEconomyEnabled() {
        return this.easyEcoConfig().isWorldEconomyEnabled();
    }

    // ------------------------------------------------------------------ группы (карты)

    /** Все группы из конфига EasyEco + "default" в конце. */
    List<String> groups() {
        List<String> result = new ArrayList<>(this.easyEcoConfig().getWorldEconomyGroups().keySet());
        if (!result.contains(DEFAULT_GROUP)) {
            result.add(DEFAULT_GROUP);
        }
        return result;
    }

    /** Группы, которые EasyEco сам не загружает при входе (всё, кроме default). */
    List<String> groupsToLoad() {
        List<String> result = this.groups();
        result.remove(DEFAULT_GROUP);
        return result;
    }

    Map<String, List<String>> groupWorlds() {
        return new LinkedHashMap<>(this.easyEcoConfig().getWorldEconomyGroups());
    }

    /**
     * Понимает название группы (virus_group), короткое имя (virus) или название мира (Virus, Virus_nether).
     * Возвращает null, если ничего не подошло.
     */
    String resolveGroup(String input) {
        if (input == null || input.isBlank()) {
            return null;
        }
        String wanted = input.trim();
        for (String group : this.groups()) {
            if (group.equalsIgnoreCase(wanted) || group.equalsIgnoreCase(wanted + "_group")) {
                return group;
            }
        }
        String lower = wanted.toLowerCase(Locale.ROOT);
        for (Map.Entry<String, List<String>> entry : this.easyEcoConfig().getWorldEconomyGroups().entrySet()) {
            for (String world : entry.getValue()) {
                if (world.toLowerCase(Locale.ROOT).equals(lower)) {
                    return entry.getKey();
                }
            }
        }
        return null;
    }

    double startingBalance(String group) {
        Double override = this.plugin.startingBalanceOverride(group);
        return override != null ? override : this.economy().getStartingBalance();
    }

    // ------------------------------------------------------------------ загрузка

    /**
     * Загружает баланс игрока на карте из базы, если EasyEco его не загрузил (в этом и был баг).
     * Можно вызывать из любого потока: внутри только чтение базы и ConcurrentHashMap EasyEco.
     * Группу default не трогаем: её EasyEco сам загружает при входе и выгружает при выходе,
     * а для офлайн-игроков пишет прямо в базу.
     */
    void prepare(UUID uuid, String group) {
        if (DEFAULT_GROUP.equals(group)) {
            return;
        }
        StorageManager storage = this.storage();
        if (!storage.isCached(uuid, group) || storage.getCachedBalances(uuid, group).isEmpty()) {
            storage.loadPlayerToCache(uuid, group);
        }
        Double override = this.plugin.startingBalanceOverride(group);
        if (override != null && storage.isCached(uuid, group)) {
            String currency = this.currency();
            Map<String, Double> balances = storage.getCachedBalances(uuid, group);
            if (balances.putIfAbsent(currency, override) == null) {
                storage.markAsDirty(uuid, group, currency);
            }
        }
    }

    void prepareAllGroups(UUID uuid) {
        for (String group : this.groupsToLoad()) {
            this.prepare(uuid, group);
        }
    }

    // ------------------------------------------------------------------ чтение / изменение (главный поток)

    /** Текущий баланс. Если игрок загружен в кеш — из кеша (самое свежее значение). Главный поток. */
    double balance(UUID uuid, String group) {
        StorageManager storage = this.storage();
        if (storage.isCached(uuid, group)) {
            return storage.getCachedBalances(uuid, group).getOrDefault(this.currency(), this.startingBalance(group));
        }
        return this.economy().getBalance(uuid, group, this.currency());
    }

    /**
     * Меняет баланс через кеш EasyEco. Перед вызовом игрок должен быть загружен (prepare в асинхронной задаче).
     * Возвращает новый баланс или бросает IllegalArgumentException с текстом для админа. Главный поток.
     */
    double change(UUID uuid, String group, DoubleUnaryOperator operation, String historyType, String reason) {
        StorageManager storage = this.storage();
        EasyEconomy economy = this.economy();
        String currency = this.currency();
        if (DEFAULT_GROUP.equals(group) && !onlineCheck.test(uuid) && !storage.isCached(uuid, group)) {
            return this.changeInDatabase(uuid, group, operation, historyType, reason);
        }
        if (!storage.isCached(uuid, group)) {
            this.prepare(uuid, group);
        }
        Map<String, Double> balances = storage.getCachedBalances(uuid, group);
        double oldValue = balances.getOrDefault(currency, this.startingBalance(group));
        double newValue = round(operation.applyAsDouble(oldValue));
        this.checkLimits(newValue);
        balances.put(currency, newValue);
        storage.markAsDirty(uuid, group, currency);
        storage.invalidateOfflineCache(uuid, group);
        economy.logEvent(uuid, group, currency, historyType,
                "SET".equals(historyType) ? newValue : Math.abs(newValue - oldValue), reason);
        return newValue;
    }

    /** default у офлайн-игрока: EasyEco хранит его только в базе, поэтому меняем прямо там, как это делает сам EasyEco. */
    private double changeInDatabase(UUID uuid, String group, DoubleUnaryOperator operation, String historyType, String reason) {
        String currency = this.currency();
        EconomyStorage database = this.storage().getStorage();
        double oldValue;
        try {
            oldValue = database.loadBalances(uuid, group).getOrDefault(currency, this.startingBalance(group));
        } catch (Exception exception) {
            throw new IllegalStateException(this.plugin.messages().get("error-database-read", "%error%", exception.getMessage()), exception);
        }
        double newValue = round(operation.applyAsDouble(oldValue));
        this.checkLimits(newValue);
        try {
            database.saveBalance(uuid, group, currency, newValue);
        } catch (Exception exception) {
            throw new IllegalStateException(this.plugin.messages().get("error-database-write", "%error%", exception.getMessage()), exception);
        }
        this.storage().invalidateOfflineCache(uuid, group);
        this.economy().logEvent(uuid, group, currency, historyType,
                "SET".equals(historyType) ? newValue : Math.abs(newValue - oldValue), reason);
        return newValue;
    }

    void checkLimits(double value) {
        EasyEconomy economy = this.economy();
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            throw new IllegalArgumentException(this.plugin.messages().get("error-invalid-amount"));
        }
        if (value < economy.getMinBalance() && !economy.isAllowNegativeBalance()) {
            throw new IllegalArgumentException(this.plugin.messages().get("error-below-min", "%amount%", this.format(economy.getMinBalance())));
        }
        if (economy.getMaxBalance() > 0 && value > economy.getMaxBalance()) {
            throw new IllegalArgumentException(this.plugin.messages().get("error-above-max", "%amount%", this.format(economy.getMaxBalance())));
        }
    }

    /** Сразу записывает несохранённые балансы в базу (вызывать асинхронно или при выключении). */
    void flush() {
        this.storage().saveAllDirtyBalances();
    }

    // ------------------------------------------------------------------ кому делать вайп

    /** Все, у кого есть баланс на этой карте в базе. Асинхронно (читает базу). */
    Set<UUID> playersInDatabase(String group) throws Exception {
        return new LinkedHashSet<>(this.storage().getStorage().loadBaltop(group, this.currency(), Integer.MAX_VALUE).keySet());
    }

    /** Онлайн-игроки и офлайн-игроки, чьи балансы на этой карте сейчас лежат в кеше EasyEco. Главный поток. */
    Set<UUID> playersInCache(String group) {
        StorageManager storage = this.storage();
        Set<UUID> result = new LinkedHashSet<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            result.add(player.getUniqueId());
        }
        for (OfflinePlayer player : Bukkit.getOfflinePlayers()) {
            if (storage.isCached(player.getUniqueId(), group)) {
                result.add(player.getUniqueId());
            }
        }
        return result;
    }

    // ------------------------------------------------------------------ игроки

    /** Ищет игрока по нику среди онлайн и всех, кто когда-либо заходил. Главный поток. */
    OfflinePlayer findPlayer(String name) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) {
            return online;
        }
        for (OfflinePlayer player : Bukkit.getOfflinePlayers()) {
            if (player.getName() != null && player.getName().equalsIgnoreCase(name)) {
                return player;
            }
        }
        return null;
    }

    List<String> knownPlayerNames() {
        Set<String> names = new LinkedHashSet<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            names.add(player.getName());
        }
        for (OfflinePlayer player : Bukkit.getOfflinePlayers()) {
            if (player.getName() != null) {
                names.add(player.getName());
            }
        }
        return new ArrayList<>(names);
    }

    static String name(UUID uuid) {
        try {
            OfflinePlayer player = Bukkit.getOfflinePlayer(uuid);
            String name = player == null ? null : player.getName();
            return name == null ? uuid.toString() : name;
        } catch (RuntimeException exception) {
            return uuid.toString();
        }
    }

    String format(double amount) {
        String symbol = this.easyEcoConfig().getCurrencySymbol(this.currency());
        return String.format(Locale.US, "%,.2f", amount) + (symbol == null ? "" : symbol);
    }

    static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    static List<String> filter(Collection<String> options, String prefix) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        List<String> result = new ArrayList<>();
        for (String option : options) {
            if (option.toLowerCase(Locale.ROOT).startsWith(lower)) {
                result.add(option);
            }
        }
        return result;
    }
}
