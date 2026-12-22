<#
.SYNOPSIS
  QA 的 Docker 測試環境：全新的 PostgreSQL 加上打包好的 jar（含 React），http://localhost:18080
.DESCRIPTION
  加上 -Fixtures 就是固定資料模式：所有外部來源改連假服務（控制介面 http://localhost:18081），
  並用 -Now 指定程式認定的現在時間。資料格式見 README「固定資料模式」。
.EXAMPLE
  scripts/qa-env.ps1 -Action up -Id 003 -Sha256 <PM 給的 SHA-256>
  scripts/qa-env.ps1 -Action up -Id 003 -Sha256 <SHA-256> -Fixtures qa/fixtures-example -Now 2026-12-14T22:07
  scripts/qa-env.ps1 -Action time -Now 2026-12-15T22:07
  scripts/qa-env.ps1 -Action logs
  scripts/qa-env.ps1 -Action down
#>
param(
    [Parameter(Mandatory = $true)][ValidateSet("up", "time", "logs", "down")][string]$Action,
    [string]$Id,
    [string]$Sha256,
    [string]$Fixtures,
    [ValidatePattern("^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(:\d{2})?$")][string]$Now
)

# docker 會把進度寫到 stderr，所以不用 Stop，改檢查 exit code
$ErrorActionPreference = "Continue"
$root = Split-Path -Parent $PSScriptRoot
$compose = Join-Path $root "docker-compose.qa.yml"
$fixturesCompose = Join-Path $root "docker-compose.qa.fixtures.yml"
$statePath = Join-Path $root "dist\.qa-env.json" # 記住固定資料模式的設定，-Action time 會用到
$url = "http://localhost:18080"
# 固定資料模式可以用這些環境變數調整設定。up 時記下來，time 重啟後繼續使用；time 時另外設定的優先
$settingNames = @(
    "QA_RETRY_DELAYS", "QA_STALE_AFTER", "QA_SCHEDULER_ENABLED", "STOCKWASH_FIXED_NOW_TICKS", "QA_KEEPALIVE_URL", "QA_KEEPALIVE_INTERVAL",
    "STOCKWASH_STRATEGY_BACKTEST_DAYS", "STOCKWASH_STRATEGY_VALIDATION_DAYS",
    "STOCKWASH_STRATEGY_MIN_TUNING_TRADES", "STOCKWASH_STRATEGY_MIN_VALIDATION_TRADES",
    "STOCKWASH_STRATEGY_ROLLBACK_MIN_RESULTS", "STOCKWASH_STRATEGY_COST_PCT"
)

function Stop-WithError([string]$message) { Write-Host $message -ForegroundColor Red; exit 1 }

function Save-State([string]$jarDir, [string]$fixturesDir) {
    $settings = @{}
    foreach ($name in $settingNames) {
        $value = [Environment]::GetEnvironmentVariable($name)
        if ($value) { $settings[$name] = $value }
    }
    @{ jarDir = $jarDir; fixtures = $fixturesDir; settings = $settings } | ConvertTo-Json |
        Set-Content $statePath -Encoding UTF8
}

function Wait-Ready([string[]]$files) {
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
    docker compose @files logs --no-color --tail 60
    exit 1
}

# logs、down 用不到，但 compose 需要有值
if (-not $env:QA_JAR_DIR) { $env:QA_JAR_DIR = $root }
if ($Action -eq "logs") { docker compose -f $compose logs --no-color app; exit $LASTEXITCODE }
if ($Action -eq "down") {
    docker compose -f $compose down -v --remove-orphans
    $code = $LASTEXITCODE
    if (Test-Path $statePath) { Remove-Item $statePath }
    exit $code
}

if ($Action -eq "time") {
    if (-not $Now) { Stop-WithError "time 需要 -Now，例如 2026-12-15T22:07" }
    if (-not (Test-Path $statePath)) { Stop-WithError "目前不是固定資料模式，請先用 -Action up … -Fixtures <資料夾> 啟動" }
    $state = Get-Content $statePath -Raw -Encoding UTF8 | ConvertFrom-Json
    $env:QA_JAR_DIR = $state.jarDir
    $env:QA_FIXTURES_DIR = $state.fixtures
    $env:QA_FIXED_NOW = $Now
    foreach ($name in $settingNames) {
        if (-not [Environment]::GetEnvironmentVariable($name) -and $state.settings.$name) {
            [Environment]::SetEnvironmentVariable($name, $state.settings.$name)
        }
    }
    Save-State $state.jarDir $state.fixtures
    $files = @("-f", $compose, "-f", $fixturesCompose)
    # 只重建 app，資料庫和假服務都保留
    docker compose @files up -d --no-deps app
    if ($LASTEXITCODE -ne 0) { exit 1 }
    Wait-Ready $files
}

if (-not $Id -or -not $Sha256) { Stop-WithError "up 需要 -Id 和 -Sha256" }
if ([bool]$Fixtures -ne [bool]$Now) { Stop-WithError "-Fixtures 和 -Now 要一起使用" }
$dir = Join-Path $root "dist\$Id"
$jar = Join-Path $dir "app.jar"
if (-not (Test-Path $jar)) { Stop-WithError "找不到 $jar，請 Back 先執行 package.ps1 -Stage jar" }
$actual = (Get-FileHash $jar -Algorithm SHA256).Hash
if ($actual -ne $Sha256) { Stop-WithError "jar 的 SHA-256 不符。預期 $Sha256，實際 $actual" }
if ($Fixtures -and -not (Test-Path (Join-Path $Fixtures "stocks.csv"))) { Stop-WithError "$Fixtures 裡沒有 stocks.csv" }

docker info *> $null
if ($LASTEXITCODE -ne 0) { Stop-WithError "Docker 沒有啟動，請先開啟 Docker Desktop" }

$env:QA_JAR_DIR = $dir
docker compose -f $compose down -v --remove-orphans
if (Test-Path $statePath) { Remove-Item $statePath }
$files = @("-f", $compose)
if ($Fixtures) {
    $env:QA_FIXTURES_DIR = (Resolve-Path $Fixtures).Path
    $env:QA_FIXED_NOW = $Now
    $files += @("-f", $fixturesCompose)
    Save-State $dir $env:QA_FIXTURES_DIR
}
docker compose @files up -d
if ($LASTEXITCODE -ne 0) {
    if ($Fixtures) { docker compose @files logs --no-color sources }
    exit 1
}
Wait-Ready $files
