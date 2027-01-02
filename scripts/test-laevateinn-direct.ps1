# Only -SendExample authorizes network use. Use a dedicated, already signed-in game profile.
param([string]$ProfileDir, [switch]$SendExample, [switch]$CompareCodex, [string]$GameDir)
$ErrorActionPreference = 'Stop'
if ($args.Count -or [string]::IsNullOrWhiteSpace($ProfileDir) -or ($GameDir -and !$CompareCodex)) {
    throw 'Usage: test-laevateinn-direct.ps1 -ProfileDir <game test profile> [-SendExample] [-CompareCodex [-GameDir <game>]]'
}
$profilePath = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($ProfileDir)
. (Join-Path $PSScriptRoot 'laevateinn-paths.ps1')
. (Join-Path $PSScriptRoot 'runtime-classpath.ps1')
$root = Split-Path -Parent $PSScriptRoot
$gamePath = if ($GameDir) { $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($GameDir) }
            else { Join-Path $root 'src/laevateinn-math-research' }
$source = 'src/laevateinn-math-research/src/test/java/com/xenoamess/cyan_potion/laevateinn/DirectPlanProbe.java'
$mode = @(if ($SendExample) { '--send-example' } else { '--local-only' })
if ($CompareCodex) { $mode += '--compare-codex' }
$parent = Get-LaevateinnTaskTemp run
# Keep room for Codex's nested registration, thread and rollout filenames on Windows.
$name = 'plan-' + [Guid]::NewGuid().ToString('N').Substring(0, 12)
$run = Join-Path $parent $name
$created = $null
$previousTemp, $previousTmp, $previousTmpDir = $env:TEMP, $env:TMP, $env:TMPDIR
$previousProfile = $env:LAEVATEINN_DIRECT_CHECK_PROFILE
$previousGame = $env:LAEVATEINN_COMPARE_GAME
Push-Location -LiteralPath $root
try {
    $classPath = Get-RuntimeClassPath -Module 'laevateinn-math-research' -LocalModules @('engine-mcp', 'base', 'i18n')
    $created = New-Item -ItemType Directory -Path $run
    $env:TEMP = $env:TMP = $env:TMPDIR = $created.FullName
    $homePath = [IO.Directory]::CreateDirectory((Join-Path $run 'home')).FullName
    # Compile against the game's package-private Codex verifier in the same class loader.
    $javac = Join-Path (Split-Path -Parent (Get-RuntimeJavaCommand)) 'javac.exe'
    & $javac "-J-Duser.home=$homePath" "-J-Djava.io.tmpdir=$run" -proc:none -encoding UTF-8 -cp $classPath -d $run $source
    if ($LASTEXITCODE) { exit $LASTEXITCODE }
    $env:LAEVATEINN_DIRECT_CHECK_PROFILE = $profilePath
    $env:LAEVATEINN_COMPARE_GAME = $gamePath
    Invoke-RuntimeJava '-Djava.net.useSystemProxies=true' '--enable-native-access=ALL-UNNAMED' `
        "-Duser.home=$homePath" "-Djava.io.tmpdir=$run" '-cp' "$run;$classPath" `
        'com.xenoamess.cyan_potion.laevateinn.DirectPlanProbe' @mode
    exit $LASTEXITCODE
} finally {
    $env:LAEVATEINN_DIRECT_CHECK_PROFILE = $previousProfile
    $env:LAEVATEINN_COMPARE_GAME = $previousGame
    $env:TEMP, $env:TMP, $env:TMPDIR = $previousTemp, $previousTmp, $previousTmpDir
    Pop-Location
    if ($created -and $created.FullName -eq [IO.Path]::Combine($parent, $name) -and
            !((Get-Item -LiteralPath $created.FullName -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        Remove-Item -LiteralPath $created.FullName -Recurse -Force
    }
}
