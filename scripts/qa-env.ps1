<#
.SYNOPSIS
  QA 的 Docker 測試環境：全新的 PostgreSQL 加上打包好的 jar（含 React），http://localhost:18080
.EXAMPLE
  scripts/qa-env.ps1 -Action up -Id 003 -Sha256 <PM 給的 SHA-256>
  scripts/qa-env.ps1 -Action logs
  scripts/qa-env.ps1 -Action down
#>
param(
    [Parameter(Mandatory = $true)][ValidateSet("up", "logs", "down")][string]$Action,
    [string]$Id,
    [string]$Sha256
)

# docker 會把進度寫到 stderr，所以不用 Stop，改檢查 exit code
$ErrorActionPreference = "Continue"
$root = Split-Path -Parent $PSScriptRoot
$compose = Join-Path $root "docker-compose.qa.yml"
$url = "http://localhost:18080"
if (-not $env:QA_JAR_DIR) { $env:QA_JAR_DIR = $root } # logs、down 用不到，但 compose 需要有值

if ($Action -eq "logs") { docker compose -f $compose logs --no-color app; exit $LASTEXITCODE }
if ($Action -eq "down") { docker compose -f $compose down -v; exit $LASTEXITCODE }

if (-not $Id -or -not $Sha256) { Write-Host "up 需要 -Id 和 -Sha256" -ForegroundColor Red; exit 1 }
$dir = Join-Path $root "dist\$Id"
$jar = Join-Path $dir "app.jar"
if (-not (Test-Path $jar)) { Write-Host "找不到 $jar，請 Back 先執行 package.ps1 -Stage jar" -ForegroundColor Red; exit 1 }
$actual = (Get-FileHash $jar -Algorithm SHA256).Hash
if ($actual -ne $Sha256) { Write-Host "jar 的 SHA-256 不符。預期 $Sha256，實際 $actual" -ForegroundColor Red; exit 1 }

docker info *> $null
if ($LASTEXITCODE -ne 0) { Write-Host "Docker 沒有啟動，請先開啟 Docker Desktop" -ForegroundColor Red; exit 1 }

$env:QA_JAR_DIR = $dir
docker compose -f $compose down -v
docker compose -f $compose up -d
if ($LASTEXITCODE -ne 0) { exit 1 }

Write-Host "等待服務啟動..."
$deadline = (Get-Date).AddMinutes(3)
while ((Get-Date) -lt $deadline) {
    try {
        $api = Invoke-WebRequest "$url/api/symbols" -UseBasicParsing -TimeoutSec 5
        $web = Invoke-WebRequest "$url/" -UseBasicParsing -TimeoutSec 5
        if ($api.StatusCode -eq 200 -and $web.Content -match 'id="root"') {
            Write-Host "測試環境已就緒：$url" -ForegroundColor Green
            exit 0
        }
    }
    catch { }
    Start-Sleep -Seconds 3
}
Write-Host "3 分鐘內沒有就緒，最後的 log：" -ForegroundColor Red
docker compose -f $compose logs --no-color --tail 60 app
exit 1
