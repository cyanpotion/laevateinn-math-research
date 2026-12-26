param([switch]$SkipTests)
$ErrorActionPreference = 'Stop'

$buildArgs = @(
    '-B', '-pl', 'src/laevateinn-math-research', '-am', 'package',
    '-Dmaven.javadoc.skip=true', '-Dmaven.source.skip=true',
    '-Dtest=com/xenoamess/cyan_potion/laevateinn/**/*Test.java', '-Dsurefire.failIfNoSpecifiedTests=false'
)
if ($SkipTests) { $buildArgs += '-Dmaven.test.skip=true' }

$previousTemp, $previousTmp, $previousTmpDir, $previousOptions = $env:TEMP, $env:TMP, $env:TMPDIR, $env:JAVA_TOOL_OPTIONS
try {
    $javaTmp = if ($env:TMPDIR) { $env:TMPDIR } else {
        Join-Path (Split-Path -Parent $PSScriptRoot) 'src/laevateinn-math-research/target/tmp'
    }
    $env:TEMP = $env:TMP = $env:TMPDIR = [IO.Directory]::CreateDirectory($javaTmp).FullName
    $env:JAVA_TOOL_OPTIONS = ("$previousOptions " + '"-Djava.io.tmpdir=' + $env:TMPDIR + '"').Trim()
    & (Join-Path $PSScriptRoot 'invoke-maven-wrapper.ps1') @buildArgs
    exit $LASTEXITCODE
} finally {
    $env:TEMP, $env:TMP, $env:TMPDIR, $env:JAVA_TOOL_OPTIONS = $previousTemp, $previousTmp, $previousTmpDir, $previousOptions
}
