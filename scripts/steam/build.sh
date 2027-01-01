#!/usr/bin/env bash
set -euo pipefail
# Run in a clean folder containing these sources and resources/www/icon/laevateinn.ico (copied here).
x86_64-w64-mingw32-windres launcher.rc -O coff -o launcher.res
x86_64-w64-mingw32-gcc -municode -mwindows -Wall -Werror -Os -s -Wl,--no-insert-timestamp \
    launcher.c launcher.res -lshell32 -o Laevateinn.exe
