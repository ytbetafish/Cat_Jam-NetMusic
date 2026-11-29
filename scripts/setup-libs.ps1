param(
    [string]$ModsDir = (Join-Path $env:USERPROFILE ".minecraft\mods")
)

$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $PSScriptRoot
$libs = Join-Path $root "libs"
New-Item -ItemType Directory -Force -Path $libs | Out-Null

function Copy-Required {
    param([string]$Pattern, [string]$TargetName)

    $found = Get-ChildItem -LiteralPath $ModsDir -Filter $Pattern -File | Select-Object -First 1
    if (-not $found) {
        throw "在 '$ModsDir' 里找不到匹配 '$Pattern' 的 jar。请用 -ModsDir 指向装了前置模组的 mods 目录。"
    }

    $target = Join-Path $libs $TargetName
    Copy-Item -LiteralPath $found.FullName -Destination $target -Force
    Write-Host ("已复制: {0} -> libs\{1}" -f $found.Name, $TargetName)
}

Copy-Required "cat_jam-*.jar" "cat_jam-1.3.1.jar"
Copy-Required "netmusic-*.jar" "netmusic-1.5.2.jar"

Write-Host "libs/ 准备完成，可以运行 .\gradlew.bat build"
