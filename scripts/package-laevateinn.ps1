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
if ([string]::IsNullOrWhiteSpace($CodexArchive)) {
    throw 'Supply -CodexArchive with the official local Codex 0.180.0 .tar.gz for the target platform.'
}
$root = Split-Path -Parent $PSScriptRoot
$module = Join-Path $root 'src/laevateinn-math-research'
$paths = $ExecutionContext.SessionState.Path
$destination = $paths.GetUnresolvedProviderPathFromPSPath($OutputDir)
function Test-LaevateinnOutputDirectory([string]$Directory) {
    if ($Directory -notmatch '^F:[\\/]') { return $false }
    $full = [IO.Path]::GetFullPath($Directory).TrimEnd('\')
    return $full.StartsWith('F:\cyan_potion\', [StringComparison]::OrdinalIgnoreCase) -or
        $full.StartsWith("$root\", [StringComparison]::OrdinalIgnoreCase)
}

if (-not (Test-LaevateinnOutputDirectory $destination)) {
    throw 'Choose a new release directory under F:\cyan_potion or the F: workspace.'
}

$previous = $env:TEMP, $env:TMP, $env:TMPDIR, $env:JAVA_TOOL_OPTIONS
try {
    $tempDir = if (Test-LaevateinnOutputDirectory $env:TEMP) {
        [IO.Path]::GetFullPath($env:TEMP)
    } else { 'F:\cyan_potion\tmp\laevateinn-package' }
    $env:TEMP = $env:TMP = $env:TMPDIR = [IO.Directory]::CreateDirectory($tempDir).FullName
    $env:JAVA_TOOL_OPTIONS = ('"-Djava.io.tmpdir=' + $env:TEMP + '"')

    $arguments = @('-3', '-I', '-B', '-X', 'utf8', (Join-Path $module 'packaging/package.py'),
        '--platform', $Platform.ToLowerInvariant(), '--output', $destination,
        '--codex-archive', $paths.GetUnresolvedProviderPathFromPSPath($CodexArchive))
    foreach ($inputOption in @{
        '--game-jar' = $GameJar
        '--jre' = $JreDir
        '--classpath' = $ClassPathFile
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
