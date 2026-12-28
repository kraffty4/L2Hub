# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
# Корректно останавливает MariaDB L2Hub. Чужую базу на том же порту не трогает.

. "$PSScriptRoot\_common.ps1"

Assert-OurDb
if (-not $DbUp) { return }
& "$MariaBin\mariadb-admin.exe" "--defaults-extra-file=$ClientCnf" shutdown
if ($LASTEXITCODE -eq 0) { 'MariaDB остановлена' }
