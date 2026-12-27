param(
    [switch]$SkipBuild,
    [switch]$Headless,
    [string]$HomeDir,
    [string]$ProfileDir,
    [string]$Session
)
$ErrorActionPreference = 'Stop'
if (($Headless -or $PSBoundParameters.ContainsKey('Session')) -and [string]::IsNullOrWhiteSpace($Session)) {
    throw 'Automation requires a nonblank -Session file path.'
}

# The Windows Java launcher narrows command-line arguments to the system code page.
function ConvertTo-LaevateinnPathArgument([string]$Path) {
    return [Convert]::ToBase64String([Text.UTF8Encoding]::new($false, $true).GetBytes($Path))
}

function Get-LaevateinnLauncherEncoding {
    if ($PSVersionTable.PSEdition -eq 'Desktop') { return [Text.Encoding]::Default }
    return [Text.CodePagesEncodingProvider]::Instance.GetEncoding(0)
}

function ConvertTo-LaevateinnClassPath([string]$ClassPath, [string]$Root) {
    # Java can resolve relative entries from the Unicode working directory without
    # passing the repository name through its narrow Windows command line.
    $ansi = Get-LaevateinnLauncherEncoding
    if ($ClassPath.Equals($ansi.GetString($ansi.GetBytes($ClassPath)))) { return $ClassPath }
    $entries = foreach ($entry in $ClassPath.Split([IO.Path]::PathSeparator)) {
        $path = if ($entry.StartsWith("$Root\", [StringComparison]::OrdinalIgnoreCase)) {
            $entry.Substring($Root.Length + 1)
        } else { $entry }
        if (-not $path.Equals($ansi.GetString($ansi.GetBytes($path)))) {
            try {
                $fs = New-Object -ComObject Scripting.FileSystemObject
                $path = if ([IO.Directory]::Exists($entry)) { $fs.GetFolder($entry).ShortPath }
                        else { $fs.GetFile($entry).ShortPath }
            } catch { $path = $null }
            if (-not $path -or -not $path.Equals($ansi.GetString($ansi.GetBytes($path)))) {
                throw "Java 启动器无法读取依赖路径。请将该依赖移到系统代码页能表示的目录并重新构建。$entry"
            }
        }
        $path
    }
    return $entries -join [IO.Path]::PathSeparator
}

function Get-LaevateinnJvmDirectory([string]$Directory) {
    # JVM properties take effect before main can decode the game paths.
    $ansi = Get-LaevateinnLauncherEncoding
    if ($Directory.Equals($ansi.GetString($ansi.GetBytes($Directory)))) { return $Directory }
    try {
        $short = (New-Object -ComObject Scripting.FileSystemObject).GetFolder($Directory).ShortPath
        if ($short -and $short.Equals($ansi.GetString($ansi.GetBytes($short)))) { return $short }
    } catch {
        # A volume may lack 8.3 names, or scripting support may be unavailable.
    }
    $cacheRoot = $artifactRoot
    if (-not $cacheRoot.Equals($ansi.GetString($ansi.GetBytes($cacheRoot)))) {
        # On a machine without Z: the checkout itself may require Unicode.
        $cacheRoot = Join-Path ([IO.Path]::GetPathRoot($repoRoot)) 'cyan_potion'
    }
    $fallback = Join-Path $cacheRoot ('tmp\laevateinn-jvm-' + [Guid]::NewGuid().ToString('N'))
    Write-Warning "系统代码页无法表示启动目录，Java 缓存改用独立目录 $fallback"
    return $fallback
}

$repoRoot = Split-Path -Parent $PSScriptRoot
$moduleRoot = Join-Path $repoRoot 'src/laevateinn-math-research'
$artifactRoot = if ([IO.Directory]::Exists('Z:\')) { 'Z:\cyan_potion' } else { Join-Path $moduleRoot 'target' }
function Test-LaevateinnOutputDirectory([string]$Directory) {
    if ($Directory -notmatch '^[A-Za-z]:[\\/]') { return $false }
    $full = [IO.Path]::GetFullPath($Directory).TrimEnd('\')
    return $full -match '^[A-Za-z]:\\cyan_potion\\' -or
        $full.StartsWith("$repoRoot\", [StringComparison]::OrdinalIgnoreCase)
}

$javaTmp = Join-Path $artifactRoot 'tmp\laevateinn-run'
foreach ($candidate in $env:TEMP, $env:TMP, $env:TMPDIR) {
    if (Test-LaevateinnOutputDirectory $candidate) {
        $javaTmp = [IO.Path]::GetFullPath($candidate)
        break
    }
}
. (Join-Path $PSScriptRoot 'runtime-classpath.ps1')
$java = Get-RuntimeJavaCommand
if (-not (Get-Command -Name $java -CommandType Application -ErrorAction SilentlyContinue)) {
    throw '找不到 Java。请把 Temurin 25 安装到仓库的 .jdk/temurin-25，或将 JAVA_HOME 指向有效的 JDK 目录。'
}
$javaArgs = @('-Djava.net.useSystemProxies=true')
$paths = $ExecutionContext.SessionState.Path
if ($HomeDir) { $HomeDir = $paths.GetUnresolvedProviderPathFromPSPath($HomeDir) }
if ($ProfileDir) { $ProfileDir = $paths.GetUnresolvedProviderPathFromPSPath($ProfileDir) }
if ($Session) {
    # Give each automation run its own installation, player data and JVM caches.
    $Session = $paths.GetUnresolvedProviderPathFromPSPath($Session)
    $runDir = [IO.Path]::GetDirectoryName($Session)
    if (-not (Test-LaevateinnOutputDirectory $runDir)) {
        throw '-Session requires a dedicated subdirectory of the checkout or <drive>:\cyan_potion.'
    }
    $HomeDir = if ($HomeDir) { $HomeDir.TrimEnd('\') } else { Join-Path $runDir 'game' }
    $ProfileDir = if ($ProfileDir) { $ProfileDir.TrimEnd('\') } else { Join-Path $runDir 'profile' }
    # Match DesktopPaths before creating a copy of the public rules.
    foreach ($directory in $HomeDir, $ProfileDir) {
        if (-not $directory.StartsWith("$runDir\", [StringComparison]::OrdinalIgnoreCase) -or
            $directory -in @($Session, $moduleRoot) -or
            $directory.StartsWith("$moduleRoot\", [StringComparison]::OrdinalIgnoreCase)) {
            throw '-HomeDir and -ProfileDir must be inside the session directory and outside the game module.'
        }
    }
    if ($HomeDir -eq $ProfileDir) { throw 'Use separate directories for -HomeDir and -ProfileDir.' }
    [void][IO.Directory]::CreateDirectory($runDir)
    $jvmDir = Get-LaevateinnJvmDirectory $runDir
    $javaTmp = Join-Path $jvmDir 'tmp'
    $userHome = Join-Path $jvmDir 'user-home'
    $fontCache = Join-Path $jvmDir 'fontcache'
    foreach ($directory in $HomeDir, $ProfileDir, $userHome, $fontCache) {
        [void][IO.Directory]::CreateDirectory($directory)
    }
    $public = Join-Path $HomeDir 'math_research_public'
    if (-not (Test-Path -LiteralPath $public)) {
        Copy-Item -LiteralPath (Join-Path $moduleRoot 'math_research_public') -Destination $public -Recurse
    }
    $javaArgs += @("-Duser.home=$userHome", "-Dpdfbox.fontcache=$fontCache")
}
if (-not $HomeDir) { $HomeDir = $moduleRoot }

$previousTemp, $previousTmp, $previousTmpDir = $env:TEMP, $env:TMP, $env:TMPDIR
Push-Location -LiteralPath $repoRoot
try {
    if (-not $Session) {
        [void][IO.Directory]::CreateDirectory($javaTmp)
        $javaTmp = Get-LaevateinnJvmDirectory $javaTmp
    }
    $env:TEMP = $env:TMP = $env:TMPDIR = [IO.Directory]::CreateDirectory($javaTmp).FullName
    if (-not $SkipBuild) {
        & (Join-Path $PSScriptRoot 'build-laevateinn.ps1') -SkipTests
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    }
    $mainClass = Join-Path $moduleRoot 'target/classes/com/xenoamess/cyan_potion/laevateinn/window/MathematicalDays.class'
    $manifest = Join-Path $moduleRoot 'target/runtime-classpath.txt'
    if (-not [IO.File]::Exists($mainClass) -or -not [IO.File]::Exists($manifest) -or
        [string]::IsNullOrWhiteSpace([IO.File]::ReadAllText($manifest))) {
        throw '启动文件不完整。请去掉 -SkipBuild 重新运行，或先执行 .\scripts\build-laevateinn.ps1。'
    }
    try {
        $classPath = Get-RuntimeClassPath -Module 'laevateinn-math-research' -LocalModules @('engine-mcp', 'base')
    } catch {
        throw "加载运行依赖失败，请去掉 -SkipBuild 重新构建。$($_.Exception.Message)"
    }
    $classPath = ConvertTo-LaevateinnClassPath $classPath $repoRoot
    $javaArgs += @("-Djava.io.tmpdir=$javaTmp", '-cp', $classPath,
        'com.xenoamess.cyan_potion.laevateinn.window.MathematicalDays', '--home-base64', (ConvertTo-LaevateinnPathArgument $HomeDir))
    if ($ProfileDir) { $javaArgs += @('--profile-base64', (ConvertTo-LaevateinnPathArgument $ProfileDir)) }
    if ($Session) { $javaArgs += @('--session-base64', (ConvertTo-LaevateinnPathArgument $Session)) }
    if ($Headless) { $javaArgs += '--headless' }
    Invoke-RuntimeJava @javaArgs
    exit $LASTEXITCODE
} finally {
    $env:TEMP, $env:TMP, $env:TMPDIR = $previousTemp, $previousTmp, $previousTmpDir
    Pop-Location
}
