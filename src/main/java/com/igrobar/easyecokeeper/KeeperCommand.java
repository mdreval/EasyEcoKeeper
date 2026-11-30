package com.igrobar.easyecokeeper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/**
 * /ecokeeper (алиас /ek) — команды администратора.
 */
final class KeeperCommand implements CommandExecutor, TabCompleter {
    private static final String PERMISSION = "easyecokeeper.admin";
    private static final String PREFIX = "&6[EasyEcoKeeper]&r ";
    private static final long CONFIRM_MILLIS = 30_000L;
    private static final List<String> SUBCOMMANDS = List.of(
            "help", "groups", "balance", "set", "give", "take", "transfer", "reset", "startbalance", "confirm", "cancel", "reload");

    private final EasyEcoKeeper plugin;
    private final Map<String, PendingReset> pending = new HashMap<>();

    private record PendingReset(List<String> groups, double amount, long expiresAt) {
    }

    KeeperCommand(EasyEcoKeeper plugin) {
        this.plugin = plugin;
    }

    private BalanceService service() {
        return this.plugin.service();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission(PERMISSION)) {
            this.send(sender, "&cНет прав.");
            return true;
        }
        if (args.length == 0) {
            this.help(sender, label);
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "groups", "maps" -> this.groups(sender);
            case "balance", "bal" -> this.balance(sender, args);
            case "set", "give", "take" -> this.playerOperation(sender, label, sub, args);
            case "transfer", "move" -> this.transfer(sender, label, args);
            case "reset", "wipe" -> this.prepareReset(sender, label, args);
            case "confirm" -> this.confirm(sender);
            case "cancel" -> this.send(sender, this.pending.remove(this.key(sender)) != null
                    ? "&7Вайп отменён." : "&7Нечего отменять.");
            case "startbalance", "start" -> this.startBalance(sender, label, args);
            case "reload" -> {
                this.plugin.reload();
                this.send(sender, "&aКонфиг перезагружен.");
            }
            default -> this.help(sender, label);
        }
        return true;
    }

    // ------------------------------------------------------------------ help / groups

    private void help(CommandSender sender, String label) {
        String c = "/" + label;
        this.send(sender, "&eКоманды (карта = группа EasyEco, короткое имя или название мира):");
        this.raw(sender, "&f" + c + " groups &7— список карт и стартовых балансов");
        this.raw(sender, "&f" + c + " balance <игрок> &7— баланс игрока на всех картах");
        this.raw(sender, "&f" + c + " set <игрок> <карта> <сумма> &7— установить баланс");
        this.raw(sender, "&f" + c + " give <игрок> <карта> <сумма> &7— добавить");
        this.raw(sender, "&f" + c + " take <игрок> <карта> <сумма> &7— снять");
        this.raw(sender, "&f" + c + " transfer <игрок> <с карты> <на карту> <сумма|all> &7— перенести деньги игрока между картами");
        this.raw(sender, "&f" + c + " reset <карта|all> <сумма> &7— вайп: всем на карте поставить сумму");
        this.raw(sender, "&f" + c + " startbalance <карта> <сумма|default> &7— стартовый баланс для новых на карте");
        this.raw(sender, "&f" + c + " confirm &7/ &f" + c + " cancel &7— подтвердить / отменить вайп");
        this.raw(sender, "&f" + c + " reload &7— перезагрузить config.yml");
    }

    private void groups(CommandSender sender) {
        BalanceService service = this.service();
        Map<String, List<String>> worlds = service.groupWorlds();
        this.send(sender, "&eКарты (валюта: " + service.currency() + "):");
        for (String group : service.groups()) {
            List<String> list = worlds.getOrDefault(group, List.of());
            String worldText = BalanceService.DEFAULT_GROUP.equals(group)
                    ? "миры вне групп + деньги, полученные офлайн"
                    : String.join(", ", list);
            Double override = this.plugin.startingBalanceOverride(group);
            String start = override == null
                    ? service.format(service.startingBalance(group)) + " &8(из EasyEco)"
                    : service.format(override);
            this.raw(sender, "&f" + group + " &7[" + worldText + "] &7старт: &e" + start);
        }
    }

    // ------------------------------------------------------------------ balance

    private void balance(CommandSender sender, String[] args) {
        if (args.length < 2) {
            this.send(sender, "&cИспользование: /ek balance <игрок>");
            return;
        }
        OfflinePlayer target = this.service().findPlayer(args[1]);
        if (target == null) {
            this.send(sender, "&cИгрок " + args[1] + " не найден (он ни разу не заходил на сервер).");
            return;
        }
        UUID uuid = target.getUniqueId();
        String name = target.getName() == null ? args[1] : target.getName();
        this.async(() -> {
            try {
                this.service().prepareAllGroups(uuid);
            } catch (Throwable throwable) {
                this.plugin.getLogger().log(Level.WARNING, "Не удалось загрузить балансы " + name, throwable);
            }
            this.sync(() -> {
                BalanceService service = this.service();
                Player online = target.getPlayer();
                String currentGroup = online == null ? null : service.storage().getWorldGroup(online);
                this.send(sender, "&eБаланс &f" + name + (online == null ? " &8(офлайн)" : "") + "&e:");
                for (String group : service.groups()) {
                    String marker = group.equals(currentGroup) ? " &a← сейчас здесь" : "";
                    this.raw(sender, "&f" + group + ": &e" + service.format(service.balance(uuid, group)) + marker);
                }
            });
        });
    }

    // ------------------------------------------------------------------ set / give / take

    private void playerOperation(CommandSender sender, String label, String type, String[] args) {
        if (args.length < 4) {
            this.send(sender, "&cИспользование: /" + label + " " + type + " <игрок> <карта> <сумма>");
            return;
        }
        BalanceService service = this.service();
        OfflinePlayer target = service.findPlayer(args[1]);
        if (target == null) {
            this.send(sender, "&cИгрок " + args[1] + " не найден (он ни разу не заходил на сервер).");
            return;
        }
        String group = service.resolveGroup(args[2]);
        if (group == null) {
            this.unknownGroup(sender, args[2]);
            return;
        }
        Double amount = this.parseAmount(sender, args[3], !"set".equals(type));
        if (amount == null) {
            return;
        }
        UUID uuid = target.getUniqueId();
        String name = target.getName() == null ? args[1] : target.getName();
        String who = sender.getName();

        this.async(() -> {
            try {
                this.service().prepare(uuid, group);
            } catch (Throwable throwable) {
                this.plugin.getLogger().log(Level.WARNING, "Не удалось загрузить баланс " + name, throwable);
            }
            this.sync(() -> {
                BalanceService current = this.service();
                if (!BalanceService.DEFAULT_GROUP.equals(group) && !current.storage().isCached(uuid, group)) {
                    this.send(sender, "&cНе удалось загрузить баланс " + name + " из базы EasyEco. Смотри консоль.");
                    return;
                }
                try {
                    double before = current.balance(uuid, group);
                    double after = switch (type) {
                        case "set" -> current.change(uuid, group, old -> amount, "SET", "Admin " + who + ": set (EasyEcoKeeper)");
                        case "give" -> current.change(uuid, group, old -> old + amount, "DEPOSIT", "Admin " + who + ": give (EasyEcoKeeper)");
                        default -> current.change(uuid, group, old -> {
                            if (old < amount && !current.economy().isAllowNegativeBalance()) {
                                throw new IllegalArgumentException("У " + name + " на карте " + group + " только " + current.format(old) + ".");
                            }
                            return old - amount;
                        }, "WITHDRAW", "Admin " + who + ": take (EasyEcoKeeper)");
                    };
                    this.send(sender, "&a" + name + " &7на карте &f" + group + "&7: &e" + current.format(before)
                            + " &7→ &e" + current.format(after));
                    this.plugin.audit(who + " " + type + " " + name + " " + group + " " + amount
                            + " (" + before + " -> " + after + ")");
                    this.async(this::flushQuietly);
                } catch (RuntimeException exception) {
                    this.send(sender, "&c" + exception.getMessage());
                }
            });
        });
    }

    // ------------------------------------------------------------------ transfer (перенос между картами)

    private void transfer(CommandSender sender, String label, String[] args) {
        if (args.length < 5) {
            this.send(sender, "&cИспользование: /" + label + " transfer <игрок> <с карты> <на карту> <сумма|all>");
            return;
        }
        BalanceService service = this.service();
        OfflinePlayer target = service.findPlayer(args[1]);
        if (target == null) {
            this.send(sender, "&cИгрок " + args[1] + " не найден (он ни разу не заходил на сервер).");
            return;
        }
        String from = service.resolveGroup(args[2]);
        String to = service.resolveGroup(args[3]);
        if (from == null || to == null) {
            this.unknownGroup(sender, from == null ? args[2] : args[3]);
            return;
        }
        if (from.equals(to)) {
            this.send(sender, "&cКарты совпадают.");
            return;
        }
        boolean all = args[4].equalsIgnoreCase("all");
        Double requested = all ? Double.valueOf(0) : this.parseAmount(sender, args[4], true);
        if (requested == null) {
            return;
        }
        UUID uuid = target.getUniqueId();
        String name = target.getName() == null ? args[1] : target.getName();
        String who = sender.getName();

        this.async(() -> {
            try {
                this.service().prepare(uuid, from);
                this.service().prepare(uuid, to);
            } catch (Throwable throwable) {
                this.plugin.getLogger().log(Level.WARNING, "Не удалось загрузить балансы " + name, throwable);
            }
            this.sync(() -> {
                BalanceService current = this.service();
                double available = current.balance(uuid, from);
                double amount = all ? available : requested;
                if (amount <= 0) {
                    this.send(sender, "&cНа карте " + from + " у " + name + " нет денег.");
                    return;
                }
                if (amount > available + 0.001) {
                    this.send(sender, "&cУ " + name + " на карте " + from + " только " + current.format(available) + ".");
                    return;
                }
                String reason = "Admin " + who + ": transfer " + from + " -> " + to + " (EasyEcoKeeper)";
                try {
                    current.change(uuid, from, old -> old - amount, "WITHDRAW", reason);
                } catch (RuntimeException exception) {
                    this.send(sender, "&c" + exception.getMessage());
                    return;
                }
                try {
                    current.change(uuid, to, old -> old + amount, "DEPOSIT", reason);
                } catch (RuntimeException exception) {
                    current.change(uuid, from, old -> old + amount, "DEPOSIT", reason + " (revert)");
                    this.send(sender, "&c" + exception.getMessage() + " Деньги остались на " + from + ".");
                    return;
                }
                this.send(sender, "&aПеренесено &e" + current.format(amount) + " &aу " + name + ": &f" + from + " &7→ &f" + to);
                this.plugin.audit(who + " transfer " + name + " " + from + " -> " + to + " " + amount);
                this.async(this::flushQuietly);
            });
        });
    }

    // ------------------------------------------------------------------ reset (вайп)

    private void prepareReset(CommandSender sender, String label, String[] args) {
        if (args.length < 3) {
            this.send(sender, "&cИспользование: /" + label + " reset <карта|all> <сумма>");
            return;
        }
        BalanceService service = this.service();
        List<String> groups;
        if (args[1].equalsIgnoreCase("all")) {
            groups = service.groups();
        } else {
            String group = service.resolveGroup(args[1]);
            if (group == null) {
                this.unknownGroup(sender, args[1]);
                return;
            }
            groups = List.of(group);
        }
        Double amount = this.parseAmount(sender, args[2], false);
        if (amount == null) {
            return;
        }
        try {
            service.checkLimits(amount);
        } catch (IllegalArgumentException exception) {
            this.send(sender, "&c" + exception.getMessage());
            return;
        }

        this.async(() -> {
            Map<String, Set<UUID>> inDatabase = new LinkedHashMap<>();
            try {
                for (String group : groups) {
                    inDatabase.put(group, this.service().playersInDatabase(group));
                }
            } catch (Exception exception) {
                this.sync(() -> this.send(sender, "&cОшибка чтения базы EasyEco: " + exception.getMessage()));
                return;
            }
            this.sync(() -> {
                StringBuilder summary = new StringBuilder();
                for (String group : groups) {
                    Set<UUID> targets = new LinkedHashSet<>(inDatabase.get(group));
                    targets.addAll(this.service().playersInCache(group));
                    summary.append("\n&f").append(group).append("&7: игроков — &e").append(targets.size());
                }
                this.pending.put(this.key(sender), new PendingReset(groups, amount, System.currentTimeMillis() + CONFIRM_MILLIS));
                this.send(sender, "&eВайп: всем игрокам будет поставлено &f" + this.service().format(amount) + "&e." + summary);
                this.raw(sender, "&7Новички на этих картах получат стартовый баланс (см. /" + label + " groups).");
                this.raw(sender, "&cПодтвердите в течение 30 секунд: &f/" + label + " confirm &7(или /" + label + " cancel)");
            });
        });
    }

    private void confirm(CommandSender sender) {
        PendingReset reset = this.pending.remove(this.key(sender));
        if (reset == null || reset.expiresAt() < System.currentTimeMillis()) {
            this.send(sender, "&cНет вайпа для подтверждения (или прошло больше 30 секунд). Запусти reset заново.");
            return;
        }
        String who = sender.getName();
        String reason = "Wipe by " + who + " (EasyEcoKeeper)";
        this.send(sender, "&7Вайп запущен...");

        this.async(() -> {
            Map<String, Set<UUID>> inDatabase = new LinkedHashMap<>();
            try {
                for (String group : reset.groups()) {
                    Set<UUID> players = this.service().playersInDatabase(group);
                    for (UUID uuid : players) {
                        this.service().prepare(uuid, group);
                    }
                    inDatabase.put(group, players);
                }
            } catch (Exception exception) {
                this.sync(() -> this.send(sender, "&cОшибка чтения базы EasyEco, вайп не выполнен: " + exception.getMessage()));
                return;
            }
            this.sync(() -> {
                BalanceService service = this.service();
                List<String> report = new ArrayList<>();
                int total = 0;
                for (String group : reset.groups()) {
                    Set<UUID> targets = new LinkedHashSet<>(inDatabase.get(group));
                    targets.addAll(service.playersInCache(group));
                    int count = 0;
                    for (UUID uuid : targets) {
                        try {
                            service.change(uuid, group, old -> reset.amount(), "SET", reason);
                            count++;
                        } catch (RuntimeException exception) {
                            this.plugin.getLogger().log(Level.WARNING, "Вайп: не удалось изменить баланс "
                                    + BalanceService.name(uuid) + " на " + group, exception);
                        }
                    }
                    total += count;
                    report.add(group + "=" + count);
                }
                this.send(sender, "&aГотово: баланс " + service.format(reset.amount()) + " поставлен " + total
                        + " игрокам &7(" + String.join(", ", report) + ")");
                this.plugin.audit(who + " reset " + String.join(",", reset.groups()) + " to " + reset.amount()
                        + " — " + String.join(", ", report));
                this.async(this::flushQuietly);
            });
        });
    }

    // ------------------------------------------------------------------ startbalance

    private void startBalance(CommandSender sender, String label, String[] args) {
        if (args.length < 3) {
            this.send(sender, "&cИспользование: /" + label + " startbalance <карта> <сумма|default>");
            return;
        }
        BalanceService service = this.service();
        String group = service.resolveGroup(args[1]);
        if (group == null) {
            this.unknownGroup(sender, args[1]);
            return;
        }
        if (args[2].equalsIgnoreCase("default")) {
            this.plugin.setStartingOverride(group, null);
            this.send(sender, "&aСтартовый баланс на " + group + " снова берётся из EasyEco: &e"
                    + service.format(service.startingBalance(group)));
            this.plugin.audit(sender.getName() + " startbalance " + group + " default");
            return;
        }
        Double amount = this.parseAmount(sender, args[2], false);
        if (amount == null) {
            return;
        }
        try {
            service.checkLimits(amount);
        } catch (IllegalArgumentException exception) {
            this.send(sender, "&c" + exception.getMessage());
            return;
        }
        this.plugin.setStartingOverride(group, amount);
        this.send(sender, "&aНовые игроки на карте " + group + " получат &e" + service.format(amount)
                + "&a. Тем, у кого баланс уже есть, он не меняется.");
        this.plugin.audit(sender.getName() + " startbalance " + group + " " + amount);
    }

    // ------------------------------------------------------------------ tab

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission(PERMISSION)) {
            return List.of();
        }
        BalanceService service = this.service();
        if (args.length == 1) {
            return BalanceService.filter(SUBCOMMANDS, args[0]);
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (args.length == 2) {
            return switch (sub) {
                case "balance", "bal", "set", "give", "take", "transfer", "move" -> BalanceService.filter(service.knownPlayerNames(), args[1]);
                case "reset", "wipe" -> {
                    List<String> options = new ArrayList<>(service.groups());
                    options.add("all");
                    yield BalanceService.filter(options, args[1]);
                }
                case "startbalance", "start" -> BalanceService.filter(service.groups(), args[1]);
                default -> List.of();
            };
        }
        if (args.length == 3) {
            return switch (sub) {
                case "set", "give", "take", "transfer", "move" -> BalanceService.filter(service.groups(), args[2]);
                case "startbalance", "start" -> BalanceService.filter(List.of("default"), args[2]);
                default -> List.of();
            };
        }
        if (args.length == 4 && (sub.equals("transfer") || sub.equals("move"))) {
            return BalanceService.filter(service.groups(), args[3]);
        }
        if (args.length == 5 && (sub.equals("transfer") || sub.equals("move"))) {
            return BalanceService.filter(List.of("all"), args[4]);
        }
        return List.of();
    }

    // ------------------------------------------------------------------ помощники

    private Double parseAmount(CommandSender sender, String text, boolean mustBePositive) {
        try {
            double value = Double.parseDouble(text.replace(',', '.'));
            if (Double.isNaN(value) || Double.isInfinite(value) || value < 0 || (mustBePositive && value == 0)) {
                throw new NumberFormatException();
            }
            return BalanceService.round(value);
        } catch (NumberFormatException exception) {
            this.send(sender, "&cНеверная сумма: " + text);
            return null;
        }
    }

    private void unknownGroup(CommandSender sender, String input) {
        this.send(sender, "&cКарта «" + input + "» не найдена. Доступные: &f" + String.join(", ", this.service().groups()));
    }

    private void flushQuietly() {
        try {
            this.service().flush();
        } catch (Throwable throwable) {
            this.plugin.getLogger().log(Level.WARNING, "Не удалось сразу сохранить балансы (EasyEco сохранит их сам)", throwable);
        }
    }

    private String key(CommandSender sender) {
        return sender instanceof Player player ? player.getUniqueId().toString() : "console:" + sender.getName();
    }

    private void async(Runnable task) {
        Bukkit.getScheduler().runTaskAsynchronously(this.plugin, task);
    }

    private void sync(Runnable task) {
        if (this.plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(this.plugin, task);
        }
    }

    private void send(CommandSender sender, String message) {
        this.raw(sender, PREFIX + message);
    }

    private void raw(CommandSender sender, String message) {
        for (String line : message.split("\n")) {
            sender.sendMessage(ChatColor.translateAlternateColorCodes('&', line));
        }
    }
}
