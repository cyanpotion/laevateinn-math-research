# One-based indices make the CI report names match the matrix.
param(
    [Parameter(Mandatory)][int]$Index,
    [Parameter(Mandatory)][int]$Count,
    [switch]$ListOnly
)
$ErrorActionPreference = 'Stop'
if ($Index -lt 1 -or $Index -gt $Count) { throw 'Invalid test shard.' }
$root = Split-Path -Parent $PSScriptRoot
$module = 'src/laevateinn-math-research'
$source = (Resolve-Path -LiteralPath "$root/$module/src/test/java").Path
$paths = [string[]]@(Get-ChildItem -LiteralPath $source -Recurse -File -Filter '*Test.java' |
    ForEach-Object { $_.FullName.Substring($source.Length + 1).Replace('\', '/') })
[Array]::Sort($paths, [StringComparer]::Ordinal)
$selected = @(for ($i = $Index - 1; $i -lt $paths.Length; $i += $Count) { $paths[$i] })
if (!$selected.Count) { throw 'No tests selected.' }
if ($ListOnly) { $selected; return }
$work = [IO.Directory]::CreateDirectory("$root/target/ci-$Index").FullName
$env:TEMP = $env:TMP = $env:TMPDIR = $work
$env:JAVA_TOOL_OPTIONS = "-Djava.io.tmpdir=$work"
$includes = Join-Path $work 'includes.txt'
[IO.File]::WriteAllLines($includes, [string[]]$selected, [Text.UTF8Encoding]::new($false))
Write-Output "Running $($selected.Count) of $($paths.Length) test classes."
$reports = "$root/$module/target/surefire-reports"
if (Test-Path -LiteralPath $reports) { throw 'Use a fresh checkout for this CI job.' }
& "$PSScriptRoot/invoke-maven-wrapper.ps1" -B -ntp -pl $module -am test "-Dsurefire.includesFile=$includes" '-DforkCount=3'
if ($LASTEXITCODE) { exit $LASTEXITCODE }
foreach ($path in $selected) {
    $class = $path.Substring(0, $path.Length - 5).Replace('/', '.')
    if (!(Test-Path -LiteralPath "$reports/TEST-$class.xml")) { throw "Missing test result for $class" }
}
