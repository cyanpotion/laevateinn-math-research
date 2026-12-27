#!/usr/bin/env bash
# Linux source checkout launcher. The first release is tested only on Windows.
set -euo pipefail

root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)
module="$root/src/laevateinn-math-research"
build=true
home_dir="$module"
profile=()
while (( $# )); do
    case $1 in
        --skip-build) build=false; shift ;;
        --home|--profile)
            if [[ -z ${2:-} || $2 == --* ]]; then
                printf '%s requires a path\n' "$1" >&2
                exit 2
            fi
            path=$2
            if [[ $path != /* ]]; then path="$PWD/$path"; fi
            if [[ $1 == --home ]]; then home_dir=$path; else profile=(--profile "$path"); fi
            shift 2 ;;
        *) echo 'Usage: bash scripts/run-laevateinn.sh [--skip-build] [--home DIR] [--profile DIR]' >&2; exit 2 ;;
    esac
done

cd -- "$root"
if [[ -x "$root/.jdk/temurin-25/bin/java" && ( $build == false || -x "$root/.jdk/temurin-25/bin/javac" ) ]]; then
    export JAVA_HOME="$root/.jdk/temurin-25"
fi
if [[ -n ${JAVA_HOME:-} ]]; then
    if [[ ! -x "$JAVA_HOME/bin/java" || ( $build == true && ! -x "$JAVA_HOME/bin/javac" ) ]]; then
        echo 'JAVA_HOME 下找不到所需的 Java 工具。请将其指向 Temurin 25 的 JDK 目录。' >&2
        exit 1
    fi
    export PATH="$JAVA_HOME/bin:$PATH"
elif ! command -v java >/dev/null || { "$build" && ! command -v javac >/dev/null; }; then
    echo '找不到 Java。请安装 Temurin 25 并设置 JAVA_HOME。' >&2
    exit 1
fi
export TMPDIR="${TMPDIR:-$module/target/tmp}"
mkdir -p -- "$TMPDIR"
if "$build"; then
    JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:-} \"-Djava.io.tmpdir=$TMPDIR\"" \
        ./mvnw -B -pl src/laevateinn-math-research -am package \
        -Dmaven.test.skip=true -Dmaven.javadoc.skip=true -Dmaven.source.skip=true
fi

manifest="$module/target/runtime-classpath.txt"
main_class="$module/target/classes/com/xenoamess/cyan_potion/laevateinn/window/MathematicalDays.class"
if [[ ! -s $manifest || ! -f $main_class ]]; then
    echo '启动文件不完整。请去掉 --skip-build 重新运行。' >&2
    exit 1
fi
exec java -Djava.net.useSystemProxies=true "-Djava.io.tmpdir=$TMPDIR" -cp "$module/target/classes:$(<"$manifest")" \
    com.xenoamess.cyan_potion.laevateinn.window.MathematicalDays --home "$home_dir" "${profile[@]}"
