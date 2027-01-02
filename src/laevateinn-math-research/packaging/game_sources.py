"""Prepare or reproduce a standalone game and Cyan Potion source companion from local Git objects."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
from xml.etree import ElementTree
from zipfile import BadZipFile, ZipFile, ZipInfo

HERE = Path(__file__).absolute().parent
ROOT = HERE.parents[2]
sys.path.insert(0, str(HERE.parent / "tools"))
import install_codex as local
import sync_public_rules as rules

NAME = "Laevateinn-game-sources.zip"
GAME = "src/laevateinn-math-research"
ENGINE = "engine/cyan_potion"
NOTICE = f"{GAME}/src/main/resources/META-INF/NOTICE"
ITCH_CLIENT = "itch-oauth-client-id.txt"
ITCH_RESOURCE = f"{GAME}/src/main/resources/{ITCH_CLIENT}"
AGPL_SHA256 = "0d96a4ff68ad6d4b6f1f30f713b18d5184912ba8dd389f86aa7710db079abcb0"
LEGACY_SHA256 = "1ce2466b71ebe0ac66796fb89fa64c3f3ea1eff0b63d948912670057a47a7a43"
JAR_POM = "META-INF/maven/com.xenoamess.cyan_potion/laevateinn-math-research/pom.xml"
GAME_FILES = (
    "LICENSE", "lombok.config", "mvnw", "mvnw.cmd", ".mvn/wrapper/maven-wrapper.properties",
    "scripts/build-laevateinn.ps1", "scripts/package-laevateinn.ps1", "scripts/laevateinn-paths.ps1",
    "scripts/invoke-maven-wrapper.ps1", "settings/LaevateinnSettings.x8l",
    *(f"resources/shaders/{name}" for name in ("gui.fs", "gui.vs", "shader.fs", "shader.vs")),
    *(f"{GAME}/{name}" for name in (
        "pom.xml", "src/main/java", "src/main/resources", "tools/install_codex.py", "tools/sync_public_rules.py",
        "docs/asset-provenance.md", "docs/art", "docs/music.md", "docs/prologue-script.md",
        "docs/draw-pool-art.md", "docs/characters",
        "packaging/licenses", "packaging/supplemental-licenses", "packaging/package.py",
        "packaging/prepare_font.py", "packaging/prepare_openal.py", "packaging/Laevateinn.cmd",
        "packaging/Laevateinn.sh", "packaging/launch.ps1",
        "packaging/README.md", "packaging/README-runtime.txt", "packaging/verify-inventory.mjs",
        "packaging/SOURCE-MATERIALS.md", "packaging/verify_source_kits.py", "packaging/bwrap-relink.sh",
        "packaging/bwrap_sources.py", "packaging/codex_sources.py", "packaging/temurin_sources.py",
        "packaging/bwrap-sources.md", "packaging/codex-sources.md", "packaging/temurin-sources.md",
    )),
    *(f"{GAME}/math_research_public/{name}" for name in (*rules.PACKAGE, *rules.OPTIONAL_TESTS)),
)
# Older, already shipped commits predate the fourth ZIP and its instructions.
OPTIONAL = (f"{GAME}/packaging/game_sources.py", f"{GAME}/packaging/game-sources.md", f"{GAME}/tools/music",
            f"{GAME}/packaging/prepare_tools.py", f"{GAME}/packaging/EULA.md", f"{GAME}/packaging/tool-sources.md")
I18N = "resources/i18n"
LOCALES = ("en", "zh-CN")
BASE_LANGUAGES = (f"{I18N}/languages.json", *(f"{I18N}/{tag}/game.json" for tag in LOCALES))
BEFORE_FORMS = "1ffd73324f6339139d1aa579ac203959ebb0511b"  # v0.1.2
I18N_FILES = ("src/i18n/pom.xml", "src/i18n/src/main/java")
ENGINE_FILES = (
    "LICENSE", "lombok.config", "src/parent/pom.xml", "src/parent/src/site/resources/checkstyle",
    "src/base/LICENSE", "src/base/lombok.config", "src/base/pom.xml", "src/base/src/main/java",
    "src/base/src/main/resources", "src/engine-mcp/pom.xml", "src/engine-mcp/src/main/java",
    "licenses/font/source-han-sans", "licenses/script/JOML", "licenses/script/JXINPUT",
    "licenses/script/LWJGL3", "licenses/script/log4j", "licenses/script/slf4j",
)
# Refuse unexpected files in recursive selections, even when tracked. The public research
# templates above are individually named, never selected by recursive directory traversal.
SUBTREES = {
    f"{GAME}/tools/music": r"(?:README\.md|render\.py|score\.json|sound(?:\.test)?\.mjs|takes/(?:0[1-8][abc]|09a|bells)\.flac)",
    f"{GAME}/src/main/java": r"[\w/-]+\.java",
    f"{GAME}/src/main/resources": r"art/[\w/-]+\.png|laevateinn/music/\w+\.(?:wav|ogg)|story/prologue\.json"
                                  r"|codex-[\d.]+\.properties|log4j\.properties|META-INF/NOTICE|" + re.escape(ITCH_CLIENT),
    f"{GAME}/docs/art": r"[\w/-]+\.(?:md|png|css|js|html)",
    f"{GAME}/docs/characters": r"(?:README|AC|AG|AP|AT|CA|CO|CT|CV|DG|DS|FA|GM|GN|GR|GT|HO"
                                r"|IT|KT|LO|MG|MP|NA|NT|OA|OC|PR|QA|RA|RT|SG|SP|ST)\.md",
    **{f"{GAME}/packaging/{folder}": r"(?:[\w./+-]+/)?(?:\.gitattributes|[\w.+-]+\.(?:md|txt|java|tsv|toml)"
                                     r"|SOURCES\.json|[\w-]*LICENSE[\w-]*|COPYING|NOTICE|BSD-3Clause)"
       for folder in ("licenses", "supplemental-licenses")},
    "src/parent/src/site/resources/checkstyle": r"checkstyle(?:-suppressions)?\.xml",
    "src/i18n/src/main/java": r"[\w/-]+\.java",
    "src/base/src/main/java": r"[\w/-]+\.java",
    "src/engine-mcp/src/main/java": r"[\w/-]+\.java",
    "src/base/src/main/resources": r"META-INF/licenses/SDL_GameControllerDB\.txt|gamecontrollerdb\.txt"
                                   r"|VERSION/com\.xenoamess\.cyan_potion\.base\.VERSION|log4j\.properties",
    **{name: r"LICENSE(?:\.md)?|url\.txt" for name in ENGINE_FILES if name.startswith("licenses/")},
}
ENGINE_MODULES = ("base", "engine-mcp")


def build_pom(modules):
    entries = "".join(f"    <module>{ENGINE}/src/{m}</module>\n" for m in modules)
    return f"""<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>com.xenoamess.cyan_potion</groupId>
  <artifactId>laevateinn-source-build</artifactId>
  <version>1</version>
  <packaging>pom</packaging>
  <modules>
    <module>engine/cyan_potion/src/parent</module>
{entries}    <module>src/laevateinn-math-research</module>
  </modules>
</project>
""".encode()

# A release may use the standalone javac recipe instead of the Maven JAR. Ship the
# comparison procedure, never the build host's local classpath or compiler outputs.
def verify_rebuild(modules):
    return rb'''
"""Run from a clean source companion after building with the Maven wrapper."""
import hashlib
from pathlib import Path, PureWindowsPath
import subprocess
import tempfile
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo


def sha(path):
    with path.open("rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()


game = Path("src/laevateinn-math-research")
target = game / "target"
records = Path("RUNTIME.sha256").read_text("ascii").splitlines()
pins = {line[66:]: line[:64] for line in records}
version = next(name.removeprefix("lib/base-").removesuffix(".jar") for name in pins if name.startswith("lib/base-"))
for module in %s:
    jar = f"{module}-{version}.jar"
    if sha(Path("engine/cyan_potion/src") / module / "target" / jar) != pins["lib/" + jar]:
        raise SystemExit(f"Engine rebuild differs: {jar}")
expected = pins["app/laevateinn.jar"]
built = target / f"laevateinn-math-research-{version}.jar"
if sha(built) == expected:
    print(expected, built)
    raise SystemExit(0)
with tempfile.TemporaryDirectory(dir=target) as folder:
    output = Path(folder)
    sources = output / "sources.txt"
    files = sorted((game / "src/main/java").rglob("*.java"), key=PureWindowsPath)
    sources.write_text("".join(p.as_posix() + "\n" for p in files), "utf-8")
    cp = (target / "runtime-classpath.txt").read_text("utf-8-sig").strip()
    if subprocess.check_output(["javac", "-version"]).strip() != b"javac 25.0.5.1":
        raise SystemExit("Use Temurin 25.0.5.1+2 for the standalone javac build.")
    subprocess.run(["javac", "--release", "25", "-proc:none", "-encoding", "UTF-8", "-g", "-parameters",
                    "-cp", cp, "-d", output, "@" + str(sources)], check=True)
    result = output / "laevateinn.jar"
    with ZipFile(result, "x") as archive, ZipFile(built) as maven:
        def add(name, data):
            item = ZipInfo(name, (2000, 1, 1, 0, 0, 0))
            item.create_system = 3
            item.external_attr = 0o100644 << 16
            archive.writestr(item, data, compress_type=ZIP_DEFLATED, compresslevel=5)

        add("META-INF/MANIFEST.MF", b"Manifest-Version: 1.0\r\nCreated-By: Eclipse Temurin 25.0.5.1+2\r\n\r\n")
        add("META-INF/LICENSE", Path("LICENSE").read_bytes())
        for name in ("pom.xml", "pom.properties"):
            entry = "META-INF/maven/com.xenoamess.cyan_potion/laevateinn-math-research/" + name
            add(entry, maven.read(entry))
        for root, pattern in ((output, "*.class"), (game / "src/main/resources", "*")):
            for path in sorted(root.rglob(pattern), key=PureWindowsPath):
                if path.is_file():
                    add(path.relative_to(root).as_posix(), path.read_bytes())
    if sha(result) != expected:
        raise SystemExit(f"Game rebuild differs: {sha(result)}")
    print(expected, "app/laevateinn.jar")
''' % str(modules).replace("'", '"').encode('ascii')


def readme(commit, engine, agpl, i18n=False):
    first = f"{ENGINE}/src/i18n/target/、" if i18n else ""
    licenses = (f"游戏采用 [AGPL-3.0-only](LICENSE)，版权声明见 [NOTICE]({NOTICE})。\n"
                if agpl else "游戏许可见 [LICENSE](LICENSE)，")
    return f"""# Lævateinn 游戏与 Cyan Potion 源码

- [游戏提交 {commit}](https://github.com/cyanpotion/laevateinn-math-research/tree/{commit})
- [引擎提交 {engine}](https://github.com/cyanpotion/cyan_potion/tree/{engine})

在 Windows x64 上解压至短路径。将 Eclipse Temurin JDK 25 设为 JAVA_HOME 并把其 bin 目录放到 PATH 首位。
在本目录的 PowerShell 中运行 `./scripts/build-laevateinn.ps1 -SkipTests`。首次构建需联网下载 Maven 和依赖，
或预备相应缓存。游戏 JAR 和 runtime-classpath.txt 位于 {GAME}/target/，引擎 JAR 位于
{first}{ENGINE}/src/base/target/ 和 {ENGINE}/src/engine-mcp/target/。

按同批清单核对重建结果时，请使用干净的解压目录。在上述构建成功后运行
`py -3 -I -B -X utf8 verify_rebuild.py`。脚本先比对{"三" if i18n else "两"}个引擎 JAR 和游戏的 Maven JAR。
若游戏 JAR 摘要不同，再按独立编译方式使用 Temurin 25.0.5.1+2 的 javac 和同版类路径重建游戏，
并复核 SHA-256。临时副本用完即清理，保留 Maven 产物。请只在已核验来源的包中执行脚本。

打包另需 Python 3.11+ 和平台运行库等输入，见 [{GAME}/packaging/README.md]({GAME}/packaging/README.md)。
{licenses}引擎许可见 [{ENGINE}/LICENSE]({ENGINE}/LICENSE)，
画面与声音见[素材记录]({GAME}/docs/asset-provenance.md)。第三方组件保留各自声明与许可。

根 pom.xml 只聚合发行所用模块。本页、根 pom.xml、verify_rebuild.py 和 RUNTIME.sha256 由附包工具生成，
其余文件来自上述提交。未附其他游戏、Java 测试、完整 Maven 缓存或平台运行时。
RUNTIME.sha256 列出两个发行目录共用的{"四" if i18n else "三"}个原件，以各平台根目录为准。
这些摘要用于核对发行文件，重建时编译参数、清单和 ZIP 元数据都可能影响 JAR 字节。
""".encode()


def git(repo, *args, data=b""):
    result = subprocess.run(["git", "--no-replace-objects", "-C", repo, *args], input=data,
                            capture_output=True, env={**os.environ, "GIT_NO_LAZY_FETCH": "1",
                                                       "GIT_ALLOW_PROTOCOL": "", "GIT_TERMINAL_PROMPT": "0"})
    if result.returncode:
        raise ValueError("Missing local Git objects. Check the game commit and initialized engine submodule.")
    return result.stdout


def engine_commit(commit):
    if not re.fullmatch("[a-f0-9]{40}", commit) or git(ROOT, "cat-file", "-t", commit) != b"commit\n":
        raise ValueError("Supply the full game commit ID.")
    entry = git(ROOT, "ls-tree", commit, "--", ENGINE).decode()
    match = re.fullmatch(rf"160000 commit ([a-f0-9]{{40}})\t{ENGINE}\n", entry)
    if not match:
        raise ValueError("Missing Cyan Potion gitlink.")
    return match[1]


def sources(repo, commit, paths, optional=()):
    """Read only named tracked blobs. Ignore checkout filters, local edits and submodule HEAD."""
    entries = {}
    tree = git(repo, "ls-tree", "-rz", commit, "--", *paths, *optional)
    for row in tree.split(b"\0")[:-1]:
        fields, name = row.split(b"\t", 1)
        mode, kind, oid = fields.split()
        path = name.decode()
        selected = (path in paths or path in optional) and path not in SUBTREES
        for folder, pattern in SUBTREES.items():
            if path.startswith(folder + "/"):
                selected = re.fullmatch(pattern, path[len(folder) + 1:])
                break
        if (not selected or mode not in (b"100644", b"100755") or kind != b"blob"
                or not re.fullmatch(r"[\w.+/-]+", path)
                or any(part in ("", ".", "..", ".git") or part.endswith(".") for part in path.lower().split("/"))
                or path.lower() in entries):
            raise ValueError("Unsafe source tree entry.")
        entries[path.lower()] = (path, int(mode, 8), oid)
    for name in paths:
        if not any(path == name or path.startswith(name + "/") for path, _, _ in entries.values()):
            raise ValueError(f"Missing required source: {name}")
    names = sorted(entries.values())
    blobs = git(repo, "cat-file", "--batch", data=b"".join(oid + b"\n" for _, _, oid in names))
    offset = 0
    for path, mode, expected in names:
        start = blobs.index(b"\n", offset) + 1
        oid, kind, size = blobs[offset:start].split()
        end = start + int(size)
        if oid != expected or kind != b"blob" or blobs[end:end + 1] != b"\n":
            raise ValueError(f"Missing source blob: {path}")
        yield path, mode, blobs[start:end]
        offset = end + 1


def digest(path):
    with local.checked_path(path, directory=False).open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def runtime(platform, modules=ENGINE_MODULES):
    """Use fixed filenames with a validated Maven version. Never resolve arbitrary manifest entries."""
    manifest = local.checked_path(platform / "SHA256SUMS", directory=False).read_text("utf-8").splitlines()
    names = ["app/laevateinn.jar"]
    if "i18n" not in modules and any(line[66:].startswith("lib/i18n-") for line in manifest):
        raise ValueError("Unexpected i18n JAR for the pinned engine.")
    for artifact in modules:
        prefix = f"lib/{artifact}-"
        matches = [line[66:] for line in manifest if line[66:].startswith(prefix)]
        if len(matches) != 1 or not re.fullmatch(prefix + r"[0-9][\w.+-]*\.jar", matches[0], re.ASCII):
            raise ValueError(f"Expected one {artifact} JAR.")
        names.append(matches[0])
    if len({name.removeprefix(f"lib/{artifact}-") for name, artifact in zip(names[1:], modules)}) != 1:
        raise ValueError("Mixed engine JAR versions.")
    rows = [f"{digest(platform / name)}  {name}" for name in names]
    if any([line for line in manifest if line[66:] == name] != [row] for name, row in zip(names, rows)):
        raise ValueError("Game or engine JAR does not match SHA256SUMS.")
    return ("\n".join(rows) + "\n").encode()


def language_files(paths, before_forms=False):
    """Only accept matching pairs of flat dictionaries in the two supported languages."""
    paths = set(paths)
    required = set(BASE_LANGUAGES)
    if not before_forms:
        required.update(f"{I18N}/{tag}/forms.json" for tag in LOCALES)
    for path in paths - required:
        match = re.fullmatch(r"resources/i18n/(?:en|zh-CN)/([a-zA-Z0-9][\w-]*\.json)", path, re.ASCII)
        if not match:
            raise ValueError(f"Unexpected language file: {path}")
        required.update(f"{I18N}/{tag}/{match[1]}" for tag in LOCALES)
    if missing := required - paths:
        raise ValueError(f"Missing language file: {min(missing)}")
    if len({path.lower() for path in paths}) != len(paths):
        raise ValueError("Ambiguous language file names.")
    return sorted(paths)


def committed_languages(commit):
    paths = git(ROOT, "ls-tree", "-rz", "--name-only", commit, "--", I18N)
    return language_files(paths.decode().split("\0")[:-1], commit == BEFORE_FORMS)


def check_itch_client(jar, public_id):
    """Allow an offline build or the single public identifier from this build's sources."""
    count = jar.namelist().count(ITCH_CLIENT)
    if public_id is None and not count:
        return
    if public_id is not None and not re.fullmatch(rb"[A-Za-z0-9._~-]*", public_id.strip()):
        raise ValueError(f"Expected only a public client ID in {ITCH_CLIENT}.")
    if (public_id is None or count != 1 or jar.getinfo(ITCH_CLIENT).file_size != len(public_id)
            or jar.read(ITCH_CLIENT) != public_id):
        raise ValueError(f"Game JAR differs from the source: {ITCH_CLIENT}")


def check_game_jar(commit, jar_path):
    """Use the release commit's POM, even if the current checkout has since changed licenses."""
    paths = ("LICENSE", f"{GAME}/pom.xml")
    files = {name: data for name, _, data in sources(ROOT, commit, paths, (NOTICE, ITCH_RESOURCE))}
    pom = files[f"{GAME}/pom.xml"]
    try:
        project = ElementTree.fromstring(pom)
    except ElementTree.ParseError as exc:
        raise ValueError("Invalid game POM.") from exc
    names = [item.text for item in project.findall("{*}licenses/{*}license/{*}name")]
    if project.findtext("{*}properties/{*}module.license.directory") != "${project.basedir}/../..":
        raise ValueError("Expected the game POM to reference the root license.")
    checksum = hashlib.sha256(files["LICENSE"]).hexdigest()
    expected = {JAR_POM: pom, "META-INF/LICENSE": files["LICENSE"]}
    if names == ["AGPL-3.0-only"] and checksum == AGPL_SHA256:
        if b"SPDX-License-Identifier: AGPL-3.0-only" not in files.get(NOTICE, b"").splitlines():
            raise ValueError("Missing or inconsistent game META-INF/NOTICE.")
        expected["META-INF/NOTICE"] = files[NOTICE]
    elif names != ["GPL-3.0-or-later"] or checksum != LEGACY_SHA256 or NOTICE in files:
        raise ValueError("Inconsistent game license files or unsupported POM declaration.")
    # runtime() already verified that both platforms have the same game JAR.
    with ZipFile(local.checked_path(jar_path, directory=False)) as jar:
        check_itch_client(jar, files.get(ITCH_RESOURCE))
        if NOTICE not in files and "META-INF/NOTICE" in jar.namelist():
            raise ValueError("Unexpected game META-INF/NOTICE in a legacy JAR.")
        for name, data in expected.items():
            if (jar.namelist().count(name) != 1 or jar.getinfo(name).file_size != len(data)
                    or jar.read(name) != data):
                raise ValueError(f"Game JAR differs from the release commit: {name}")
    return NOTICE in files


def write(stream, commit, windows, linux):
    engine = engine_commit(commit)
    note = local.checked_path(windows.parent / "SOURCE-MATERIALS.md", directory=False).read_text("utf-8")
    records = [line for line in note.splitlines() if line.startswith("游戏提交 ")]
    if windows.parent != linux.parent or records != [f"游戏提交 {commit}，引擎提交 {engine}。"]:
        raise ValueError("Source commits do not match the release record.")
    i18n = bool(git(ROOT / ENGINE, "ls-tree", engine, "--", "src/i18n/pom.xml"))
    modules = (*ENGINE_MODULES, "i18n") if i18n else ENGINE_MODULES
    hashes = runtime(windows, modules)
    if runtime(linux, modules) != hashes:
        raise ValueError("Windows and Linux need the same game and engine JARs.")
    agpl = check_game_jar(commit, windows / "app/laevateinn.jar")
    with ZipFile(stream, "w") as archive:
        def add(path, data, mode=0o100644):
            info = ZipInfo(path)
            info.create_system = 3
            info.external_attr = mode << 16
            archive.writestr(info, data)

        add("README.md", readme(commit, engine, agpl, i18n))
        add("RUNTIME.sha256", hashes)
        add("pom.xml", build_pom(modules))
        add("verify_rebuild.py", verify_rebuild(modules))
        icons = ()
        translations = ()
        if "settings/LaevateinnSettings.x8l" in GAME_FILES:
            translations = committed_languages(commit) if i18n else (f"{GAME}/packaging/text.x8l",)
            # Historical releases used the demo icon and had no shortcut helper.
            if git(ROOT, "ls-tree", commit, "--", f"{GAME}/packaging/Create-Shortcut.cmd"):
                icons = ("resources/www/icon/laevateinn.png", "resources/www/icon/laevateinn.ico",
                         f"{GAME}/packaging/Create-Shortcut.cmd", f"{GAME}/packaging/BuildIcon.java")
            else:
                icons = ("resources/www/icon/icon.png",)
        for name, mode, data in sources(ROOT, commit, (*GAME_FILES, *icons, *translations), OPTIONAL):
            if name.startswith(I18N + "/"):
                for platform in (windows, linux):
                    if digest(platform / name) != hashlib.sha256(data).hexdigest():
                        raise ValueError(f"{platform.name} language file differs from the release commit: {name}")
            add(name, data, mode)
        files = ENGINE_FILES + I18N_FILES if i18n else ENGINE_FILES
        for name, mode, data in sources(ROOT / ENGINE, engine, files):
            add(f"{ENGINE}/{name}", data, mode)


def bundle(commit, windows, linux, output):
    parent = local.checked_path(output.parent)
    if os.path.lexists(output):
        raise FileExistsError(f"Refusing to overwrite {output.name}")
    with tempfile.TemporaryDirectory(dir=parent, prefix=".game-sources-") as folder:
        stage = Path(folder) / NAME
        with stage.open("xb") as stream:
            write(stream, commit, windows, linux)
        local.publish(local.checked_path(stage, directory=False), output)


def verify(commit, windows, linux, archive):
    """Reproduce the complete ZIP rather than trusting any names, contents or checksums from it."""
    actual = digest(archive)
    with tempfile.TemporaryFile() as stream:
        write(stream, commit, windows, linux)
        stream.seek(0)
        if hashlib.file_digest(stream, "sha256").hexdigest() != actual:
            raise ValueError("Game source ZIP does not match these commits and platform JARs.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    for action in ("bundle", "verify"):
        command = commands.add_parser(action, allow_abbrev=False)
        command.add_argument("--commit", required=True)
        command.add_argument("--release-root", type=Path, required=True)
        command.add_argument("--output" if action == "bundle" else "--archive", dest="path", type=Path, required=True)
    args = parser.parse_args()
    operation = bundle if args.command == "bundle" else verify
    operation(args.commit, args.release_root / "windows", args.release_root / "linux", args.path)
    print(f"{digest(args.path)}  {args.path.name}")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, BadZipFile) as failure:
        sys.exit(f"Game source preparation failed: {failure}")
