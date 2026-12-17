# Changelog

Все значимые изменения проекта документируются в этом файле.

Формат основан на [Keep a Changelog](https://keepachangelog.com/ru/1.1.0/),
версионирование — [Semantic Versioning](https://semver.org/lang/ru/).

## [Unreleased]

### Добавлено
- **Секция `modules:` в `config.yml`** — каждый модуль плагина можно полностью отключить
  (`chat`, `channels`, `threads`, `mentions`, `moderation`, `rp`, `socialSpy`, `delete`,
  `logging`, `discord`, `autobroadcast`, `emoji`, `localAnswers`, `chatGames`, `groups`,
  `privateMessages`, `ignore`, `nicks`, `history`, `display`, `placeholders`,
  `updateChecker`, `storage`). Команды выключенного модуля отвечают `chat.module-disabled`
  (новый ключ локализации во всех языках), переключатели применяются на `/chat reload`
  (кроме `storage`); в стартап-саммари выводится список выключенных модулей.

### Изменено
- **Локальные ответы (`localAnswers`)**: добавлены кулдаун на игрока (`playerCooldownSeconds`),
  кулдаун на тему/ответ (`topicCooldownSeconds`), задержка ответа (`responseDelayTicks`,
  эффект «печатает»), подстановка `%player%` и плейсхолдеров PlaceholderAPI, конвертация
  `&`/`§`-кодов в MiniMessage, ответ только зрителям локального канала (`radiusOnly`).
  В комплекте ~16 готовых ответов (наковальня, спавн, правила, донат, Discord, сайт, команды, дом/телепорт, кит, зачарования, порталы в Незер/Край, игнор, треды, еда, каналы, лаги), порядок правил сохраняется (LinkedHashMap).
  Ответы пишутся в `ChatLogger` с типом `BOT`, кулдаун игрока чистится при выходе.
- **Целевая платформа — Paper 26.2**: `api-version: '26.2'`, `paper-api: 26.2.build.1267-stable`,
  MockBukkit v26.2. Продовый и тестовый classpath теперь совпадают (раньше тесты
  принудительно собирались под 26.2, а основной код — под 26.3).
- **Планировщики**: legacy `Bukkit.getScheduler()` заменён на Paper
  `AsyncScheduler` / `GlobalRegionScheduler` (AutoBroadcast, ChatGameManager,
  HeadDisplayManager, DiscordWebhook, InvTokenManager, DeleteCommand, `Tasks.sync`).
- **RNG**: `java.util.Random` заменён на `ThreadLocalRandom` (AutoBroadcast,
  ChatGameManager, ShuffleBag, RpCommand).
- **Логи**: ошибки асинхронных задач и фоновых операций пишутся со stacktrace.

### Исправлено
- **`Tasks`**: пул виртуальных потоков пересоздаётся после `onDisable`/повторного
  включения плагина (раньше после `/reload` все async-задачи молча возвращали `null`);
  ожидание семафора стало прерываемым.
- **Персистентность**: `/reply` и `socialspy` больше не стираются из БД при выходе игрока;
  состояние грузится асинхронно при входе, главный поток не блокируется
  (`SocialSpyManager` больше не делает `SELECT` в конструкторе).
- **`IgnoreManager`**: игноры, добавленные во время асинхронной загрузки, больше не теряются
  (слияние вместо замены сета).
- **Модерация**: `check + record` выполняются атомарно под per-player локом
  (`checkAndRecord`) — исключён обход кулдауна/дублей двумя параллельными async-событиями;
  кулдаун канала (`Channel.cooldown`) теперь реально работает; остаток кулдауна
  округляется вверх; regex-фильтр мата ограничен по длине.
- **История**: `loadRecentHistory` выбирает последние сообщения (`ORDER BY timestamp DESC`)
  и возвращает их в хронологическом порядке.
- **`ChatLogger`**: сброс на диск больше не выполняется в главном потоке; закрытие
  синхронизировано с фоновым flush; очередь ограничена (5000 строк).
- **`DiscordWebhook`**: один выделенный виртуальный поток на отправку (порядок,
  отсутствие гонок flush/retry), `HttpClient` закрывается в `stop()`, финальный flush
  выполняется синхронно с таймаутом, `reload()` не блокирует main.
- **`AutoBroadcast`**: `&`-коды снова работают (legacy serializer с hex), эвристика
  ключей перевода ограничена форматом `a.b.c`.
- **Группы**: сообщения проходят модерацию и пишутся в `ChatLogger`; активную группу
  нельзя выбрать, не будучи участником; все записи идут через writer-очередь;
  `chat_group_history` и `rules_log` чистятся по TTL.
- **`/chat stats`**: исправлен NPE при ошибке запроса к БД (+ новый ключ локализации
  `chat.stats-failed`).
- **RP-команды** (`/me`, `/do`, `/try`, `/roll`): требуют право `terracraftchat.rp`
  и проходят модерацию чата.
- **`/inv_show`**: право `terracraftchat.inv` проверяется явно, предметы в GUI клонируются.
- **`IgnoreCommand`**: защита от переполнения `long` при разборе времени.
- **Reload**: при ошибке применения конфига выполняется полный откат на предыдущий.
- **Форматирование**: сообщение разбирается один раз на отправителя
  (`ChatFormatter.PreparedMessage`), а не на каждого зрителя; упоминания используют
  `mentions.highlight`; формат групп вынесен в `formats.group`; локальный канал
  без зрителей показывает `formats.noOneNearby`; `ChatListener` слушает на `HIGHEST`.
- **`HeadDisplayManager`**: один общий таймер на все `TextDisplay` вместо двух задач
  на игрока; `ex.printStackTrace()` заменён на логгер.
- **Эмодзи/локальные ответы**: кэши стали иммутабельными снимками (безопасный reload).
- **`ShuffleBagTest`**: убрана конфликтующая аннотация `@Test` + `@RepeatedTest`.
- **ShadowJar**: relocation-префикс приведён к `ru.terracraft.chat.libs.*`.

### Планируется
- Discord → игра (через бота, а не webhook)
- Дополнительные языки (uk, be, kk)
- Multiple-choice и reaction Chat Games
- Крос-серверность (Redis Pub/Sub)
- PacketEvents-интеграция для «настоящего» удаления без перерисовки
- Поддержка Folia

---

## [1.2.0] - 2026-11-19

### Исправлено
- **Головы игроков не отображались**: использовался несуществующий тег `<head:uuid:...>`, из-за чего
  клиент искал профиль игрока с ником «uuid». Теперь голова собирается через
  `ObjectContents.playerHead()` и подставляется как `Component` (`Placeholder.component`).
- **Скин в offline-mode**: если на сервере есть SkinsRestorer, берётся его свойство
  `textures` (`value` + `signature`) — голова совпадает с реальным скином игрока;
  загрузка идёт асинхронно, кэш живёт 10 минут.
- **Фильтр мата пропускал слова с пробелом перед ними** («ты сука» не цензурировалось,
  потому что нормализация склеивала слова). Теперь разделители внутри слова
  допускаются самим паттерном (`с у к а`, `с.у.к.а` — ловится, «тысука» — нет).
- **CI не собирал проект**: в репозитории не было `gradlew`/`gradle-wrapper.jar`, а артефакт
  искался по маске `Chat-*.jar` вместо `TerraCraftChat-*.jar`.
- **`<head:uuid:...>` в README** заменён на актуальное описание.

### Изменено (производительность)
- **Ни одного запроса к БД в главном потоке**: ники, игноры, `/reply`, группы, статистика,
  история и PAPI-плейсхолдеры загружаются на виртуальных потоках (`Tasks`, Java 25).
- **Один формат на сообщение**: PAPI-плейсхолдеры, `&`-коды и голова считаются один раз
  на сообщение, а не для каждого зрителя.
- **Убран лишний запрос** `getThreadReplies()` при регистрации нового сообщения
  (у только что отправленного сообщения ответов быть не может).
- **Упорядоченный writer в StorageManager**: все записи идут через один поток (FIFO),
  `close()` дожидается очереди — больше нет гонок «добавить/удалить игнор» и потери данных при рестарте.
- **`saveMessageViewers` пишет пачками** по 100 пар вместо одного гигантского `INSERT`.
- **Аудит/чистка/сброс кэшей** переехали на Paper `AsyncScheduler`.
- **Голова над головой**: `TextDisplay` теперь создаётся скрытым и показывается только владельцу
  (вместо цикла `hideEntity` по всем игрокам).
- **`ChatLogger`** корректно останавливает свою задачу flush при выключении.

### Добавлено
- **Тесты**: 16 классов / 112 тестов (JUnit 5 + MockBukkit) — модерация, модели, каналы,
  головы, форматы по умолчанию, аудит ключей локализации.
- **Gradle wrapper** в репозитории + `gradle.properties` (кэш сборки, parallel, jvmargs).
- **Версии зависимостей зафиксированы** (Paper API 26.3, CommandAPI 12.1.0, JUnit 6.1.3).
- **Права объявлены в `paper-plugin.yml`** + рантайм-подстраховка.
- **SkinsRestorer объявлен** как опциональная зависимость (`required: false`).
- **Конфиг**: `display.head-as-hat` — рисовать голову объёмной («шапкой») или плоской.
- **Java 25**: виртуальные потоки, `record`-модели (`Channel`, `ThreadReply`), `sealed`-результаты
  модерации, паттерн-матчинг `switch`, текстовые блоки в тестах.
- **StorageManager** корректно работает без MineSQL (хранилище помечается недоступным, запросы — no-op).
- **`/inv_show <token>`** — токен теперь одноразовый.
- **`/chat_delete` и `/thread_reply`** принимают `UUIDArgument` (валидация + автодополнение).

---

## [1.1.0] - 2026-10-20

### Добавлено
- **Гибкие каналы**: `channels.<id>` в `config.yml` (`prefix`, `range`, `permission`, `format`, `cooldown`, `public-channel`)
- **Staff-канал** (`#`) с защитой от утечки в Discord/бота/упоминания
- **`/channel <id>`** и **`/channel reset`** — переключение активного канала
- **`[inv]`-токены**: одноразовые токены с TTL (60 сек), привязаны к `(target, viewer)`
- **`/inv_show player <ник>`** — админский просмотр инвентаря через `PlayerProfileArgument`
- **Перерисовка чата** при удалении (`ChatRedrawManager`) — работает для онлайн **и** офлайн
- **PAPI-расширение** `%terracraftchat_...%`:
    - `nick_formatted` / `nick_mm` — ник с MiniMessage-тегами (для таба)
    - `nick` — plain text
    - `displayname_formatted` / `displayname`
    - `channel`, `channel_prefix`
    - `ignoring_count`, `socialspy`, `thread_active`
    - `channels`, `threads_enabled`, `games_count` (серверные)
- **`NickFormat`** — безопасный `MiniMessage` для ников (только цвета, без `click`/`hover`/`insertion`)
- **`/nickreset`** — сброс ника
- **Имперсонация в `/nick`** — запрет ников, совпадающих с реальными именами/никами онлайн-игроков
- **Зарезервированные ники** (`admin`, `console`, `staff`, ...)
- **`/ignore list`** — список игнорируемых
- **Игнор офлайн-игроков** через `PlayerProfileArgument` (UUID-API в `IgnoreManager`)
- **`ShuffleBag`** для Chat Games — слова/вопросы не повторяются, пока не кончатся
- **Per-game `timeout`** в `games.yml`
- **Cooldown на неправильные ответы** в Chat Games (3 сек)
- **`[item]`/`[inv]` лимиты** на сообщение (`maxItemPlaceholders`, `maxInvPlaceholders`)
- **`public-channel`** флаг канала (по умолчанию `false` для безопасности)
- **Overlay локалей**: jar-база + `lang/messages_*.yml` игрока (новые ключи всегда есть)
- **`Locale.ROOT`** в `toLowerCase`/`toUpperCase` везде
- **`volatile`** в `ChatMessageRegistry`, `ChatFormatter`, `ChatModerator`, `ChannelManager`
- **`unmodifiableSet`** в `SocialSpyManager.getAll()` и `IgnoreManager.getIgnoredByUuid()`
- **`chat.discord-format`** — шаблон для `/broadcast` в Discord
- **`broadcast-prefix`** в `DiscordSection`
- **`nick-too-long`** — синхронизирован с `MAX_VISIBLE_LENGTH` (16)

### Изменено
- **`ChatListener`**: порядок «модерация → игра → тред → чат»
- **`ChatListener`**: `record()` в async-фазе (закрывает гонку cooldown)
- **`ChatListener`**: `collectViewers` учитывает `canUse`, ignore, vanish
- **`ChatModerator`**: `Bypass` как снапшот прав (async-safe)
- **`ChatModerator`**: `reload()` перекомпилирует паттерны **без** сброса cooldown
- **`ChatModerator`**: NFKC + замена латинских омоглифов + удаление пробелов между буквами
- **`ChatModerator`**: `Matcher.quoteReplacement` для `$` в замене
- **`ChatModerator`**: `IP_PATTERN` больше не блокирует `2026`/`1500`
- **`ChatModerator`**: whitelist вырезает домены и проверяет остаток
- **`ChatModerator`**: `DOMAIN_PATTERN` требует 3+ символа в TLD
- **`ChatModerator`**: нормализация `evil . com` → `evil.com`
- **`ChatFormatter`**: `[inv]` не парсится в копии отправителя (только в копии получателя)
- **`ChatFormatter`**: `formatBroadcast` с `hexColors()`
- **`ChatFormatter`**: `applyPapi` в один проход (по `sender`)
- **`ChatLogger`**: асинхронная запись, ротация по датам, санитизация `\n`/`\r`
- **`ChatLogger`**: NPE-фикс при `close()` во время `flush()`
- **`ThreadManager`**: `threads().enabled()` — первая проверка
- **`ThreadManager`**: `wasSeenBy`, `maxThreadReplies`, ignore-лист, лог
- **`ThreadManager`**: запрет ответа на своё сообщение (по UUID)
- **`TranslationManager`**: fallback `en → ru`, `shutdown()` в `onDisable`
- **`TranslationManager`**: `pt_BR` → `pt-BR` (дефис)
- **`DiscordWebhook`**: `allowed_mentions.parse = []` (анти-`@everyone`)
- **`DiscordWebhook`**: возврат в буфер при 429 + `Retry-After`
- **`DiscordWebhook`**: Gson вместо ручной сборки JSON
- **`AutoBroadcast`**: `reload(ChatConfig)`
- **`LocalAnswerManager`**: `LinkedHashMap`, кулдаун, `Locale.ROOT`
- **`ReplyManager`, `SocialSpyManager`, `SkinHeadCache`**: `ConcurrentHashMap`
- **`IgnoreManager`**: UUID-API, `addIgnore(Player, UUID)`, `unmodifiableSet`
- **`HeadDisplayManager`**: следование за игроком (`teleportDuration` + `runTaskTimer`)
- **`HeadDisplayManager`**: `hideAllFrom(Player)` для новых игроков
- **`DeleteCommand`**: убрана лишняя пустая строка, `delete-disabled` проверка
- **`BroadcastCommand`**: алиас `tcbroadcast`, Discord-интеграция
- **`MsgCommand`, `ReplyCommand`**: взаимная проверка ignore (обе стороны)
- **`RpCommand`**: ignore-лист для `/me`, `/do`, `/try`, `/roll`
- **`ChannelCommand`**: `buildFuture()` для suggestions
- **`InvCommand`**: токен без `invalidate` (TTL 60 сек), логирование `INVSEE`
- **`paper-plugin.yml`**: `SkinsRestorer` — `required: false`
- **`paper-plugin.yml`**: `CommandAPI` — `join-classpath: true`
- **`paper-plugin.yml`**: `PlaceholderAPI` — `join-classpath: true`
- **`build.gradle`**: `targetJavaVersion = 21` (было 25 — Paper 1.21.11 требует 21)
- **`build.gradle`**: PacketEvents `2.11.0` (было `2.7.0` — не поддерживает 1.21.11)
- **`build.gradle`**: `group = 'ru.net.terracraft'`, `version = '1.0.0'`
- **`settings.gradle`**: `rootProject.name = 'Chat'`

### Исправлено
- **Утечка staff-канала** в Discord, бот, упоминания (`Channel.isPublic()` + `collectViewers`)
- **XSS через ник** (`<click:run_command:/op ...>` в `/nick`) — `NickFormat.SAFE`
- **`/inv_show` без права** — токены + `terracraftchat.inv.admin`
- **Цензура мата не работала** — `SWEAR` теперь пропускается в чат
- **Гонка cooldown** — `record()` в async
- **Discord `@everyone`** — `allowed_mentions`
- **Антиреклама ловила обычный текст** (`out. Games` → `out.Games`)
- **Фильтр мата вешал async-поток** (пустая строка в `swearWords`)
- **`(?i)` без `u`** не сворачивал кириллицу
- **`$` в `swearReplacement`** кидал `IllegalArgumentException`
- **Подстрока ловила `хлебать` как `ебать`** — границы слова
- **`reload()` не перезагружал всё** — `reload(ChatConfig)` во всех менеджерах
- **`/chat_delete` не смотрел на `delete.enabled`**
- **Треды** обходили модерацию (порядок в `ChatListener`)
- **Треды** — `maxThreadReplies`, `wasSeenBy`, ignore, лог
- **`/chat reload`** сообщал об успехе при ошибке YAML — `boolean reload()`
- **`publicChannel` по умолчанию `true`** → утечка staff — дефолт `false` + `permission.isEmpty()`
- **`/inv_show player <ник>`** не работал (Brigadier выбирал токен) — `withSubcommand`
- **Игрок «застревал»** в канале без права — сброс активного канала
- **`ChannelManager.load`** не атомарен — `volatile` + `LinkedHashMap` + сортировка префиксов
- **NPE в `ChatPlaceholders`** на `getNickComponent` — null-check
- **NPE в `ChatLogger.flush`** при `close()` — локальная копия `BufferedWriter`

### Удалено
- `SpriteResolver` (ломал `<gradient:red:gold>`)
- Мёртвые ключи из `messages_*.yml`: `player-not-found`, `already-ignored`, `not-ignored`, `reaction-invalid`, `no-permission`
- `settings:` секция из `games.yml` (не использовалась)
- Дубликаты `new CommandAPICommand("inv_show")` и `new CommandAPICommand("channel")`

---

## [1.0.0] - 2026-10-11

### Добавлено
- Локальный и глобальный чат
- ЛС `/msg`, `/reply`
- Модерация (cooldown, дубли, маты, реклама, anti-crash)
- Эмодзи, `[item]`, `[inv]`
- Головы игроков через SkinsRestorer
- Соц-шпион
- Broadcast
- Логирование
- Мультиязычность (ru, en, de)
- Треды (ответы на сообщения)
- Chat Games (Unscramble, Quiz, Math)
- AutoBroadcast с i18n
- Проверка обновлений