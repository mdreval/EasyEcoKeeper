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
 * /ecokeeper (алиас /ek) — команды администратора. Тексты — в lang/<язык>.yml.
 * /ecokeeper (alias /ek) — admin commands. Texts live in lang/<language>.yml.
 */
final class KeeperCommand implements CommandExecutor, TabCompleter {
    private static final String PERMISSION = "easyecokeeper.admin";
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
            this.send(sender, this.t("no-permission"));
            return true;
        }
        if (args.length == 0) {
            this.help(sender, label);
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "groups", "maps" -> this.groups(sender);
            case "balance", "bal" -> this.balance(sender, label, args);
            case "set", "give", "take" -> this.playerOperation(sender, label, sub, args);
            case "transfer", "move" -> this.transfer(sender, label, args);
            case "reset", "wipe" -> this.prepareReset(sender, label, args);
            case "confirm" -> this.confirm(sender);
            case "cancel" -> this.send(sender, this.pending.remove(this.key(sender)) != null
                    ? this.t("wipe-cancelled") : this.t("nothing-to-cancel"));
            case "startbalance", "start" -> this.startBalance(sender, label, args);
            case "reload" -> {
                this.plugin.reload();
                this.send(sender, this.t("config-reloaded"));
            }
            default -> this.help(sender, label);
        }
        return true;
    }

    // ------------------------------------------------------------------ help / groups

    private void help(CommandSender sender, String label) {
        String c = "/" + label;
        this.send(sender, this.t("help-header"));
        for (String key : List.of("groups", "balance", "set", "give", "take", "transfer", "reset", "startbalance", "confirm", "reload")) {
            this.raw(sender, this.t("help-" + key, "%cmd%", c));
        }
    }

    private void groups(CommandSender sender) {
        BalanceService service = this.service();
        Map<String, List<String>> worlds = service.groupWorlds();
        this.send(sender, this.t("groups-header", "%currency%", service.currency()));
        for (String group : service.groups()) {
            List<String> list = worlds.getOrDefault(group, List.of());
            String worldText = BalanceService.DEFAULT_GROUP.equals(group)
                    ? this.t("groups-default-worlds")
                    : String.join(", ", list);
            Double override = this.plugin.startingBalanceOverride(group);
            String start = override == null
                    ? this.t("groups-start-from-easyeco", "%amount%", service.format(service.startingBalance(group)))
                    : service.format(override);
            this.raw(sender, this.t("groups-line", "%map%", group, "%worlds%", worldText, "%start%", start));
        }
    }

    // ------------------------------------------------------------------ balance

    private void balance(CommandSender sender, String label, String[] args) {
        if (args.length < 2) {
            this.send(sender, this.t("usage-balance", "%label%", label));
            return;
        }
        OfflinePlayer target = this.service().findPlayer(args[1]);
        if (target == null) {
            this.send(sender, this.t("player-not-found", "%player%", args[1]));
            return;
        }
        UUID uuid = target.getUniqueId();
        String name = target.getName() == null ? args[1] : target.getName();
        this.async(() -> {
            try {
                this.service().prepareAllGroups(uuid);
            } catch (Throwable throwable) {
                this.plugin.getLogger().log(Level.WARNING, this.t("log-load-failed", "%player%", name), throwable);
            }
            this.sync(() -> {
                BalanceService service = this.service();
                Player online = target.getPlayer();
                String currentGroup = online == null ? null : service.storage().getWorldGroup(online);
                this.send(sender, this.t("balance-header", "%player%", name, "%offline%", online == null ? this.t("balance-offline") : ""));
                for (String group : service.groups()) {
                    String marker = group.equals(currentGroup) ? this.t("balance-here") : "";
                    this.raw(sender, this.t("balance-line", "%map%", group, "%amount%", service.format(service.balance(uuid, group)), "%here%", marker));
                }
            });
        });
    }

    // ------------------------------------------------------------------ set / give / take

    private void playerOperation(CommandSender sender, String label, String type, String[] args) {
        if (args.length < 4) {
            this.send(sender, this.t("usage-player-operation", "%label%", label, "%type%", type));
            return;
        }
        BalanceService service = this.service();
        OfflinePlayer target = service.findPlayer(args[1]);
        if (target == null) {
            this.send(sender, this.t("player-not-found", "%player%", args[1]));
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
                this.plugin.getLogger().log(Level.WARNING, this.t("log-load-failed-map", "%player%", name, "%map%", group), throwable);
            }
            this.sync(() -> {
                BalanceService current = this.service();
                if (!BalanceService.DEFAULT_GROUP.equals(group) && !current.storage().isCached(uuid, group)) {
                    this.send(sender, this.t("load-failed", "%player%", name));
                    return;
                }
                try {
                    double before = current.balance(uuid, group);
                    double after = switch (type) {
                        case "set" -> current.change(uuid, group, old -> amount, "SET", "Admin " + who + ": set (EasyEcoKeeper)");
                        case "give" -> current.change(uuid, group, old -> old + amount, "DEPOSIT", "Admin " + who + ": give (EasyEcoKeeper)");
                        default -> current.change(uuid, group, old -> {
                            if (old < amount && !current.economy().isAllowNegativeBalance()) {
                                throw new IllegalArgumentException(this.t("not-enough", "%player%", name, "%map%", group, "%amount%", current.format(old)));
                            }
                            return old - amount;
                        }, "WITHDRAW", "Admin " + who + ": take (EasyEcoKeeper)");
                    };
                    this.send(sender, this.t("balance-changed", "%player%", name, "%map%", group,
                            "%before%", current.format(before), "%after%", current.format(after)));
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
            this.send(sender, this.t("usage-transfer", "%label%", label));
            return;
        }
        BalanceService service = this.service();
        OfflinePlayer target = service.findPlayer(args[1]);
        if (target == null) {
            this.send(sender, this.t("player-not-found", "%player%", args[1]));
            return;
        }
        String from = service.resolveGroup(args[2]);
        String to = service.resolveGroup(args[3]);
        if (from == null || to == null) {
            this.unknownGroup(sender, from == null ? args[2] : args[3]);
            return;
        }
        if (from.equals(to)) {
            this.send(sender, this.t("same-maps"));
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
                this.plugin.getLogger().log(Level.WARNING, this.t("log-load-failed", "%player%", name), throwable);
            }
            this.sync(() -> {
                BalanceService current = this.service();
                double available = current.balance(uuid, from);
                double amount = all ? available : requested;
                if (amount <= 0) {
                    this.send(sender, this.t("no-money", "%map%", from, "%player%", name));
                    return;
                }
                if (amount > available + 0.001) {
                    this.send(sender, "&c" + this.t("not-enough", "%player%", name, "%map%", from, "%amount%", current.format(available)));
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
                    this.send(sender, this.t("transfer-reverted", "%error%", exception.getMessage(), "%map%", from));
                    return;
                }
                this.send(sender, this.t("transferred", "%amount%", current.format(amount), "%player%", name, "%from%", from, "%to%", to));
                this.plugin.audit(who + " transfer " + name + " " + from + " -> " + to + " " + amount);
                this.async(this::flushQuietly);
            });
        });
    }

    // ------------------------------------------------------------------ reset (вайп)

    private void prepareReset(CommandSender sender, String label, String[] args) {
        if (args.length < 3) {
            this.send(sender, this.t("usage-reset", "%label%", label));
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
                this.sync(() -> this.send(sender, this.t("db-read-error", "%error%", exception.getMessage())));
                return;
            }
            this.sync(() -> {
                StringBuilder summary = new StringBuilder();
                for (String group : groups) {
                    Set<UUID> targets = new LinkedHashSet<>(inDatabase.get(group));
                    targets.addAll(this.service().playersInCache(group));
                    summary.append("\n").append(this.t("reset-preview-line", "%map%", group, "%count%", targets.size()));
                }
                this.pending.put(this.key(sender), new PendingReset(groups, amount, System.currentTimeMillis() + CONFIRM_MILLIS));
                this.send(sender, this.t("reset-preview", "%amount%", this.service().format(amount)) + summary);
                this.raw(sender, this.t("reset-newcomers", "%label%", label));
                this.raw(sender, this.t("reset-confirm-hint", "%label%", label));
            });
        });
    }

    private void confirm(CommandSender sender) {
        PendingReset reset = this.pending.remove(this.key(sender));
        if (reset == null || reset.expiresAt() < System.currentTimeMillis()) {
            this.send(sender, this.t("reset-nothing-to-confirm"));
            return;
        }
        String who = sender.getName();
        String reason = "Wipe by " + who + " (EasyEcoKeeper)";
        this.send(sender, this.t("reset-started"));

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
                this.sync(() -> this.send(sender, this.t("reset-db-error", "%error%", exception.getMessage())));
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
                            this.plugin.getLogger().log(Level.WARNING, this.t("log-reset-failed",
                                    "%player%", BalanceService.name(uuid), "%map%", group), exception);
                        }
                    }
                    total += count;
                    report.add(group + "=" + count);
                }
                this.send(sender, this.t("reset-done", "%amount%", service.format(reset.amount()), "%count%", total,
                        "%report%", String.join(", ", report)));
                this.plugin.audit(who + " reset " + String.join(",", reset.groups()) + " to " + reset.amount()
                        + " — " + String.join(", ", report));
                this.async(this::flushQuietly);
            });
        });
    }

    // ------------------------------------------------------------------ startbalance

    private void startBalance(CommandSender sender, String label, String[] args) {
        if (args.length < 3) {
            this.send(sender, this.t("usage-startbalance", "%label%", label));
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
            this.send(sender, this.t("startbalance-default", "%map%", group, "%amount%", service.format(service.startingBalance(group))));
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
        this.send(sender, this.t("startbalance-set", "%map%", group, "%amount%", service.format(amount)));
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
            this.send(sender, this.t("invalid-amount", "%input%", text));
            return null;
        }
    }

    private void unknownGroup(CommandSender sender, String input) {
        this.send(sender, this.t("unknown-map", "%input%", input, "%maps%", String.join(", ", this.service().groups())));
    }

    private void flushQuietly() {
        try {
            this.service().flush();
        } catch (Throwable throwable) {
            this.plugin.getLogger().log(Level.WARNING, this.t("log-flush-failed"), throwable);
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

    private String t(String key, Object... placeholders) {
        return this.plugin.messages().get(key, placeholders);
    }

    private void send(CommandSender sender, String message) {
        this.raw(sender, this.t("prefix") + message);
    }

    private void raw(CommandSender sender, String message) {
        for (String line : message.split("\n")) {
            sender.sendMessage(ChatColor.translateAlternateColorCodes('&', line));
        }
    }
}
