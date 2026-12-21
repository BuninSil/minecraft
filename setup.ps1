$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$gameMods = Join-Path $env:APPDATA '.tlauncher\legacy\Minecraft\game\mods'
$gameCfg  = Join-Path $env:APPDATA '.tlauncher\legacy\Minecraft\game\config'
$jar = Join-Path $root 'dist\nexusbuddy-0.1.0.jar'
$srcJar = Join-Path $root 'build\libs\nexusbuddy-0.1.0.jar'
if (Test-Path $srcJar) { Copy-Item $srcJar $jar -Force }
if (!(Test-Path $jar)) { throw "Не найден jar: $jar. Сначала собери проект." }

New-Item -ItemType Directory -Force -Path $gameMods | Out-Null
New-Item -ItemType Directory -Force -Path $gameCfg | Out-Null
Get-ChildItem $gameMods -Filter 'nexusbuddy-*.jar' -ErrorAction SilentlyContinue | Remove-Item -Force
Copy-Item $jar (Join-Path $gameMods 'nexusbuddy-0.1.0.jar') -Force
Write-Host "Мод установлен: $gameMods\nexusbuddy-0.1.0.jar"

# Ensure client config exists
$clientCfg = Join-Path $gameCfg 'nexusbuddy-client.properties'
if (!(Test-Path $clientCfg)) {
@"
pairing_token=
bridge_port=18765
bridge_bind=127.0.0.1
auto_start_bridge=true
"@ | Set-Content -Encoding UTF8 $clientCfg
  Write-Host "Создан config: $clientCfg"
}

# Project-local OpenCode MCP config already exists as opencode.jsonc
Write-Host ""
Write-Host "Готово."
Write-Host "1) Запусти Minecraft (NeoForge 1.21.1) с этим модом."
Write-Host "2) Открой OpenCode в папке проекта: $root"
Write-Host "3) OpenCode увидит MCP сервер nexus-buddy из opencode.jsonc."
Write-Host "4) Проверь: попроси OpenCode вызвать tool nexus_diagnose / get_player_state."
Write-Host ""
Write-Host "Если OpenCode открыт не в этой папке, добавь MCP глобально:"
Write-Host "  opencode mcp add nexus-buddy --global -- python `"$root\mcp_server.py`""
