#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
if [[ ! -x runtime/java/bin/java ]]; then
    echo '请检查运行时和执行权限。可在发行目录运行 chmod +x runtime/java/bin/java runtime/java/lib/jspawnhelper' >&2
    exit 1
fi
export LAEVATEINN_RUNTIME="$PWD/runtime"
export PATH="$LAEVATEINN_RUNTIME/git/bin:$LAEVATEINN_RUNTIME/texlive/bin/x86_64-linux:$PATH"
exec ./runtime/java/bin/java "-Djava.io.tmpdir=${TMPDIR:-/tmp}" @app/classpath.args --home . "$@"
