# Build a relocatable directory entirely from local inputs. No Maven or network access.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidateSet('windows', 'linux')][string]$Platform,
    [Parameter(Mandatory)][string]$OutputDir,
    [string]$GameJar,
    [Alias('JavaHome')][string]$JreDir,
    [string]$ClassPathFile,
    [string]$CodexArchive
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$module = Join-Path $root 'src/laevateinn-math-research'
$paths = $ExecutionContext.SessionState.Path
$destination = $paths.GetUnresolvedProviderPathFromPSPath($OutputDir)
if ($destination -notmatch '^F:\\.+') { throw 'Choose a new release directory on F:.' }

$previous = $env:TEMP, $env:TMP, $env:TMPDIR, $env:JAVA_TOOL_OPTIONS
try {
    $tempDir = if ($env:TEMP -match '^F:\\.+') { $env:TEMP } else { 'F:\cp-audit-tmp\laevateinn-package' }
    $env:TEMP = $env:TMP = $env:TMPDIR = [IO.Directory]::CreateDirectory($tempDir).FullName
    $env:JAVA_TOOL_OPTIONS = ('"-Djava.io.tmpdir=' + $env:TEMP + '"')

    $arguments = @('-3', '-I', '-B', '-X', 'utf8', (Join-Path $module 'packaging/package.py'),
        '--platform', $Platform.ToLowerInvariant(), '--output', $destination)
    foreach ($inputOption in @{
        '--game-jar' = $GameJar
        '--jre' = $JreDir
        '--classpath' = $ClassPathFile
        '--codex-archive' = $CodexArchive
    }.GetEnumerator()) {
        if ($inputOption.Value) {
            $arguments += @($inputOption.Key, $paths.GetUnresolvedProviderPathFromPSPath($inputOption.Value))
        }
    }
    & py @arguments
    if ($LASTEXITCODE -ne 0) { throw "Laevateinn packaging failed (exit $LASTEXITCODE)." }
} finally {
    $env:TEMP, $env:TMP, $env:TMPDIR, $env:JAVA_TOOL_OPTIONS = $previous
}
