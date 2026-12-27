# Shared by the Windows developer tools. Player builds have their own portable launchers.
function Get-LaevateinnArtifactRoot {
    if ([IO.Directory]::Exists('Z:\')) { return 'Z:\cyan_potion' }
    return Join-Path (Split-Path -Parent $PSScriptRoot) 'src\laevateinn-math-research\target'
}

function Test-LaevateinnOutputDirectory([string]$Directory) {
    if ($Directory -notmatch '^[A-Za-z]:[\\/]') { return $false }
    $full = [IO.Path]::GetFullPath($Directory).TrimEnd('\')
    $workspace = Split-Path -Parent $PSScriptRoot
    return $full -match '^[A-Za-z]:\\cyan_potion\\' -or
        $full.StartsWith("$workspace\", [StringComparison]::OrdinalIgnoreCase)
}

function Get-LaevateinnTaskTemp([ValidateSet('run', 'build', 'package')][string]$Task) {
    # Prefer an explicitly scoped task directory, including a caller's external F: path.
    foreach ($candidate in $env:TMPDIR, $env:TEMP, $env:TMP) {
        if (Test-LaevateinnOutputDirectory $candidate) {
            return [IO.Path]::GetFullPath($candidate)
        }
    }
    return Join-Path (Get-LaevateinnArtifactRoot) "tmp\laevateinn-$Task"
}
