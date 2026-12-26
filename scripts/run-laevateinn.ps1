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

function Get-LaevateinnJvmDirectory([string]$Directory) {
    # JVM properties take effect before main can decode the game paths.
    $ansi = if ($PSVersionTable.PSEdition -eq 'Desktop') {
        [Text.Encoding]::Default
    } else {
        [Text.CodePagesEncodingProvider]::Instance.GetEncoding(0)
    }
    if ($Directory.Equals($ansi.GetString($ansi.GetBytes($Directory)))) { return $Directory }
    try {
        $short = (New-Object -ComObject Scripting.FileSystemObject).GetFolder($Directory).ShortPath
        if ($short -and $short.Equals($ansi.GetString($ansi.GetBytes($short)))) { return $short }
    } catch {
        # A volume may lack 8.3 names, or scripting support may be unavailable.
    }
    $fallback = Join-Path 'F:\cp-audit-tmp' ('laevateinn-jvm-' + [Guid]::NewGuid().ToString('N'))
    Write-Warning "Using isolated JVM caches at $fallback because the launcher cannot encode the run directory."
    return $fallback
}

$repoRoot = Split-Path -Parent $PSScriptRoot
$moduleRoot = Join-Path $repoRoot 'src/laevateinn-math-research'
$javaTmp = Join-Path $moduleRoot 'target/tmp'
$javaArgs = @()
$paths = $ExecutionContext.SessionState.Path
if ($HomeDir) { $HomeDir = $paths.GetUnresolvedProviderPathFromPSPath($HomeDir) }
if ($ProfileDir) { $ProfileDir = $paths.GetUnresolvedProviderPathFromPSPath($ProfileDir) }
if ($Session) {
    # Give each automation run its own installation, player data and JVM caches.
    $Session = $paths.GetUnresolvedProviderPathFromPSPath($Session)
    $runDir = [IO.Path]::GetDirectoryName($Session)
    if ($runDir -notmatch '^F:\\.+') { throw '-Session requires a dedicated run directory on F:.' }
    $HomeDir = if ($HomeDir) { $HomeDir.TrimEnd('\') } else { Join-Path $runDir 'game' }
    $ProfileDir = if ($ProfileDir) { $ProfileDir.TrimEnd('\') } else { Join-Path $runDir 'profile' }
    foreach ($directory in $HomeDir, $ProfileDir) {
        if (-not $directory.StartsWith("$runDir\", [StringComparison]::OrdinalIgnoreCase) -or
            $directory -in @($Session, $moduleRoot)) {
            throw '-HomeDir and -ProfileDir must be subdirectories of the session directory.'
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
    $env:TEMP = $env:TMP = $env:TMPDIR = [IO.Directory]::CreateDirectory($javaTmp).FullName
    if (-not $SkipBuild) {
        & (Join-Path $PSScriptRoot 'build-laevateinn.ps1') -SkipTests
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    }
    . (Join-Path $PSScriptRoot 'runtime-classpath.ps1')
    $classPath = Get-RuntimeClassPath -Module 'laevateinn-math-research' -LocalModules @('engine-mcp', 'base')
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
