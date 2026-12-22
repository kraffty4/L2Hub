# Корректно останавливает MariaDB L2Hub. Чужую базу на том же порту не трогает.

. "$PSScriptRoot\_common.ps1"

Assert-OurDb
if (-not $DbUp) { return }
& "$MariaBin\mariadb-admin.exe" "--defaults-extra-file=$ClientCnf" shutdown
if ($LASTEXITCODE -eq 0) { 'MariaDB остановлена' }
