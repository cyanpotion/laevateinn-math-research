# Windows PowerShell 5.1. Keep this file ASCII so that it works on every system code page.
$ErrorActionPreference = 'Stop'
$game = [IO.Directory]::GetParent($PSScriptRoot).FullName
$working = $game
$ansi = [Text.Encoding]::Default
$tempRoot = [IO.Path]::GetFullPath($env:TEMP).TrimEnd('\')
$temporary = $null
$name = 'laevateinn-' + [Guid]::NewGuid().ToString('N')
$gameArgs = @('--home-base64', [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($game))) + $args
$jvmArgs = @("-Djava.io.tmpdir=$tempRoot")
# Only a normal launch may ask this desktop's running copy to reopen its window.
if ($args.Count -eq 0 -or ($args.Count -eq 1 -and $args[0] -eq '--steam-cloud')) {
    $jvmArgs += "-Dlaevateinn.desktop.session=$([Diagnostics.Process]::GetCurrentProcess().SessionId)"
}
try {
    # The native launcher and the JVM both resolve DLL paths via the ANSI code page.
    # Short names/junctions are insufficient since the JVM resolves the canonical path.
    if ($ansi.GetString($ansi.GetBytes($game)) -cne $game) {
        if ($ansi.GetString($ansi.GetBytes($tempRoot)) -cne $tempRoot) {
            throw 'Choose an installation path or a TEMP directory using the Windows system code page.'
        }
        $temporary = (New-Item -ItemType Directory -Path ([IO.Path]::Combine($tempRoot, $name))).FullName
        $working = $temporary
        foreach ($line in [IO.File]::ReadLines([IO.Path]::Combine($game, 'SHA256SUMS'))) {
            if ($line -notmatch '^([0-9a-f]{64})  ((?:runtime/(?:java|git|texlive)|engine|app|lib|settings|resources)/[\w.+/-]+)$') { continue }
            $expected, $relative = $Matches[1], $Matches[2]
            if ($relative.Split('/') -contains '..') { throw 'Invalid runtime file name.' }
            $destination = [IO.Path]::Combine($working, $relative)
            [void][IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($destination))
            [IO.File]::Copy([IO.Path]::Combine($game, $relative), $destination)
            # PowerShell 5.1 may inherit an incompatible PSModulePath from pwsh.
            $sha = [Security.Cryptography.SHA256]::Create()
            try {
                $inputFile = [IO.File]::OpenRead($destination)
                try {
                    $actual = [BitConverter]::ToString($sha.ComputeHash($inputFile)).Replace('-', '')
                } finally {
                    $inputFile.Dispose()
                }
            } finally {
                $sha.Dispose()
            }
            if ($actual -ne $expected) {
                throw "Runtime file checksum mismatch: $relative"
            }
        }
    }
    # Child processes inherit the bundled tools, never change the machine or user PATH.
    $runtime = [IO.Path]::Combine($working, 'runtime')
    $env:LAEVATEINN_RUNTIME = $runtime
    $env:Path = "$runtime\git\cmd;$runtime\texlive\bin\windows;$env:Path"
    Push-Location -LiteralPath $working
    try {
        & '.\runtime\java\bin\java.exe' @jvmArgs '@app/classpath.args' @gameArgs
        $code = $LASTEXITCODE
    } finally {
        Pop-Location
    }
} finally {
    if ($temporary -and $temporary -eq [IO.Path]::Combine($tempRoot, $name) -and
            (((Get-Item -LiteralPath $temporary).Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0)) {
        Remove-Item -LiteralPath $temporary -Recurse -Force
    }
}
exit $code
