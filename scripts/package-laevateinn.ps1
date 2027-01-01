# Build a relocatable directory entirely from local inputs. No Maven or network access.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidateSet('windows', 'linux')][string]$Platform,
    [ValidateNotNullOrEmpty()][string]$OutputDir,
    [string]$GameJar,
    [Alias('JavaHome')][string]$JreDir,
    [string]$ClassPathFile,
    [string]$CodexArchive,
    [string]$SourceHanFont,
    [string]$ToolsDir,
    [string]$OpenALSources
)
$ErrorActionPreference = 'Stop'
if ([string]::IsNullOrWhiteSpace($CodexArchive)) {
    throw 'Supply -CodexArchive with the official local Codex 0.180.0 .tar.gz for the target platform.'
}
$root = Split-Path -Parent $PSScriptRoot
$module = Join-Path $root 'src/laevateinn-math-research'
. (Join-Path $PSScriptRoot 'laevateinn-paths.ps1')
$artifactRoot = Get-LaevateinnArtifactRoot
$paths = $ExecutionContext.SessionState.Path
$destination = if ($PSBoundParameters.ContainsKey('OutputDir')) {
    $paths.GetUnresolvedProviderPathFromPSPath($OutputDir)
} else {
    Join-Path $artifactRoot "releases\Laevateinn-$($Platform.ToLowerInvariant())-x64"
}
if (-not (Test-LaevateinnOutputDirectory $destination)) {
    throw 'Choose a new release subdirectory of the checkout or <drive>:\cyan_potion.'
}

$previous = $env:TEMP, $env:TMP, $env:TMPDIR, $env:JAVA_TOOL_OPTIONS
try {
    $tempDir = Get-LaevateinnTaskTemp package
    $env:TEMP = $env:TMP = $env:TMPDIR = [IO.Directory]::CreateDirectory($tempDir).FullName
    $env:JAVA_TOOL_OPTIONS = ("$env:JAVA_TOOL_OPTIONS " + '"-Djava.io.tmpdir=' + $env:TEMP + '"').Trim()

    $arguments = @('-3', '-I', '-B', '-X', 'utf8', (Join-Path $module 'packaging/package.py'),
        '--platform', $Platform.ToLowerInvariant(), '--output', $destination,
        '--codex-archive', $paths.GetUnresolvedProviderPathFromPSPath($CodexArchive))
    foreach ($inputOption in @{
        '--game-jar' = $GameJar
        '--jre' = $JreDir
        '--classpath' = $ClassPathFile
        '--source-han-font' = $SourceHanFont
        '--tools-dir' = $ToolsDir
        '--openal-sources' = $OpenALSources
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
