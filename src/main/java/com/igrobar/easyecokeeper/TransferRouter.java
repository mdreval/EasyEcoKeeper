package com.igrobar.easyecokeeper;

import java.util.Deque;
import java.util.Iterator;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import pl.materiz66.easyeco.api.EasyEcoBalanceChangeEvent;
import pl.materiz66.easyeco.api.EasyEcoTransactionEvent;
import pl.materiz66.easyeco.economy.EconomyResult;
import pl.materiz66.easyeco.storage.StorageManager;

/**
 * Переводы через Vault (рынок, магазины, /pay других плагинов) зачисляются на ту карту, где был ОТПРАВИТЕЛЬ.
 *
 * EasyEco кладёт такие деньги на текущую карту получателя, а если он не в сети — в служебную группу default,
 * откуда их нельзя потратить. События EasyEco не сообщают карту, поэтому делаем так:
 *  1. Запоминаем каждое списание у онлайн-игрока и карту, на которой он в этот момент стоит.
 *  2. Когда приходит Vault-зачисление, ищем списание у другого игрока в тот же момент (±2 сек) на сумму не меньше.
 *  3. Если карта отправителя другая — переносим деньги получателя на неё.
 * Если отправителя найти нельзя (награда от плагина, выдача из консоли) — деньги остаются там, куда их положил EasyEco.
 * Собственный /pay EasyEco сюда не попадает: он и так зачисляет на карту отправителя.
 */
final class TransferRouter implements Listener {
    static final Set<String> VAULT_DEPOSIT_REASONS = Set.of("Vault Legacy Deposit", "VaultUnlocked Deposit");
    static final String MARK = "EasyEcoKeeper";
    private static final long KEEP_MILLIS = 10_000L;

    /** Списание у онлайн-игрока: кто, на какой карте, сколько ещё «не разобрано» зачислениями. */
    static final class Withdrawal {
        final UUID payer;
        final String group;
        final long time;
        double remaining;

        Withdrawal(UUID payer, String group, double amount, long time) {
            this.payer = payer;
            this.group = group;
            this.remaining = amount;
            this.time = time;
        }
    }

    /** Vault-зачисление: кому, на какую карту его положил EasyEco, сколько. */
    record Deposit(UUID recipient, String group, double amount, long time, boolean online) {
    }

    private final EasyEcoKeeper plugin;
    private final Deque<Withdrawal> withdrawals = new ConcurrentLinkedDeque<>();
    private final Queue<Deposit> deposits = new ConcurrentLinkedQueue<>();
    private final ThreadLocal<Deposit> pendingDeposit = new ThreadLocal<>();
    private final AtomicBoolean scheduled = new AtomicBoolean();

    TransferRouter(EasyEcoKeeper plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------ события EasyEco (любой поток)

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTransaction(EasyEcoTransactionEvent event) {
        if (!this.plugin.routeTransfers()) {
            return;
        }
        BalanceService service = this.plugin.service();
        String reason = event.getReason() == null ? "" : event.getReason();
        if (reason.contains(MARK) || !service.currency().equals(event.getCurrency())) {
            return;
        }
        long now = System.currentTimeMillis();
        Player player = Bukkit.getPlayer(event.getUuid());
        if ("WITHDRAW".equals(event.getType())) {
            if (player != null) {
                this.withdrawals.addLast(new Withdrawal(event.getUuid(), service.storage().getWorldGroup(player), event.getAmount(), now));
            }
            this.prune(now);
        } else if ("DEPOSIT".equals(event.getType()) && VAULT_DEPOSIT_REASONS.contains(reason)) {
            String group = player != null ? service.storage().getWorldGroup(player) : BalanceService.DEFAULT_GROUP;
            this.pendingDeposit.set(new Deposit(event.getUuid(), group, event.getAmount(), now, player != null));
        }
    }

    /** Срабатывает сразу после изменения баланса — подтверждает, что зачисление прошло и легло туда, куда мы думаем. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onBalanceChange(EasyEcoBalanceChangeEvent event) {
        Deposit deposit = this.pendingDeposit.get();
        if (deposit == null) {
            return;
        }
        this.pendingDeposit.remove();
        if (!deposit.recipient().equals(event.getUuid()) || System.currentTimeMillis() - deposit.time() > 1_000L) {
            return;
        }
        if (Math.abs((event.getNewBalance() - event.getOldBalance()) - deposit.amount()) > 0.01) {
            return;
        }
        if (deposit.online()) {
            StorageManager storage = this.plugin.service().storage();
            Double cached = storage.isCached(deposit.recipient(), deposit.group())
                    ? storage.getCachedBalances(deposit.recipient(), deposit.group()).get(event.getCurrency())
                    : null;
            if (cached == null || Math.abs(cached - event.getNewBalance()) > 0.01) {
                return; // деньги легли не на текущую карту (плагин сам указал мир) — не трогаем
            }
        }
        this.deposits.add(deposit);
        if (this.scheduled.compareAndSet(false, true) && this.plugin.isEnabled()) {
            Bukkit.getScheduler().runTaskLater(this.plugin, this::process, 2L);
        }
    }

    // ------------------------------------------------------------------ разбор (главный поток)

    private void process() {
        this.scheduled.set(false);
        this.prune(System.currentTimeMillis());
        Deposit deposit;
        while ((deposit = this.deposits.poll()) != null) {
            Withdrawal source = match(this.withdrawals, deposit, this.plugin.transferWindowMillis());
            if (source == null) {
                if (!deposit.online()) {
                    this.plugin.audit(this.msg("audit-transfer-unmatched", "%amount%", deposit.amount(),
                            "%player%", BalanceService.name(deposit.recipient())));
                }
                continue;
            }
            source.remaining -= deposit.amount();
            if (source.group.equals(deposit.group())) {
                continue;
            }
            try {
                if (deposit.online()) {
                    this.moveOnline(deposit, source.group);
                } else {
                    this.moveOffline(deposit, source.group);
                }
            } catch (RuntimeException exception) {
                this.plugin.getLogger().log(Level.WARNING, this.msg("log-transfer-failed",
                        "%player%", BalanceService.name(deposit.recipient())), exception);
            }
        }
    }

    /** Ищет списание у другого игрока, ближайшее по времени к зачислению, на сумму не меньше зачисления. */
    static Withdrawal match(Iterable<Withdrawal> withdrawals, Deposit deposit, long windowMillis) {
        Withdrawal best = null;
        long bestDistance = Long.MAX_VALUE;
        for (Withdrawal withdrawal : withdrawals) {
            if (withdrawal.payer.equals(deposit.recipient())) {
                continue;
            }
            long distance = Math.abs(withdrawal.time - deposit.time());
            if (distance > windowMillis || withdrawal.remaining + 0.01 < deposit.amount()) {
                continue;
            }
            if (distance < bestDistance) {
                best = withdrawal;
                bestDistance = distance;
            }
        }
        return best;
    }

    private void moveOnline(Deposit deposit, String target) {
        BalanceService service = this.plugin.service();
        UUID uuid = deposit.recipient();
        double amount = deposit.amount();
        try {
            service.change(uuid, deposit.group(), old -> {
                if (old + 0.001 < amount) {
                    throw new IllegalArgumentException(this.msg("error-money-gone", "%map%", deposit.group()));
                }
                return old - amount;
            }, "WITHDRAW", MARK + ": transfer moved to " + target);
        } catch (RuntimeException exception) {
            this.plugin.audit(this.msg("audit-transfer-withdraw-failed", "%amount%", amount,
                    "%player%", BalanceService.name(uuid), "%error%", exception.getMessage()));
            return;
        }
        try {
            service.change(uuid, target, old -> old + amount, "DEPOSIT", MARK + ": transfer sent on " + target);
        } catch (RuntimeException exception) {
            service.change(uuid, deposit.group(), old -> old + amount, "DEPOSIT", MARK + ": revert");
            this.plugin.audit(this.msg("audit-transfer-credit-failed", "%amount%", amount, "%player%", BalanceService.name(uuid),
                    "%to%", target, "%from%", deposit.group(), "%error%", exception.getMessage()));
            return;
        }
        Player player = Bukkit.getPlayer(uuid);
        if (player != null) {
            player.sendMessage(ChatColor.translateAlternateColorCodes('&', this.msg("transfer-moved",
                    "%amount%", service.format(amount), "%map%", this.plugin.displayName(target))));
        }
        this.plugin.audit(this.msg("audit-transfer-moved", "%amount%", amount, "%player%", BalanceService.name(uuid),
                "%from%", deposit.group(), "%to%", target));
        Bukkit.getScheduler().runTaskAsynchronously(this.plugin, this::flushQuietly);
    }

    /** Получатель не в сети: EasyEco положил деньги в default (только в базе). Снимаем оттуда и кладём на карту отправителя. */
    private void moveOffline(Deposit deposit, String target) {
        UUID uuid = deposit.recipient();
        double amount = deposit.amount();
        Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> {
            BalanceService service = this.plugin.service();
            EconomyResult result = service.economy().withdraw(uuid, BalanceService.DEFAULT_GROUP, service.currency(), amount,
                    MARK + ": transfer moved to " + target);
            if (result == null || !result.isSuccess()) {
                this.plugin.audit(this.msg("audit-transfer-withdraw-failed", "%amount%", amount, "%player%", BalanceService.name(uuid),
                        "%error%", result == null ? "default" : result.getErrorMessage()));
                return;
            }
            try {
                service.prepare(uuid, target);
            } catch (Throwable throwable) {
                this.plugin.getLogger().log(Level.WARNING, this.msg("log-load-failed-map", "%player%", BalanceService.name(uuid),
                        "%map%", target), throwable);
            }
            Bukkit.getScheduler().runTask(this.plugin, () -> {
                try {
                    service.change(uuid, target, old -> old + amount, "DEPOSIT", MARK + ": transfer sent on " + target);
                } catch (RuntimeException exception) {
                    // зачислить не получилось — возвращаем деньги туда, откуда сняли
                    Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> service.economy().deposit(uuid,
                            BalanceService.DEFAULT_GROUP, service.currency(), amount, MARK + ": refund"));
                    this.plugin.audit(this.msg("audit-transfer-credit-failed", "%amount%", amount, "%player%", BalanceService.name(uuid),
                            "%to%", target, "%from%", BalanceService.DEFAULT_GROUP, "%error%", exception.getMessage()));
                    return;
                }
                this.plugin.audit(this.msg("audit-transfer-moved", "%amount%", amount, "%player%", BalanceService.name(uuid),
                        "%from%", BalanceService.DEFAULT_GROUP, "%to%", target));
                Bukkit.getScheduler().runTaskAsynchronously(this.plugin, this::flushQuietly);
            });
        });
    }

    private void prune(long now) {
        Iterator<Withdrawal> iterator = this.withdrawals.iterator();
        while (iterator.hasNext()) {
            Withdrawal withdrawal = iterator.next();
            if (now - withdrawal.time > KEEP_MILLIS || withdrawal.remaining <= 0.009) {
                iterator.remove();
            }
        }
    }

    private String msg(String key, Object... placeholders) {
        return this.plugin.messages().get(key, placeholders);
    }

    private void flushQuietly() {
        try {
            this.plugin.service().flush();
        } catch (Throwable ignored) {
            // EasyEco сохранит сам при автосохранении
        }
    }
}
