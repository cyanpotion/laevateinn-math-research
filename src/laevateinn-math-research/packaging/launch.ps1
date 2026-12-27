# Windows PowerShell 5.1. Keep this file ASCII so that it works on every system code page.
$ErrorActionPreference = 'Stop'
$game = [IO.Directory]::GetParent($PSScriptRoot).FullName
$working = $game
$ansi = [Text.Encoding]::Default
$tempRoot = [IO.Path]::GetFullPath($env:TEMP).TrimEnd('\')
$temporary = $null
$name = 'laevateinn-' + [Guid]::NewGuid().ToString('N')
$gameArgs = @('--home-base64', [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($game))) + $args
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
            if ($line -notmatch '^([0-9a-f]{64})  ((?:runtime/java|engine|app|lib|settings|resources)/[\w.+/-]+)$') { continue }
            $expected, $relative = $Matches[1], $Matches[2]
            if ($relative.Split('/') -contains '..') { throw 'Invalid runtime file name.' }
            $destination = [IO.Path]::Combine($working, $relative)
            [void][IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($destination))
            [IO.File]::Copy([IO.Path]::Combine($game, $relative), $destination)
            if ((Get-FileHash -LiteralPath $destination -Algorithm SHA256).Hash -ne $expected) {
                throw "Runtime file checksum mismatch: $relative"
            }
        }
    }
    Push-Location -LiteralPath $working
    try {
        & '.\runtime\java\bin\java.exe' "-Djava.io.tmpdir=$tempRoot" '@app/classpath.args' @gameArgs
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
