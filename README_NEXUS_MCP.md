# Nexus Buddy MCP (управление моим персонажем из OpenCode)

Эта версия управляет **текущим персонажем в уже запущенном Minecraft** (без второго аккаунта и без второго клиента).

## Архитектура
OpenCode -> MCP (локальный `mcp_server.py`) -> локальный HTTP bridge мода NexusBuddy -> Minecraft client -> ваш персонаж.

## Что нужно
- Minecraft NeoForge 1.21.1 (ваша сборка)
- Python (установлен)
- OpenCode
- Мод `nexusbuddy-0.1.0.jar` в папке mods

## Установка (1 раз)
1. Запустить `setup.ps1` из этой папки (установит jar в mods и проверит config).
2. Запустить Minecraft обычным способом.
3. Открыть OpenCode в папке этого проекта (`nexus-buddy`) — в проекте уже есть `opencode.jsonc` с MCP сервером `nexus-buddy`.

Если нужно подключить глобально (не из папки проекта):
```powershell
opencode mcp add nexus-buddy --global -- python "C:\Users\BuninSil\Documents\Проект по умолчанию\nexus-buddy\mcp_server.py"
```

## Проверка
В OpenCode попросить:
- `Проверь подключение к Nexus Buddy` (tool `nexus_diagnose`)
- `Где мой персонаж?` (`get_player_state` / `get_coordinates`)
- `Что у меня в инвентаре?` (`get_inventory`)

## Примеры задач
- «Добудь 2 стака железа» (агент использует инструменты состояния/навигации/добычи/крафта)
- «Положи железо в сундук»
- «Построй ...» (пошагово, с проверкой)
- «Остановись» (`cancel_task` / `stop_movement`)

## Важно
- Bridge слушает только `127.0.0.1` (локально), доступ защищён токеном из `config/nexusbuddy-client.properties`.
- Мод не обходит ограничения сервера и не использует creative/телепорт-читы.
- Автономный high-level режим (`start_task`) использует AI-настройки из `config/nexusbuddy.properties` (если используется). Прямые MCP tools работают без него.

## Логи
- Minecraft: `%APPDATA%\.tlauncher\legacy\Minecraft\game\logs\latest.log`
- NexusBuddy: `%APPDATA%\.tlauncher\legacy\Minecraft\game\config\nexusbuddy-errors.log`
