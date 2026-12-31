function Get-RuntimeJavaCommand {
    $binary = if ([IO.Path]::DirectorySeparatorChar -eq '\') { 'java.exe' } else { 'java' }
    $projectJava = Join-Path (Split-Path -Parent $PSScriptRoot) ".jdk/temurin-25/bin/$binary"
    if (Test-Path -LiteralPath $projectJava -PathType Leaf) { return $projectJava }
    $javaHome = $env:JAVA_HOME
    if (-not $javaHome) { return 'java' }
    return (Join-Path $javaHome "bin/$binary")
}

function Get-RuntimeWindowJvmOptions {
    param([switch]$Headless)
    if (-not $Headless -and (Get-Variable IsMacOS -ValueOnly -ErrorAction SilentlyContinue)) {
        '-XstartOnFirstThread'
        '-Djava.awt.headless=true'
    }
}

function ConvertTo-RuntimePathArgument([string]$Path) {
    if ($Path.StartsWith('--', [StringComparison]::Ordinal)) { return './' + $Path }
    return $Path
}

function Invoke-RuntimeJava {
    $java = Get-RuntimeJavaCommand
    $PSNativeCommandUseErrorActionPreference = $false
    $ErrorActionPreference = 'Stop'
    $argumentFile = $null
    try {
        $classPathIndex = [Array]::IndexOf($args, '-cp')
        # Leave room for executable quoting and argument escaping within the Win32 limit.
        if ([IO.Path]::DirectorySeparatorChar -eq '\' -and
            $classPathIndex -ge 0 -and $classPathIndex + 1 -lt $args.Count -and
            ($java.Length + ($args -join ' ').Length) -ge 30000) {
            $encoding = if ($PSVersionTable.PSEdition -eq 'Desktop') {
                [Text.Encoding]::Default.Clone()
            } else {
                [Text.CodePagesEncodingProvider]::Instance.GetEncoding(0).Clone()
            }
            $encoding.EncoderFallback = [Text.EncoderFallback]::ExceptionFallback
            # The launcher parses bytes, including backslashes inside multibyte code points.
            $byteMapping = [Text.Encoding]::GetEncoding(28591)
            $classPathBytes = $byteMapping.GetString($encoding.GetBytes($args[$classPathIndex + 1]))
            $quoted = '"' + $classPathBytes.Replace('\', '\\').Replace('"', '\"') + '"'
            $argumentFile = [IO.Path]::GetTempFileName()
            [IO.File]::WriteAllBytes($argumentFile, $byteMapping.GetBytes($quoted))
            $args[$classPathIndex + 1] = '@' + $argumentFile
        }
        if ($PSVersionTable.PSEdition -eq 'Desktop') {
            # Windows PowerShell quotes unquoted arguments with whitespace.
            $args = @(foreach ($argument in $args) {
                if ($argument -is [string] -and -not $argument.Contains('"') -and $argument -match '\s') {
                    $argument -replace '(\\+)\z', '$1$1'
                } else {
                    $argument
                }
            })
        }
        # Windows PowerShell treats redirected native stderr as error records.
        $ErrorActionPreference = 'Continue'
        # A process creation failure leaves PowerShell's previous exit code intact.
        $global:LASTEXITCODE = 1
        & $java @args
    } finally {
        if ($argumentFile) { Remove-Item -LiteralPath $argumentFile -ErrorAction Continue }
    }
}

function Get-RuntimeClassPath {
    param([string]$Module, [string[]]$LocalModules = @())

    $repositoryRoot = Split-Path -Parent $PSScriptRoot
    $engineRoot = Join-Path $repositoryRoot 'engine/cyan_potion'
    function Get-ModuleTargetPath([string]$Name) {
        if (Test-Path -LiteralPath (Join-Path $engineRoot "src/$Name/pom.xml") -PathType Leaf) {
            return "engine/cyan_potion/src/$Name/target"
        }
        return "src/$Name/target"
    }
    $moduleTarget = Get-ModuleTargetPath $Module
    $manifest = Join-Path $repositoryRoot "$moduleTarget/runtime-classpath.txt"
    if (-not (Test-Path -LiteralPath $manifest -PathType Leaf)) {
        throw "Missing $manifest. Run the game's build script first."
    }
    $comparer = [StringComparer]::Ordinal
    if ([IO.Path]::DirectorySeparatorChar -eq '\') { $comparer = [StringComparer]::OrdinalIgnoreCase }
    $directories = [Collections.Generic.Dictionary[string, string]]::new($comparer)
    function Resolve-RuntimeDirectory([string]$directory) {
        $key = [IO.Path]::GetFullPath($directory)
        $cached = $null
        if ($directories.TryGetValue($key, [ref]$cached)) { return $cached }

        # Keep the normalized path as a fallback for missing or cyclic paths.
        $directories[$key] = $key
        $parent = [IO.Path]::GetDirectoryName($key)
        if (-not $parent) { return $key }
        $resolvedParent = Resolve-RuntimeDirectory $parent
        $resolved = [IO.Path]::Combine($resolvedParent, [IO.Path]::GetFileName($key))
        $entry = [IO.DirectoryInfo]::new($resolved)
        if ($entry.Exists -and ($entry.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            $target = if ($entry.PSObject.Properties['LinkTarget']) {
                $entry.LinkTarget
            } else {
                # Windows PowerShell exposes link targets through its file system provider.
                $link = Get-Item -LiteralPath $resolved -Force -ErrorAction SilentlyContinue
                if ($link.LinkType -in @('Junction', 'SymbolicLink')) { @($link.Target)[0] }
            }
            if ($target) {
                $resolved = Resolve-RuntimeDirectory ([IO.Path]::Combine($resolvedParent, $target))
            }
        }

        $directories[$key] = $resolved
        return $resolved
    }
    function Read-OptionalClasspath([string]$Path) {
        try {
            return [IO.File]::ReadAllText($Path, [Text.Encoding]::UTF8).Trim()
        } catch [IO.FileNotFoundException], [IO.DirectoryNotFoundException] {
            return $null
        }
    }
    $pathSeparator = [IO.Path]::PathSeparator
    $delimiter = [regex]::Escape([string]$pathSeparator)
    $sourceRoots = [Collections.Generic.HashSet[string]]::new($comparer)
    foreach ($repo in $repositoryRoot, $engineRoot) {
        [void]$sourceRoots.Add((Resolve-RuntimeDirectory (Join-Path $repo 'src')))
    }
    function Get-ExternalRuntimeInputs([string]$Classpath) {
        $inputs = foreach ($pathEntry in ($Classpath -split $delimiter)) {
            if (-not $pathEntry) { continue }
            $artifact = $pathEntry
            if (-not [IO.Path]::IsPathRooted($artifact)) {
                $artifact = Join-Path $repositoryRoot $artifact
            }
            $artifact = [IO.Path]::GetFullPath($artifact)
            if ([IO.Path]::GetFileName($artifact) -eq 'classes' -or [IO.Path]::GetExtension($artifact) -eq '.jar') {
                $target = Resolve-RuntimeDirectory ([IO.Path]::GetDirectoryName($artifact))
                if ([IO.Path]::GetFileName($target) -eq 'target' -and
                        $sourceRoots.Contains([IO.Path]::GetDirectoryName([IO.Path]::GetDirectoryName($target)))) {
                    continue
                }
            }
            $artifact
        }
        return $inputs -join $pathSeparator
    }
    function Test-RuntimeInputsMatch([string]$Recorded, [string]$Current) {
        return $comparer.Equals($Recorded, $Current) -or
            $comparer.Equals((Get-ExternalRuntimeInputs $Recorded), (Get-ExternalRuntimeInputs $Current))
    }

    $localTargets = [Collections.Generic.HashSet[string]]::new($comparer)
    $localClasses = [Collections.Generic.HashSet[string]]::new($comparer)
    $entries = [Collections.Generic.List[string]]::new()
    foreach ($name in @($Module) + $LocalModules) {
        $target = Join-Path $repositoryRoot (Get-ModuleTargetPath $name)
        $classes = Join-Path $target 'classes'
        if (-not (Test-Path -LiteralPath $classes -PathType Container)) {
            throw "Missing $classes. Run the game's build script first."
        }
        [void]$localTargets.Add((Resolve-RuntimeDirectory $target))
        [void]$localClasses.Add((Resolve-RuntimeDirectory $classes))
        $entries.Add($classes)
    }
    $resolved = [IO.File]::ReadAllText($manifest, [Text.Encoding]::UTF8).Trim()
    if ($LocalModules.Count -gt 0) {
        $records = Join-Path $repositoryRoot "$moduleTarget/runtime-classpath-inputs"
        $recorded = Read-OptionalClasspath (Join-Path $records "$moduleTarget/runtime-classpath.txt")
        if ($null -ne $recorded -and (Test-RuntimeInputsMatch $recorded $resolved)) {
            foreach ($name in $LocalModules) {
                $localTarget = Get-ModuleTargetPath $name
                $expected = Read-OptionalClasspath (Join-Path $records "$localTarget/runtime-classpath-input.txt")
                if ($null -eq $expected) { continue }
                $current = Read-OptionalClasspath (Join-Path $repositoryRoot "$localTarget/runtime-classpath-input.txt")
                if ($null -ne $current -and -not (Test-RuntimeInputsMatch $expected $current)) {
                    throw "Runtime dependencies for $name changed after $Module was built. Rebuild $Module with its dependencies."
                }
            }
        }
    }
    foreach ($entry in ($resolved -split $delimiter)) {
        if (-not $entry) { continue }
        $dependency = $entry
        if (-not [IO.Path]::IsPathRooted($dependency)) {
            $dependency = Join-Path $repositoryRoot $dependency
        }
        $dependency = [IO.Path]::GetFullPath($dependency)
        if ([IO.Path]::GetExtension($dependency) -eq '.jar') {
            $dependencyDirectory = Resolve-RuntimeDirectory ([IO.Path]::GetDirectoryName($dependency))
            if ($localTargets.Contains($dependencyDirectory)) { continue }
        } elseif ($localClasses.Contains((Resolve-RuntimeDirectory $dependency))) {
            continue
        }
        if (-not (Test-Path -LiteralPath $dependency)) {
            throw "Missing runtime dependency $dependency. Rebuild the game first."
        }
        $entries.Add($dependency)
    }
    return $entries -join [IO.Path]::PathSeparator
}
