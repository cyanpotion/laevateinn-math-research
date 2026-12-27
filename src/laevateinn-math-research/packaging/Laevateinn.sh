#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
if [[ ! -x runtime/java/bin/java ]]; then
    echo '请检查运行时和执行权限。可在发行目录运行 chmod +x runtime/java/bin/java runtime/java/lib/jspawnhelper' >&2
    exit 1
fi
exec ./runtime/java/bin/java "-Djava.io.tmpdir=${TMPDIR:-/tmp}" @app/classpath.args --home . "$@"
