@echo off
setlocal DisableDelayedExpansion
rem Pass the full path as data, including spaces, shell punctuation and Unicode.
rem WScript.Shell uses the system code page. Use the Unicode Shell link API when
rem the path cannot round-trip, and to verify both old and new links after a move.
set "LAEVATEINN_SHORTCUT_SCRIPT=%~f0"
"%SystemRoot%\System32\WindowsPowerShell\v1.0\powershell.exe" -NoLogo -NoProfile -NonInteractive -Command ^
  "$ErrorActionPreference = 'Stop';" ^
  "$root = [IO.Path]::GetDirectoryName($env:LAEVATEINN_SHORTCUT_SCRIPT);" ^
  "$iconName = 'resources\www\icon\laevateinn.ico';" ^
  "$launcher = [IO.Path]::Combine($root, 'Laevateinn.cmd');" ^
  "$icon = [IO.Path]::Combine($root, $iconName);" ^
  "$destination = [IO.Path]::Combine($root, 'Laevateinn.lnk');" ^
  "$marker = 'Laevateinn portable game (Create-Shortcut.cmd)';" ^
  "function Assert-RegularFile($path) {" ^
  "  $attrs = [IO.File]::GetAttributes($path);" ^
  "  if ($attrs -band ([IO.FileAttributes]::ReparsePoint -bor [IO.FileAttributes]::Directory)) {" ^
  "    throw 'Expected a regular file. No shortcut was installed.';" ^
  "  }" ^
  "};" ^
  "function Get-GameShortcut($path) {" ^
  "  Assert-RegularFile $path;" ^
  "  $link = $folder.ParseName([IO.Path]::GetFileName($path)).GetLink();" ^
  "  $base = $link.WorkingDirectory;" ^
  "  $image = '';" ^
  "  if ($link.Description -cne $marker -or $link.Arguments -or !$base -or ![IO.Path]::IsPathRooted($base) -or" ^
  "      $link.Path -ne [IO.Path]::Combine($base, 'Laevateinn.cmd') -or" ^
  "      $link.GetIconLocation([ref]$image) -ne 0 -or $image -ne [IO.Path]::Combine($base, $iconName)) {" ^
  "    throw 'Another file already uses this shortcut name. No changes were made.';" ^
  "  }" ^
  "  return $link;" ^
  "};" ^
  "Assert-RegularFile $launcher;" ^
  "Assert-RegularFile $icon;" ^
  "$folder = (New-Object -ComObject Shell.Application).NameSpace($root);" ^
  "$ansi = [Text.Encoding]::Default;" ^
  "$name = [Guid]::NewGuid().ToString('N') + '.lnk';" ^
  "$pending = [IO.Path]::Combine($root, $name);" ^
  "[IO.File]::Open($pending, [IO.FileMode]::CreateNew).Dispose();" ^
  "try {" ^
  "  if ($ansi.GetString($ansi.GetBytes($root)) -ceq $root) {" ^
  "    $link = (New-Object -ComObject WScript.Shell).CreateShortcut($pending);" ^
  "    $link.TargetPath = $launcher;" ^
  "    $link.IconLocation = $icon + ',0';" ^
  "  } else {" ^
  "    $link = $folder.ParseName($name).GetLink();" ^
  "    $link.Path = $launcher;" ^
  "    $link.SetIconLocation($icon, 0);" ^
  "  }" ^
  "  $link.WorkingDirectory = $root;" ^
  "  $link.Description = $marker;" ^
  "  $link.Save();" ^
  "  if ((Get-GameShortcut $pending).WorkingDirectory -ne $root) { throw 'Could not save the game path.'; }" ^
  "  if ([IO.File]::Exists($destination)) {" ^
  "    $old = Get-GameShortcut $destination;" ^
  "    if ($old.WorkingDirectory -ne $root) {" ^
  "      [IO.File]::Replace($pending, $destination, [Management.Automation.Language.NullString]::Value);" ^
  "    }" ^
  "  } else {" ^
  "    [IO.File]::Move($pending, $destination);" ^
  "  }" ^
  "} finally { [IO.File]::Delete($pending); }" ^
  "Write-Output 'Laevateinn.lnk is ready in the game folder.'"
exit /b %errorlevel%
