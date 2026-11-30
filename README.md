# EasyEcoKeeper

**[Русский](#русский) | [English](#english)**

Add-on for [EasyEco](https://modrinth.com/plugin/easyeco1) 1.6.2 on servers with a separate economy for every map (`world-economy`).
Дополнение к [EasyEco](https://modrinth.com/plugin/easyeco1) 1.6.2 для серверов с отдельной экономикой на каждой карте (`world-economy`).

> Unofficial add-on, not affiliated with the author of EasyEco. / Неофициальное дополнение, не связано с автором EasyEco.

---

## Русский

### Что это
EasyEcoKeeper чинит хранение денег в EasyEco, когда у каждой карты сервера свой баланс, и даёт администратору команды для вайпа карт и правки балансов. Сам EasyEco не изменяется: плагин работает рядом с ним через его же кеш и базу.

### Какие проблемы решает
1. **Баланс на картах сбрасывается после рестарта.** EasyEco 1.6.2 при входе игрока загружает из базы только служебную группу `default`, а балансы карт — нет. После каждого рестарта у всех снова стартовая сумма (например, 500), и первая же покупка перезаписывает настоящий баланс в базе.
2. **Деньги теряются при выключении сервера.** Финальное сохранение EasyEco падает с ошибкой.
3. **Переводы приходят не на ту карту.** Деньги от других плагинов (рынок, магазины) EasyEco кладёт на карту, где сейчас стоит получатель, а если его нет в сети — в группу `default`, откуда их нельзя потратить.
4. **Нет инструментов для админа.** Команды EasyEco работают только с текущей картой игрока, а вайпа карты нет вообще.

### Требования
- Сервер Minecraft 1.21.x с поддержкой Bukkit-плагинов: Paper/Spigot или гибрид NeoForge + Bukkit (разрабатывался под Youer 1.21.1). Java 21.
- **EasyEco 1.6.2** с `economy.world-economy.enabled: true`.
- Vault или VaultUnlocked — как обычно для EasyEco (через них работают рынки и магазины).

Языки: **русский и английский** — выбирается в `config.yml` (`language: ru` или `language: en`).

### Установка
1. Убедитесь, что EasyEco установлен и работает.
2. Положите `EasyEcoKeeper-<версия>.jar` в папку `plugins`.
3. Перезапустите сервер. Появятся `plugins/EasyEcoKeeper/config.yml` и папка `lang` с текстами.
4. Для русского языка поставьте в `config.yml` `language: ru` и выполните `/ek reload`.
5. Больше настраивать ничего не обязательно: загрузка балансов, сохранение и переводы работают сразу.

### Карты (группы миров)
«Карта» — это группа миров из конфига EasyEco: `plugins/EasyEco/config.yml` → `economy` → `world-economy` → `groups`. У всех миров одной группы общий баланс, у разных групп — разные.

```yaml
  world-economy:
    enabled: true
    groups:
      anarchy_group:
        worlds: ["Anarchy", "Anarchy_nether", "Anarchy_the_end"]
      survival_group:
        worlds: ["survival1", "Survival_nether", "Survival_the_end"]
```

- `default` — служебная группа EasyEco, а не мир. В неё попадают миры, не указанные ни в одной группе, и деньги, полученные игроком не в сети.
- **Не переименовывайте существующие группы**: в базе деньги хранятся по имени группы, после переименования балансы на этой карте окажутся пустыми.
- В командах карту можно указать по-разному: `anarchy_group`, `anarchy` или названием мира, например `Anarchy_nether`.

### Как это работает
- **Загрузка при входе.** Когда игрок заходит, плагин загружает его балансы на всех картах.
- **Сохранение при выключении.** EasyEcoKeeper выключается раньше EasyEco и записывает в базу всё несохранённое.
- **Переводы на карту отправителя.** Если деньги переводят через Vault (рынок, магазин, `/pay` других плагинов), они зачисляются получателю на ту карту, где в этот момент стоял **отправитель**. Это работает, даже если получатель на другой карте или не в сети. Плагин сопоставляет зачисление со списанием у другого игрока в тот же момент (окно `transfer-match-window-ms`). Получатель в сети видит в чате, на какую карту ушли деньги.
  - Собственная команда EasyEco `/pay` и так зачисляет на карту отправителя, плагин её не трогает.
  - Если отправителя определить нельзя (награда от плагина, выдача из консоли), деньги остаются там, куда их положил EasyEco, а в журнал пишется запись. Перенести их можно командой `/ek transfer`.
- **Стартовый баланс по картам.** Можно задать, сколько получают на карте игроки, у которых там ещё нет денег.

Все изменения идут через кеш EasyEco, поэтому его автосохранение ничего не перезаписывает старыми значениями.

### Команды
Основная команда — `/ecokeeper`, короткая — `/ek`. В консоли пишите без `/`.

| Команда | Что делает |
| :--- | :--- |
| `/ek groups` | Список карт, их миров и стартовых балансов |
| `/ek balance <игрок>` | Баланс игрока на каждой карте |
| `/ek set <игрок> <карта> <сумма>` | Установить баланс на карте |
| `/ek give <игрок> <карта> <сумма>` | Добавить денег на карте |
| `/ek take <игрок> <карта> <сумма>` | Снять деньги на карте |
| `/ek transfer <игрок> <с карты> <на карту> <сумма\|all>` | Перенести деньги игрока между картами (например, из `default`) |
| `/ek reset <карта\|all> <сумма>` | Вайп: всем игрокам с балансом на карте поставить эту сумму |
| `/ek confirm` / `/ek cancel` | Подтвердить или отменить вайп (30 секунд) |
| `/ek startbalance <карта> <сумма\|default>` | Стартовый баланс для новичков на карте (`default` — вернуть значение из EasyEco) |
| `/ek reload` | Перезагрузить `config.yml` и тексты |

Все команды работают и для игроков не в сети.

### Права
| Право | Что даёт | По умолчанию |
| :--- | :--- | :--- |
| `easyecokeeper.admin` | Все команды `/ek` | только OP |

Обычным игрокам никаких прав не нужно: загрузка балансов и переводы работают для всех автоматически.
Выдать право группе через LuckPerms: `/lp group <группа> permission set easyecokeeper.admin true`

### Вайп карты
Плагин меняет **только деньги**. Мир, инвентари и постройки пересоздаются как обычно.
1. Сделайте копию `plugins/EasyEco/database.db`, лучше при выключенном сервере. Вайп нельзя отменить командой.
2. `/ek reset survival 500` — плагин покажет, скольких игроков это затронет.
3. `/ek confirm` в течение 30 секунд.
4. По желанию: `/ek startbalance survival 500` — та же сумма для тех, кто на этой карте ещё не был.

Другие карты при этом не меняются. `/ek reset all <сумма>` выставляет сумму на всех картах сразу, включая `default`.

### config.yml
| Параметр | Описание |
| :--- | :--- |
| `language` | Язык сообщений: `ru` — русский, `en` — английский |
| `starting-balance` | Стартовый баланс по картам (`anarchy_group: 1000`). Если карта не указана, берётся `starting-balance` из EasyEco |
| `route-transfers-to-sender-map` | Зачислять Vault-переводы на карту отправителя (`true`/`false`) |
| `transfer-match-window-ms` | Сколько мс может пройти между списанием и зачислением, чтобы считать их одним переводом (по умолчанию 2000) |
| `group-names` | Названия карт в сообщениях игрокам (`anarchy_group: "Анархия"`); если не указано, пишется имя группы |

Комментарии в `config.yml` написаны на двух языках: сначала по-русски, затем по-английски.

### Языки и тексты
Все сообщения плагина есть на русском и английском: ответы команд, сообщение игроку о переводе, записи в консоли и `admin-actions.log`.
- Язык выбирается в `config.yml`: `language: ru` или `language: en`. Новый конфиг создаётся с `en`.
- Тексты лежат в `plugins/EasyEcoKeeper/lang/ru.yml` и `lang/en.yml`. Любую строку можно изменить, затем `/ek reload`. Цвета — коды `&`, значения в `%...%` подставляет плагин.
- Если строку удалить из файла, будет использован текст по умолчанию. При обновлении плагина новые строки тоже берутся по умолчанию, файлы перезаписывать не нужно.

### Журнал
Все действия администраторов и переносы переводов пишутся в `plugins/EasyEcoKeeper/admin-actions.log`, а изменения балансов — ещё и в историю EasyEco (`/eco history <игрок>`).

### Сборка и версии
- **Версия меняется в одном месте** — файл `gradle.properties`, строка `version=1.1.0`. Оттуда она попадает в `plugin.yml`, в имя jar и в релиз.
- **Локальная сборка:** `gradle build` (нужна Java 21) → `build/libs/EasyEcoKeeper-<версия>.jar`. EasyEco для сборки скачивается с Modrinth. Без интернета можно положить `EasyEco-1.6.2.jar` в папку `libs/`.
- **GitHub:** при каждом push GitHub Actions собирает jar, его можно скачать на вкладке **Actions**.
- **Релиз:** поменяйте версию в `gradle.properties`, обновите `RELEASE_NOTES.md`, сделайте commit и поставьте тег:
  ```
  git tag v1.2.0
  git push origin v1.2.0
  ```
  GitHub создаст Release с jar и текстом из `RELEASE_NOTES.md`. Тег должен совпадать с версией (`v` + `version`), иначе сборка остановится с ошибкой.

### Лицензия
Copyright © 2026 Igrobar. Все права защищены. Использование, распространение и повторная публикация — по разрешению автора.
EasyEco — плагин автора materiz66, в этот репозиторий не входит.

---

## English

### What it is
EasyEcoKeeper fixes how EasyEco stores money when every server map has its own balance, and gives admins commands for map wipes and balance edits. EasyEco itself is not modified: the add-on works alongside it through EasyEco's own cache and database.

### Problems it solves
1. **Map balances reset after a restart.** When a player joins, EasyEco 1.6.2 loads only the internal `default` group from the database, not the map balances. After every restart everyone has the starting amount again (e.g. 500), and the first purchase overwrites the real balance in the database.
2. **Money is lost on shutdown.** EasyEco's final save fails with an error.
3. **Transfers land on the wrong map.** Money sent by other plugins (markets, shops) is put on the map where the recipient currently is, or into the `default` group if they are offline, where it cannot be spent.
4. **No admin tools.** EasyEco commands only work with the player's current map, and there is no map wipe at all.

### Requirements
- Minecraft 1.21.x server with Bukkit plugin support: Paper/Spigot or a NeoForge + Bukkit hybrid (built for Youer 1.21.1). Java 21.
- **EasyEco 1.6.2** with `economy.world-economy.enabled: true`.
- Vault or VaultUnlocked, as usual for EasyEco (markets and shops use it).

Languages: **English and Russian** — selected in `config.yml` (`language: en` or `language: ru`).

### Installation
1. Make sure EasyEco is installed and working.
2. Put `EasyEcoKeeper-<version>.jar` into the `plugins` folder.
3. Restart the server. `plugins/EasyEcoKeeper/config.yml` and a `lang` folder with texts will be created.
4. For Russian, set `language: ru` in `config.yml` and run `/ek reload`.
5. Nothing else needs configuring: balance loading, saving and transfers work right away.

### Maps (world groups)
A "map" is a world group from EasyEco's config: `plugins/EasyEco/config.yml` → `economy` → `world-economy` → `groups`. All worlds of one group share a balance; different groups have different balances.

- `default` is EasyEco's internal group, not a world. It holds worlds not listed in any group and money received while offline.
- **Do not rename existing groups**: money is stored by group name, so a renamed group starts with empty balances.
- In commands a map can be given as `anarchy_group`, `anarchy` or a world name such as `Anarchy_nether`.

### How it works
- **Loading on join.** When a player joins, the add-on loads their balances on all maps.
- **Saving on shutdown.** EasyEcoKeeper is disabled before EasyEco and writes all unsaved balances to the database.
- **Transfers go to the sender's map.** Money sent through Vault (market, shop, other plugins' `/pay`) is credited to the recipient on the map where the **sender** was at that moment, even if the recipient is on another map or offline. The add-on pairs the deposit with another player's withdrawal at the same moment (window `transfer-match-window-ms`). An online recipient gets a chat message saying which map the money went to.
  - EasyEco's own `/pay` already credits the sender's map and is left alone.
  - If no sender can be found (plugin rewards, console), the money stays where EasyEco put it and a log line is written. Move it with `/ek transfer`.
- **Per-map starting balance.** Set how much players get on a map where they have no money yet.

All changes go through EasyEco's cache, so its autosave never overwrites them with old values.

### Commands
Main command `/ecokeeper`, alias `/ek`. In the console, omit the `/`.

| Command | What it does |
| :--- | :--- |
| `/ek groups` | Maps, their worlds and starting balances |
| `/ek balance <player>` | Player's balance on every map |
| `/ek set <player> <map> <amount>` | Set the balance on a map |
| `/ek give <player> <map> <amount>` | Add money on a map |
| `/ek take <player> <map> <amount>` | Take money on a map |
| `/ek transfer <player> <from map> <to map> <amount\|all>` | Move a player's money between maps (e.g. out of `default`) |
| `/ek reset <map\|all> <amount>` | Wipe: set this amount for every player with a balance on the map |
| `/ek confirm` / `/ek cancel` | Confirm or cancel a wipe (30 seconds) |
| `/ek startbalance <map> <amount\|default>` | Starting balance for newcomers on a map (`default` restores EasyEco's value) |
| `/ek reload` | Reload `config.yml` and texts |

All commands also work for offline players.

### Permissions
| Permission | Grants | Default |
| :--- | :--- | :--- |
| `easyecokeeper.admin` | All `/ek` commands | OP only |

Regular players need no permissions: balance loading and transfers work for everyone automatically.
LuckPerms example: `/lp group <group> permission set easyecokeeper.admin true`

### Map wipe
The add-on changes **money only**. Worlds, inventories and builds are reset as usual.
1. Back up `plugins/EasyEco/database.db`, preferably with the server stopped. A wipe cannot be undone by command.
2. `/ek reset survival 500` — shows how many players will be affected.
3. `/ek confirm` within 30 seconds.
4. Optional: `/ek startbalance survival 500` — the same amount for players who have not been on that map yet.

Other maps are not affected. `/ek reset all <amount>` sets the amount on every map at once, including `default`.

### config.yml
| Option | Description |
| :--- | :--- |
| `language` | Message language: `en` — English, `ru` — Russian |
| `starting-balance` | Per-map starting balance (`anarchy_group: 1000`). Maps not listed use EasyEco's `starting-balance` |
| `route-transfers-to-sender-map` | Credit Vault transfers to the sender's map (`true`/`false`) |
| `transfer-match-window-ms` | How many ms may pass between withdrawal and deposit to count as one transfer (default 2000) |
| `group-names` | Map names shown to players (`anarchy_group: "Anarchy"`); group name is used if missing |

The comments in `config.yml` are written in both languages: Russian first, then English.

### Languages and texts
Every plugin message exists in English and Russian: command replies, the player message about a moved transfer, console lines and `admin-actions.log`.
- Pick the language in `config.yml`: `language: en` or `language: ru`. A new config is created with `en`.
- Texts are in `plugins/EasyEcoKeeper/lang/en.yml` and `lang/ru.yml`. Change any line, then run `/ek reload`. Colors use `&` codes; values in `%...%` are filled in by the plugin.
- A line removed from the file falls back to the default text. When the plugin is updated, new lines use their defaults too, so the files never need to be replaced.

### Log
All admin actions and moved transfers are written to `plugins/EasyEcoKeeper/admin-actions.log`; balance changes also go to EasyEco's history (`/eco history <player>`).

### Building and versions
- **The version is changed in one place** — `gradle.properties`, line `version=1.1.0`. It is used for `plugin.yml`, the jar name and the release.
- **Local build:** `gradle build` (Java 21) → `build/libs/EasyEcoKeeper-<version>.jar`. EasyEco is downloaded from Modrinth for compilation; offline, put `EasyEco-1.6.2.jar` into `libs/`.
- **GitHub:** every push is built by GitHub Actions; download the jar from the **Actions** tab.
- **Release:** change the version in `gradle.properties`, update `RELEASE_NOTES.md`, commit and push a tag:
  ```
  git tag v1.2.0
  git push origin v1.2.0
  ```
  GitHub creates a Release with the jar and the text of `RELEASE_NOTES.md`. The tag must match the version (`v` + `version`), otherwise the build fails.

### License
Copyright © 2026 Igrobar. All rights reserved. Usage, redistribution and re-upload are subject to the author's permission.
EasyEco is a plugin by materiz66 and is not included in this repository.
