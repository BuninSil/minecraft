@echo off
echo Setting DNS to Cloudflare/Google for active adapters...
powershell -NoProfile -ExecutionPolicy Bypass -Command ^
  "$adapters = Get-NetAdapter | Where-Object {$_.Status -eq 'Up'}; foreach($a in $adapters){ try { Set-DnsClientServerAddress -InterfaceIndex $a.ifIndex -ServerAddresses ('1.1.1.1','8.8.8.8'); Write-Host ('OK: ' + $a.Name) } catch { Write-Host ('ERR: ' + $a.Name + ' ' + $_.Exception.Message) } }; ipconfig /flushdns | Out-Host"
echo.
echo Done. Press any key.
pause >nul
