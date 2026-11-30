## EasyEcoKeeper 1.1.0

**English**
- Vault transfers (markets, shops, other plugins' `/pay`) are now credited to the map where the **sender** was, even when the recipient is on another map or offline.
- New command `/ek transfer <player> <from> <to> <amount|all>` moves a player's money between maps.
- Unmatched transfers (plugin rewards, console) are written to `admin-actions.log`.
- New options: `route-transfers-to-sender-map`, `transfer-match-window-ms`, `group-names`, `messages.transfer-moved`.
- Fixed: offline players' `default` balance is changed directly in the database, so EasyEco no longer overwrites it on join.
- The plugin warns on startup if the EasyEco version is not 1.6.x.
- English and Russian: choose with `language` in `config.yml`; every text can be edited in `lang/en.yml` and `lang/ru.yml`.
- `config.yml` comments are in both languages. Map names are no longer pre-filled: `group-names` and `starting-balance` start empty with examples.

**Русский**
- Переводы через Vault (рынок, магазины, `/pay` других плагинов) теперь зачисляются на карту, где стоял **отправитель**, даже если получатель на другой карте или не в сети.
- Новая команда `/ek transfer <игрок> <с карты> <на карту> <сумма|all>` переносит деньги игрока между картами.
- Переводы без отправителя (награды плагинов, консоль) пишутся в `admin-actions.log`.
- Новые параметры: `route-transfers-to-sender-map`, `transfer-match-window-ms`, `group-names`, `messages.transfer-moved`.
- Исправлено: баланс `default` у игроков не в сети меняется прямо в базе, и EasyEco больше не перезаписывает его при входе.
- При запуске плагин предупреждает, если версия EasyEco не 1.6.x.
- Русский и английский язык: выбирается параметром `language` в `config.yml`, любой текст можно изменить в `lang/ru.yml` и `lang/en.yml`.
- Комментарии в `config.yml` на двух языках. Названия карт больше не заполнены заранее: `group-names` и `starting-balance` пустые, с примерами.

**Requirements / Требования:** EasyEco 1.6.2, Java 21, Minecraft 1.21.x (Paper/Spigot or a NeoForge + Bukkit hybrid).
