// SPDX-License-Identifier: AGPL-3.0-only
// Keep Steam's tracked process alive for the lifetime of the desktop session.
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <shellapi.h>
#include <wchar.h>

#define CAP 32768
static wchar_t directory[CAP], shell[CAP], options[CAP];
static wchar_t command[] =
    L"powershell.exe -NoLogo -NoProfile -NonInteractive -File \".\\app\\launch.ps1\" --steam-cloud";

static int fail(const wchar_t *message) {
    MessageBoxW(NULL, message, L"Laevateinn", MB_OK | MB_ICONERROR);
    return 1;
}

// For client QA only. Never evaluate arguments as a command or pass them to PowerShell.
static BOOL test_environment(void) {
    int count;
    wchar_t **args = CommandLineToArgvW(GetCommandLineW(), &count);
    if (!args) return FALSE;
    BOOL ok = TRUE;
    if (count >= 2 && wcscmp(args[1], L"--steam-smoke") == 0) {
        const wchar_t *path = count == 3 ? args[2] : L"";
        ok = wcslen(path) > 3 && path[1] == L':' && path[2] == L'\\'
            && !wcspbrk(path, L"\"'\r\n") && GetFileAttributesW(path) != INVALID_FILE_ATTRIBUTES
            && (GetFileAttributesW(path) & FILE_ATTRIBUTE_DIRECTORY)
            && swprintf(options, CAP, L"\"-Duser.home=%ls\" \"-Djava.io.tmpdir=%ls\"", path, path) > 0
            && SetEnvironmentVariableW(L"TEMP", path) && SetEnvironmentVariableW(L"TMP", path)
            && SetEnvironmentVariableW(L"TMPDIR", path) && SetEnvironmentVariableW(L"LOCALAPPDATA", path)
            && SetEnvironmentVariableW(L"JAVA_TOOL_OPTIONS", options);
    }
    LocalFree(args);
    return ok;
}

int WINAPI wWinMain(HINSTANCE instance, HINSTANCE previous, PWSTR args, int show) {
    DWORD length = GetModuleFileNameW(NULL, directory, CAP);
    if (!length || length >= CAP || !wcsrchr(directory, L'\\')) return fail(L"Cannot find installation.");
    *wcsrchr(directory, L'\\') = L'\0';
    UINT n = GetSystemDirectoryW(shell, CAP);
    if (!n || n >= CAP - 48 || !SetCurrentDirectoryW(directory) || !test_environment())
        return fail(L"Cannot prepare game environment.");
    wcscat(shell, L"\\WindowsPowerShell\\v1.0\\powershell.exe");
    STARTUPINFOW startup = {0};
    startup.cb = sizeof(startup);
    PROCESS_INFORMATION child;
    if (!CreateProcessW(shell, command, NULL, NULL, FALSE, CREATE_NO_WINDOW, NULL, directory, &startup, &child))
        return fail(L"Cannot start Windows PowerShell.");
    CloseHandle(child.hThread);
    DWORD code = 1;
    if (WaitForSingleObject(child.hProcess, INFINITE) == WAIT_OBJECT_0)
        GetExitCodeProcess(child.hProcess, &code);
    CloseHandle(child.hProcess);
    if (code) fail(L"Game exited with an error. Run Laevateinn.cmd from the installation directory for diagnostics.");
    return (int)code;
}
