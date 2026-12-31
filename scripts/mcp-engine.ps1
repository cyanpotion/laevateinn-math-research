param([string]$Session = 'src/laevateinn-math-research/target/automation-session.json')
$ErrorActionPreference = 'Stop'
[Console]::InputEncoding = [Text.UTF8Encoding]::new($false)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$OutputEncoding = [Console]::OutputEncoding
$repoRoot = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'runtime-classpath.ps1')
Push-Location -LiteralPath $repoRoot
try {
    $classPath = Get-RuntimeClassPath -Module 'engine-mcp'
    Invoke-RuntimeJava -cp $classPath com.xenoamess.cyan_potion.mcp.McpServer $Session
    exit $LASTEXITCODE
} finally { Pop-Location }
