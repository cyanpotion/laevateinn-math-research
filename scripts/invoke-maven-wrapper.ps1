# The native Wrapper's exit code is returned directly below.
$PSNativeCommandUseErrorActionPreference = $false

$repoRoot = Split-Path -Parent $PSScriptRoot
$wrapper = if ([IO.Path]::DirectorySeparatorChar -eq '\') { 'mvnw.cmd' } else { 'mvnw' }
$javac = if ($wrapper -eq 'mvnw.cmd') { 'javac.exe' } else { 'javac' }
$projectJdk = Join-Path $repoRoot '.jdk/temurin-25'
$previousJavaHome = $env:JAVA_HOME
$previousExecutablePath = $env:PATH
Push-Location -LiteralPath $repoRoot
try {
    # Windows PowerShell represents redirected native stderr as error records.
    $ErrorActionPreference = 'Continue'
    if (Test-Path -LiteralPath (Join-Path $projectJdk "bin/$javac") -PathType Leaf) {
        $env:JAVA_HOME = $projectJdk
        $env:PATH = (Join-Path $projectJdk 'bin') + [IO.Path]::PathSeparator + $previousExecutablePath
    }
    & (Join-Path $repoRoot $wrapper) @args
    exit $LASTEXITCODE
} catch {
    Write-Error -ErrorRecord $_ -ErrorAction Continue
    exit 1
} finally {
    $env:JAVA_HOME = $previousJavaHome
    $env:PATH = $previousExecutablePath
    Pop-Location
}
