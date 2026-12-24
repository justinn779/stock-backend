<#
.SYNOPSIS
  打包：把 React build 包進 Spring Boot jar（-Stage jar），QA 通過後再做成部署檔（-Stage release）。
.DESCRIPTION
  jar     → dist/<Id>/app.jar 與 build-info.json（兩邊的 commit、SHA-256）
  release → release/stock-<Id>-<commit>.zip。直接使用 QA 測過的 jar，不重新 build，並核對 SHA-256。
  Windows PowerShell 與 Linux 的 pwsh（GitHub Actions）都能執行，路徑一律用 /。
#>
param(
    [Parameter(Mandatory = $true)][ValidateSet("jar", "release")][string]$Stage,
    [Parameter(Mandatory = $true)][ValidatePattern("^[A-Za-z0-9._-]+$")][string]$Id,
    [string]$TestedSha256,
    [string]$FrontendRepo,
    [switch]$AllowDirty,
    # CI 用：單元測試已經在 PR 檢查跑過，打包時不再跑
    [switch]$SkipTests
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
if (-not $FrontendRepo) { $FrontendRepo = Join-Path (Split-Path -Parent $root) "stock" }
$dist = Join-Path $root "dist/$Id"
# Windows 用 mvnw.cmd，Linux 用 mvnw（git 裡沒有執行權限，用 sh 執行）
$onWindows = [System.IO.Path]::DirectorySeparatorChar -eq [char]92
# 不包成函式：Windows PowerShell 把陣列轉交給函式再傳給外部程式時，會弄壞 -DskipTests 這類參數；
# 空陣列一定要宣告成 [string[]]，否則 if 傳回 $null，展開後會多出一個空字串參數
$mvnw = if ($onWindows) { Join-Path $root "mvnw.cmd" } else { "sh" }
[string[]]$mvnwPre = if ($onWindows) { @() } else { @(Join-Path $root "mvnw") }
$jar = Join-Path $dist "app.jar"
$infoPath = Join-Path $dist "build-info.json"

function Invoke-Checked([string]$what, [scriptblock]$command) {
    # npm、mvn 會把警告寫到 stderr，只用 exit code 判斷成敗
    $ErrorActionPreference = "Continue"
    & $command | Out-Host
    if ($LASTEXITCODE -ne 0) { throw "$what 失敗（exit $LASTEXITCODE）" }
}

# $scope：只檢查會進到 jar 的範圍，前端 repo 裡的測試或其他檔案不影響打包
function Get-RepoInfo([string]$path, [string]$scope = ".") {
    $dirty = git -C $path status --porcelain -- $scope
    if ($LASTEXITCODE -ne 0) { throw "$path 不是 git repo" }
    if ($dirty -and -not $AllowDirty) {
        throw "$path 有未提交的變更，打包結果會對不回 commit：`n$($dirty -join "`n")"
    }
    [ordered]@{
        branch = "$(git -C $path branch --show-current)"
        commit = "$(git -C $path rev-parse HEAD)"
        dirty  = [bool]$dirty
    }
}

function Write-Utf8([string]$path, [string]$text) {
    [System.IO.File]::WriteAllText($path, $text, (New-Object System.Text.UTF8Encoding($false)))
}

if ($Stage -eq "jar") {
    if (-not (Test-Path (Join-Path $FrontendRepo "frontend/package.json"))) { throw "找不到前端 repo：$FrontendRepo" }
    $FrontendRepo = (Resolve-Path $FrontendRepo).Path
    $frontend = Get-RepoInfo $FrontendRepo "frontend"
    $backend = Get-RepoInfo $root

    if ($env:JAVA17_HOME) { $env:JAVA_HOME = $env:JAVA17_HOME }
    if (-not $env:JAVA_HOME) { throw "請設定 JAVA17_HOME 或 JAVA_HOME 為 JDK 17 的路徑" }

    Push-Location (Join-Path $FrontendRepo "frontend")
    try {
        Invoke-Checked "npm ci" { npm ci }
        Invoke-Checked "React build" { npm run build:jar }
    }
    finally { Pop-Location }

    Push-Location $root
    try {
        Invoke-Checked "mvn clean" { & $mvnw @mvnwPre -q clean }
        # 放進 target/classes/static，Spring Boot 就會直接提供這些檔案；
        # clean 會清掉，所以不會混到舊的前端，也不會弄髒原始碼目錄。
        $static = Join-Path $root "target/classes/static"
        New-Item -ItemType Directory -Force $static | Out-Null
        Copy-Item (Join-Path $FrontendRepo "frontend/dist-jar/*") $static -Recurse
        [string[]]$skip = if ($SkipTests) { @("-DskipTests") } else { @() }
        Invoke-Checked "mvn package" { & $mvnw @mvnwPre -q package @skip }
    }
    finally { Pop-Location }

    $built = @(Get-ChildItem (Join-Path $root "target/*.jar"))
    if ($built.Count -ne 1) { throw "預期 target 裡剛好一個 jar，實際 $($built.Count) 個" }
    New-Item -ItemType Directory -Force $dist | Out-Null
    Copy-Item $built[0].FullName $jar -Force
    $sha = (Get-FileHash $jar -Algorithm SHA256).Hash
    $info = [ordered]@{
        id = $Id; sha256 = $sha; builtAt = (Get-Date -Format "yyyy-MM-ddTHH:mm:sszzz")
        frontend = $frontend; backend = $backend
    }
    Write-Utf8 $infoPath ($info | ConvertTo-Json)
    Write-Host "jar：$jar"
    Write-Host "SHA-256：$sha"
    exit 0
}

# release
if (-not $TestedSha256) { throw "請用 -TestedSha256 傳入 QA 報告裡的 SHA-256" }
if (-not (Test-Path $jar)) { throw "找不到 $jar，請先執行 -Stage jar 並通過 QA" }
$sha = (Get-FileHash $jar -Algorithm SHA256).Hash
if ($sha -ne $TestedSha256) { throw "jar 不是 QA 測過的那一份。QA：$TestedSha256，目前：$sha" }
$info = Get-Content $infoPath -Raw -Encoding UTF8 | ConvertFrom-Json
if ($info.sha256 -ne $sha) { throw "build-info.json 和 jar 對不上，請重新打包並重測" }
if (($info.frontend.dirty -or $info.backend.dirty) -and -not $AllowDirty) { throw "這個 jar 是用未提交的變更打包的，不能當部署檔" }

git -C $root rev-parse --verify --quiet origin/main | Out-Null
if ($LASTEXITCODE -ne 0) { throw "找不到 origin/main，無法列出 migration" }
$migrations = @(git -C $root diff --name-only "origin/main...$($info.backend.commit)" -- src/main/resources/db/migration)
if ($LASTEXITCODE -ne 0) { throw "列出 migration 失敗" }
$migrationText = if ($migrations) { ($migrations | ForEach-Object { "- ``$(Split-Path -Leaf $_)``" }) -join "`n" } else { "無" }

$name = "stock-$Id-$($info.backend.commit.Substring(0, 7))"
$out = Join-Path $root "release/$name"
if (Test-Path $out) { Remove-Item $out -Recurse -Force }
New-Item -ItemType Directory -Force $out | Out-Null
Copy-Item $jar, $infoPath $out
Copy-Item (Join-Path $root "deploy/*") $out -Recurse
$doc = Join-Path $out "DEPLOY.md"
$text = [System.IO.File]::ReadAllText($doc)
$text = $text.Replace("{{ID}}", $Id).Replace("{{SHA256}}", $sha).Replace("{{MIGRATIONS}}", $migrationText)
$text = $text.Replace("{{FRONTEND}}", "$($info.frontend.branch) @ $($info.frontend.commit)").Replace("{{BACKEND}}", "$($info.backend.branch) @ $($info.backend.commit)")
Write-Utf8 $doc $text

$zip = "$out.zip"
if (Test-Path $zip) { Remove-Item $zip -Force }
Compress-Archive -Path (Join-Path $out "*") -DestinationPath $zip
Write-Host "部署檔：$zip"
Write-Host "Migration：$($migrations.Count) 個"
