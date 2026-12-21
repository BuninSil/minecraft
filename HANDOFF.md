# Nexus Buddy — текущее состояние (2026-12-21)

## Что это
Minecraft NeoForge 1.21.1 мод + Windows-лаунчер для **второго реального игрока-бота** (отдельный клиент Minecraft), которым управляет AI через локальный bridge. Не NPC/FakePlayer.

## Что уже сделано (в коде)
- Клиентский агент/контроллер: `ClientAgent`, `ClientController`, `ClientChatBridge`, `Navigator`, `InventoryController`, `CraftingController`, `RegistryIndex`.
- AI провайдер OpenAI-compatible (`AiProvider`) с ретраями/диагностикой/редакцией ключей.
- Управление задачами через локальную панель `http://127.0.0.1:18765/ui` (токен в `config/nexusbuddy-client.properties`).
- Управление из игрового чата: `Нексус <задача>`, `Нексус стоп`, `Нексус статус`.
- Локальный bridge теперь слушает `0.0.0.0:18765` (можно открыть панель с телефона в LAN): `http://192.168.3.8:18765/ui` (IP может меняться).
- Старый серверный BuddyEntity/NPC отключён по умолчанию (`legacy_mob_enabled=false`).
- Лаунчер WinForms: подготовка изолированной копии игры, установка jar/конфига, запуск TLauncher.
- Исправлен баг лаунчера: не перезатирает уже настроенные `endpoint/model/api_key` обратно на OpenRouter.
- В UI/статусе показывается текущий `endpoint/model/apiKeySet/bridge` (без ключа). Ошибки AI теперь включают endpoint/model для диагностики.

## Артефакты
- Мод JAR: `dist/nexusbuddy-0.1.0.jar`
- Лаунчер (актуальный): `dist/NexusBuddy_new7.exe`
- Старые exe оставлены как история (`NexusBuddy.exe`, new2/3/4/5/6) — не использовать.

## Рабочий конфиг AI (сейчас)
Файл (основной профиль): `C:\Users\BuninSil\AppData\Roaming\.tlauncher\legacy\Minecraft\game\config\nexusbuddy.properties`
- `endpoint=https://api.groq.com/openai/v1/chat/completions`
- `model=openai/gpt-oss-20b`
- `api_key=` (уже прописан локально; **НЕ коммитить/не публиковать**)

Резервные модели на этом Groq ключе (проверялось): `openai/gpt-oss-20b`, `openai/gpt-oss-120b`, `qwen/qwen3.8-27b`.
`llama-3.1-8b-instant` для этого ключа недоступна (даёт 404/Forbidden).

## Как запускать (проверенный практический путь)
1. Закрыть Minecraft/старые лаунчеры.
2. Запустить `dist\NexusBuddy_new7.exe`.
3. Нажать **Подготовить** (копирует jar/конфиг). Можно пропустить, если уже подготовлено.
4. Нажать **Запустить** — откроется оригинальный TLauncher с нужным game dir/настройками.
5. В TLauncher нажать **Играть** (полностью скрыть TLauncher надёжно не получилось).
6. Зайти в мир/на сервер.
7. Управлять ботом:
   - чат в игре: `Нексус Добудь 4 бревна`, `Нексус стоп`, `Нексус статус`
   - панель ПК: `http://127.0.0.1:18765/ui`
   - панель телефон (LAN): `http://192.168.3.8:18765/ui` (проверить текущий IP)

## Важные ограничения / что не доделано
- **КРИТИЧНО (архитектура): концепцию “запуск второго полноценного клиента Minecraft” нужно менять.** Это слишком сильно нагружает ПК: основной клиент начинает лагать, играть невозможно. Пока только зафиксировано, переделывать будем позже по отдельному сигналу.
- Полный автозапуск “в 1 клик без TLauncher UI” для этого модпака не стабильный: прямой Java bootstrap ломается с module resolution (`sable_rapier`/JPMS конфликт) на NeoForge+этом наборе модов.
- Нужен **отдельный второй аккаунт/сессия** для второго игрока. Для `online-mode=true` обязателен легитимный второй Microsoft-аккаунт (обхода нет и не будет).
- Реальный in-game E2E не подтверждён до конца в этом чате: запуск/сборка/конфиги чинились, но пользователь ещё не подтвердил успешное выполнение задачи “добудь 4 бревна” после фикса модели.
- **Текущая ошибка НЕ закрыта:** после переключения на Groq пользователь сообщил, что ошибка всё ещё сохраняется (нужно снять точный текст ошибки/лога после перезапуска на `new7` + обновлённом конфиге).
- Не проверялись полноценно: добыча/крафт/контейнеры/строительство/бой/TFMG(Create/TFMG совместимость) в реальном геймплее.
- DNS на ПК был сломан (`openrouter.ai` резолвился в `0.0.0.0` через локальный DNS). Для OpenRouter это ломало доступ; Groq сейчас работает. При проблемах сети проверить DNS/VPN.

## Безопасность (сделать обязательно)
- **Перевыпустить Groq API key** — текущий ключ засветился в переписке/логах.
- После перевыпуска заменить `api_key=` в:
  - `C:\Users\BuninSil\AppData\Roaming\.tlauncher\legacy\Minecraft\game\config\nexusbuddy.properties`
  - `C:\Users\BuninSil\AppData\Local\NexusBuddy\second-client\game\config\nexusbuddy-client.properties` (тут ключа нет, но токен bridge тоже приватный)
- Не коммитить реальные `nexusbuddy.properties` с ключом.

## Что делать дальше (следующие шаги)
1. Перезапустить игру с `NexusBuddy_new7.exe` и проверить задачу: `Нексус Добудь 4 бревна`.
2. Если AI отвечает, но бот не действует — смотреть `logs/latest.log` и `config/nexusbuddy-errors.log`.
3. Проверить панель с телефона по LAN (порт 18765, firewall может спросить).
4. Добавить в UI/чат понятный вывод текущего endpoint/model (без ключа) для диагностики.
5. Довести сценарии приёмки: walk/mine/place/craft/container/chat command/stop.
6. Для полного “1 клик без TLauncher” — исследовать запуск через Prism/MultiMC-совместимый инстанс или точный лаунчерный bootstrap NeoForge без JPMS-конфликта модпака.
7. Для TFMG/модпака: отдельная проверка на чистом профиле и на полном модпаке; фиксировать реальные несовместимости, не хардкодить рецепты.

## Где смотреть ошибки
- Minecraft: `C:\Users\BuninSil\AppData\Roaming\.tlauncher\legacy\Minecraft\game\logs\latest.log`
- Изолированная копия: `C:\Users\BuninSil\AppData\Local\NexusBuddy\second-client\game\logs\latest.log`
- Nexus ошибки: `...\game\config\nexusbuddy-errors.log`
- Лаунчер: `C:\Users\BuninSil\AppData\Local\NexusBuddy\launcher.log`
