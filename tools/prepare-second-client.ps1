param(
    [Parameter(Mandatory = $true)]
    [string]$TargetGameDir
)

$ErrorActionPreference = "Stop"

$SourceMods = Join-Path $env:APPDATA "TLauncher\legacy\Minecraft\game\mods"
$TargetMods = Join-Path $TargetGameDir "mods"

if (-not (Test-Path -LiteralPath $SourceMods -PathType Container)) {
    throw "Не найдена исходная папка модов: $SourceMods"
}

if (-not (Test-Path -LiteralPath $TargetGameDir -PathType Container)) {
    throw "Папка второго клиента не существует: $TargetGameDir. Сначала создай отдельную игровую папку/сборку в лаунчере."
}

New-Item -ItemType Directory -Force -Path $TargetMods | Out-Null

# Copy the complete mods directory, including nested folders. Original files are never modified.
& robocopy $SourceMods $TargetMods /E /COPY:DAT /DCOPY:DAT /R:2 /W:1
$code = $LASTEXITCODE

# Robocopy codes 0..7 are successful copy/compare outcomes.
if ($code -ge 8) {
    throw "Копирование модов завершилось ошибкой robocopy (код $code)."
}

Write-Host ""
Write-Host "Готово. Моды скопированы:"
Write-Host "  Из:  $SourceMods"
Write-Host "  В:   $TargetMods"
Write-Host "Исходная папка не изменялась."
Write-Host "Проверь, что второй клиент использует ту же версию Minecraft и NeoForge."
