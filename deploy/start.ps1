# 在正式主機啟動服務：讀取同資料夾的 prod.env，用 prod profile 執行 app.jar。
$ErrorActionPreference = "Stop"
$envFile = Join-Path $PSScriptRoot "prod.env"
if (-not (Test-Path $envFile)) { throw "找不到 prod.env，請複製 prod.env.example 並填入設定" }

foreach ($line in Get-Content $envFile -Encoding UTF8) {
    if ($line -match '^\s*([A-Z0-9_]+)\s*=\s*(.*?)\s*$' -and $Matches[2]) {
        [Environment]::SetEnvironmentVariable($Matches[1], $Matches[2], "Process")
    }
}
$env:SPRING_PROFILES_ACTIVE = "prod"
Set-Location $PSScriptRoot
java -jar (Join-Path $PSScriptRoot "app.jar")
exit $LASTEXITCODE
