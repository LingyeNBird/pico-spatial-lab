<#
把 WSL 里构建好的 APK 复制到本项目下的相对目录（默认 apk\），文件名用工程名，例如 apk\huabi.apk。

用法（在项目根目录或任意位置运行都可以）:
  tools\fetch-apk.cmd                         用已保存的设置拉取全部 APK
  tools\fetch-apk.cmd huabi                   只拉名字里带 huabi 的
  tools\fetch-apk.cmd -WslRoot <路径>         指定并保存 WSL 里的项目根目录，例如
                                              \\wsl.localhost\<发行版>\home\<用户>\app\pico
  tools\fetch-apk.cmd -Out <相对路径>         指定并保存输出目录（相对项目根目录）
设置保存在 tools\fetch-apk.cfg（不入库）。
#>
param(
    [Parameter(Position = 0)][string]$Filter,
    [string]$WslRoot,
    [string]$Out
)
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$cfgPath = Join-Path $PSScriptRoot 'fetch-apk.cfg'

# 读取设置
$cfg = @{}
if (Test-Path -LiteralPath $cfgPath) {
    foreach ($line in Get-Content -LiteralPath $cfgPath -Encoding UTF8) {
        if ($line -match '^\s*([^=#]+?)\s*=\s*(.*)$') { $cfg[$Matches[1]] = $Matches[2].Trim() }
    }
}
$changed = $false
if ($WslRoot) { $cfg['wsl_root'] = $WslRoot.TrimEnd('\', '/'); $changed = $true }
if ($Out) {
    if ([IO.Path]::IsPathRooted($Out)) { throw "-Out 必须是相对项目根目录的路径，例如 apk 或 out\apk" }
    $cfg['out'] = $Out.TrimEnd('\', '/'); $changed = $true
}
if (-not $cfg['out']) { $cfg['out'] = 'apk' }
if ($changed) {
    $cfg.GetEnumerator() | Sort-Object Name | ForEach-Object { "$($_.Name)=$($_.Value)" } | Set-Content -LiteralPath $cfgPath -Encoding UTF8
    Write-Host "已保存设置: $cfgPath"
}
if (-not $cfg['wsl_root']) {
    throw "还没指定 WSL 项目路径。第一次请运行: tools\fetch-apk.cmd -WslRoot \\wsl.localhost\<发行版>\<项目路径>"
}
$root = $cfg['wsl_root']
if (-not (Test-Path -LiteralPath $root)) { throw "访问不到 WSL 路径: $root（WSL 是否在运行？路径是否正确？）" }

$dest = Join-Path $projectRoot $cfg['out']
New-Item -ItemType Directory -Force -Path $dest | Out-Null

# 在 <root>\<工程> 和 <root>\<目录>\<工程> 两层里找 app\build\outputs\apk\debug\*.apk
$rel = 'app\build\outputs\apk\debug'
$candidates = @()
foreach ($d in Get-ChildItem -LiteralPath $root -Directory -ErrorAction SilentlyContinue) {
    $candidates += $d
    $candidates += Get-ChildItem -LiteralPath $d.FullName -Directory -ErrorAction SilentlyContinue
}

$found = 0
$copied = 0
foreach ($d in $candidates) {
    $apkDir = Join-Path $d.FullName $rel
    if (-not (Test-Path -LiteralPath $apkDir)) { continue }
    $apk = Get-ChildItem -LiteralPath $apkDir -Filter '*.apk' | Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if (-not $apk) { continue }
    $name = $d.Name
    if ($Filter -and ($name -notlike "*$Filter*")) { continue }
    $found++
    $target = Join-Path $dest "$name.apk"
    $old = Get-Item -LiteralPath $target -ErrorAction SilentlyContinue
    if ($old -and ($old.LastWriteTime -ge $apk.LastWriteTime) -and ($old.Length -eq $apk.Length)) {
        Write-Host ("  {0,-16} 没有变化  ({1:MM-dd HH:mm})" -f $name, $apk.LastWriteTime)
        continue
    }
    Copy-Item -LiteralPath $apk.FullName -Destination $target -Force
    (Get-Item -LiteralPath $target).LastWriteTime = $apk.LastWriteTime
    $copied++
    Write-Host ("  {0,-16} 已更新    ({1:MM-dd HH:mm}, {2:N1} MB)" -f $name, $apk.LastWriteTime, ($apk.Length / 1MB))
}

if ($found -eq 0) {
    Write-Host "没找到 APK（在 $root 下的 *\$rel 或 *\*\$rel）"
} else {
    Write-Host "共 $found 个，更新 $copied 个 -> $dest"
}
