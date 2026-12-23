<#
.SYNOPSIS
  匯入「我的策略」的範本（007 BE12）：整份取代後端的範本，0～5 份。由 Josh 執行。
.DESCRIPTION
  讀 templates.json（格式見 stock-spec/api.md 的 TemplateInput），請你輸入管理憑證（和 004「策略」的管理憑證相同），
  送到 POST /api/my-strategy/templates。憑證輸入時不顯示，也不存檔、不印出。
  檔案可以是 { "templates": [ ... ] }，也可以直接是範本的清單 [ ... ]。
  任一份不合格，後端會整份拒絕並說明是哪一個欄位，原本的範本不受影響。
  匯入成功後，後端會在背景算好每份範本在 3 萬、10 萬、30 萬、100 萬的試算結果（可能要幾分鐘）。
.PARAMETER BaseUrl
  後端網址，例如 https://<你的服務>.onrender.com（不含 /api）。
.PARAMETER File
  範本檔，預設是 ../stock-spec/requirements/007-my-strategy/templates.json。
.EXAMPLE
  powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts\import-templates.ps1 -BaseUrl https://example.onrender.com
#>
param(
    [Parameter(Mandatory = $true)][string]$BaseUrl,
    [string]$File = (Join-Path $PSScriptRoot "..\..\stock-spec\requirements\007-my-strategy\templates.json")
)
$ErrorActionPreference = "Stop"
$ProgressPreference = "SilentlyContinue"
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

if (-not (Test-Path $File)) {
    Write-Host "找不到範本檔：$File" -ForegroundColor Red
    exit 1
}
$raw = [IO.File]::ReadAllText((Resolve-Path $File), [Text.Encoding]::UTF8).Trim()
if ($raw.StartsWith("[")) {
    $raw = '{"templates":' + $raw + '}'
}
try {
    $parsed = $raw | ConvertFrom-Json
}
catch {
    Write-Host "範本檔不是正確的 JSON：$($_.Exception.Message)" -ForegroundColor Red
    exit 1
}
$count = @($parsed.templates).Count
Write-Host "範本檔有 $count 份：$(@($parsed.templates | ForEach-Object { $_.id }) -join '、')"

$secure = Read-Host "請輸入管理憑證（不會顯示）" -AsSecureString
$bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
try {
    $token = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr)
}
finally {
    [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
}

$url = $BaseUrl.TrimEnd("/") + "/api/my-strategy/templates"
$body = [Text.Encoding]::UTF8.GetBytes($raw)
try {
    $response = Invoke-WebRequest $url -Method Post -Body $body -ContentType "application/json; charset=utf-8" `
        -Headers @{ Authorization = "Bearer $token" } -UseBasicParsing -TimeoutSec 120
    $result = [Text.Encoding]::UTF8.GetString($response.RawContentStream.ToArray()) | ConvertFrom-Json
    Write-Host "匯入成功：$(@($result.templates).Count) 份範本。結果會在背景算好，稍後到網頁確認。" -ForegroundColor Green
}
catch {
    $reply = $_.Exception.Response
    if (-not $reply) {
        Write-Host "連不到後端（$($_.Exception.GetType().Name)），請確認網址，或等後端醒來後再試。" -ForegroundColor Red
        exit 1
    }
    $status = [int]$reply.StatusCode
    $text = ""
    try {
        $reader = New-Object IO.StreamReader($reply.GetResponseStream(), [Text.Encoding]::UTF8)
        $text = $reader.ReadToEnd()
    }
    catch { }
    if ($status -eq 401) {
        Write-Host "HTTP 401：管理憑證不對，或後端沒有設定管理憑證。沒有做任何變更。" -ForegroundColor Red
    }
    elseif ($status -eq 400 -and $text) {
        $err = $text | ConvertFrom-Json
        Write-Host "HTTP 400：$($err.message)（欄位 $($err.field)）。整份沒有匯入，原本的範本不受影響。" -ForegroundColor Red
    }
    else {
        Write-Host "HTTP $status：匯入失敗。" -ForegroundColor Red
    }
    exit 1
}
finally {
    $token = $null
}
