<#
.SYNOPSIS
  確認四個報價來源的權限和欄位。只讀取，不寫檔、不改設定，也不會印出金鑰。
.DESCRIPTION
  從環境變數讀 FUGLE_API_KEY、ALPACA_API_KEY_ID、ALPACA_API_SECRET_KEY，沒有設定的會列出來並略過。
  只印 HTTP 狀態、欄位名稱、價格和時間；失敗時只印狀態碼或錯誤類型，不印網址和回應內容。

  執行時間（台北）：
  - 台股盤中 09:05～13:25：確認富果的成交價和基準價。
  - 台股收盤後 13:40～隔天 08:00：確認收盤價。
  - 美股：任何時間都能確認權限和欄位。盤中延遲不必在這裡測，部署後看後端紀錄。
.EXAMPLE
  powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts\check-quote-sources.ps1
#>
$ErrorActionPreference = "Stop"
$ProgressPreference = "SilentlyContinue"
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
$twCodes = @("2330", "0050", "6488") # 6488 是上櫃
$usCodes = @("AAPL", "NVDA")
$taipei = [TimeZoneInfo]::FindSystemTimeZoneById("Taipei Standard Time")

# 和後端相同的瀏覽器 User-Agent。MIS 盤中會讓 PowerShell 預設的 User-Agent 等一分鐘以上才回應
$browser = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"

function Get-Json([string]$label, [string]$url, [hashtable]$headers = @{}) {
    try {
        $response = Invoke-WebRequest $url -Headers $headers -UserAgent $browser -UseBasicParsing -TimeoutSec 10
        Write-Host "[$label] HTTP $($response.StatusCode)" -ForegroundColor Green
        return $response.Content | ConvertFrom-Json
    }
    catch {
        # 錯誤訊息可能帶有網址，只印狀態碼或類型
        $reply = $_.Exception.Response
        $reason = if ($reply) { "HTTP $([int]$reply.StatusCode)" } else { "$($_.Exception.GetType().Name)（$($_.Exception.Status)）" }
        Write-Host "[$label] 失敗：$reason" -ForegroundColor Red
        return $null
    }
}

function Get-Fields($object) {
    if ($null -eq $object) { return "（沒有）" }
    return ($object.PSObject.Properties.Name -join ", ")
}

function Format-Epoch($value, [long]$perSecond = 1) {
    if (-not $value) { return "（沒有）" }
    $utc = [DateTimeOffset]::FromUnixTimeSeconds([long][Math]::Floor([decimal]$value / $perSecond))
    return [TimeZoneInfo]::ConvertTime($utc, $taipei).ToString("yyyy-MM-dd HH:mm:ss")
}

function Format-Value($value) { if ($null -eq $value -or "$value" -eq "") { "（沒有）" } else { "$value" } }

Write-Host "執行時間（台北）：$([TimeZoneInfo]::ConvertTime([DateTimeOffset]::Now, $taipei).ToString('yyyy-MM-dd HH:mm:ss'))"
# 依序找這個視窗（Process）、使用者（User）、電腦（Machine）的環境變數。
# 用 SetEnvironmentVariable(..., "User") 或系統設定加上的變數，要開新視窗才會出現在 Process，所以另外查。
$secrets = @{}
$missing = @()
foreach ($name in @("FUGLE_API_KEY", "ALPACA_API_KEY_ID", "ALPACA_API_SECRET_KEY")) {
    $found = $null
    foreach ($scope in @("Process", "User", "Machine")) {
        $value = [Environment]::GetEnvironmentVariable($name, $scope)
        if ($null -ne $value -and $value.Trim() -ne "") { $found = $scope; $secrets[$name] = $value.Trim(); break }
        if ($null -ne $value) { Write-Host "$name 在 $scope 有設定，但值是空的" -ForegroundColor Yellow }
    }
    if ($found) { Write-Host "$name：已設定（$found，長度 $($secrets[$name].Length)）" }
    else {
        $missing += $name
        Write-Host "沒有設定環境變數 $name。如果是用 `$$name = ... 設定的，那是 PowerShell 變數，請改成 `$env:$name = ..." -ForegroundColor Yellow
    }
}

Write-Host "`n== 台股：證交所 MIS（不需要金鑰）=="
$channels = ($twCodes | ForEach-Object { "tse_$_.tw", "otc_$_.tw" }) -join "%7C"
$mis = Get-Json "MIS" "https://mis.twse.com.tw/stock/api/getStockInfo.jsp?ex_ch=$channels&json=1&delay=0"
foreach ($row in @($mis.msgArray | Where-Object { $_.c })) {
    Write-Host ("  {0}：日期 {1}  z={2} (t={3})  trade.z={4} (trade.t={5})  y={6}" -f $row.c, $row.d, (Format-Value $row.z),
        (Format-Value $row.t), (Format-Value $row.trade.z), (Format-Value $row.trade.t), (Format-Value $row.y))
}

Write-Host "`n== 台股：富果 =="
if (@($missing) -contains "FUGLE_API_KEY") { Write-Host "略過：缺 FUGLE_API_KEY" -ForegroundColor Yellow }
else {
    foreach ($code in $twCodes) {
        $quote = Get-Json "富果 $code" "https://api.fugle.tw/marketdata/v1.0/stock/intraday/quote/$code" @{ "X-API-KEY" = $secrets["FUGLE_API_KEY"] }
        if ($null -eq $quote) { continue }
        Write-Host "  日期 $(Format-Value $quote.date)  基準 referencePrice=$(Format-Value $quote.referencePrice)  previousClose=$(Format-Value $quote.previousClose)"
        Write-Host "  成交 lastTrade.price=$(Format-Value $quote.lastTrade.price)  時間 $(Format-Epoch $quote.lastTrade.time 1000000)"
        Write-Host "  closePrice=$(Format-Value $quote.closePrice)  時間 $(Format-Epoch $quote.closeTime 1000000)  lastPrice=$(Format-Value $quote.lastPrice)"
        Write-Host "  欄位：$(Get-Fields $quote)"
        Write-Host "  lastTrade 欄位：$(Get-Fields $quote.lastTrade)"
    }
}

Write-Host "`n== 美股：Yahoo（不需要金鑰）=="
foreach ($code in $usCodes) {
    $chart = Get-Json "Yahoo $code" "https://query1.finance.yahoo.com/v8/finance/chart/$code"
    if ($null -eq $chart) { continue }
    $meta = $chart.chart.result[0].meta
    Write-Host "  價格 $(Format-Value $meta.regularMarketPrice)  時間（台北）$(Format-Epoch $meta.regularMarketTime)  previousClose=$(Format-Value $meta.previousClose)"
}

Write-Host "`n== 美股：Alpaca =="
# 只缺一個時 $missing 是字串，-like 會回傳 True/False，所以先包成陣列
$alpacaMissing = @(@($missing) | Where-Object { $_ -like "ALPACA_*" })
if ($alpacaMissing.Count -gt 0) { Write-Host "略過：缺 $($alpacaMissing -join '、')" -ForegroundColor Yellow }
else {
    $snapshots = Get-Json "Alpaca" "https://data.alpaca.markets/v2/stocks/snapshots?symbols=$($usCodes -join ',')&feed=iex" @{
        "APCA-API-KEY-ID" = $secrets["ALPACA_API_KEY_ID"]; "APCA-API-SECRET-KEY" = $secrets["ALPACA_API_SECRET_KEY"] }
    if ($snapshots) {
        foreach ($code in $usCodes) {
            $item = $snapshots.$code
            Write-Host "  ${code}：latestTrade.p=$(Format-Value $item.latestTrade.p)  時間（UTC）$(Format-Value $item.latestTrade.t)  欄位：$(Get-Fields $item)"
        }
    }
}
Write-Host "`n完成。以上內容沒有金鑰，可以整段貼給 PM。"
