package com.igrobar.easyecokeeper;

import java.util.UUID;
import java.util.logging.Level;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerJoinEvent;

/** Догружает балансы всех карт при входе игрока. */
final class JoinListener implements Listener {
    private final EasyEcoKeeper plugin;

    JoinListener(EasyEcoKeeper plugin) {
        this.plugin = plugin;
    }

    /** Основная загрузка — в асинхронном потоке до входа, как и у самого EasyEco. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        if (event.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) {
            return;
        }
        try {
            this.plugin.service().prepareAllGroups(event.getUniqueId());
        } catch (Throwable throwable) {
            this.plugin.getLogger().log(Level.SEVERE,
                    this.plugin.messages().get("log-load-failed", "%player%", event.getName()), throwable);
        }
    }

    /**
     * Страховка: если игрок перезашёл очень быстро и EasyEco в этот момент выгрузил кеш,
     * догружаем недостающие карты уже при входе (обычно здесь нечего делать).
     */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        BalanceService service = this.plugin.service();
        for (String group : service.groupsToLoad()) {
            if (!service.storage().isCached(uuid, group)) {
                try {
                    service.prepare(uuid, group);
                } catch (Throwable throwable) {
                    this.plugin.getLogger().log(Level.SEVERE, this.plugin.messages().get("log-load-failed-map",
                            "%player%", event.getPlayer().getName(), "%map%", group), throwable);
                }
            }
        }
    }
}
