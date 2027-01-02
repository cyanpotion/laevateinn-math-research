"""Windows release station. Stage verified archives without publishing or touching player data."""
import csv
import importlib.util
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
GAME = ROOT / "src/laevateinn-math-research"
KIT = GAME / "packaging"
sys.path.insert(0, str(HERE))
sys.path.insert(0, str(KIT))
import distribution as channel
import verify_source_kits as kits

jdk = kits.temurin_sources
codex = kits.package.codex
PY = [sys.executable, "-I", "-B", "-X", "utf8"]


def run(*cmd, cwd=ROOT):
    subprocess.run(cmd, check=True, cwd=cwd)


def fetch(cache, url, expected):
    """Use a fixed digest for every input, including downloads restored after a failed run."""
    cache.mkdir(parents=True, exist_ok=True)
    path = cache / url.rsplit("/", 1)[-1]
    if not url.startswith("https://"):
        raise ValueError("Expected HTTPS input")
    if not path.exists():
        with tempfile.TemporaryDirectory(dir=cache) as work:
            tmp = Path(work) / path.name
            run("curl.exe", "--proto", "=https", "--proto-redir", "=https", "--retry", "3",
                "--retry-all-errors", "--connect-timeout", "30", "-fsSL", url, "-o", tmp)
            if channel.sha(tmp) != expected:
                raise ValueError("Input digest mismatch: " + path.name)
            tmp.rename(path)
    if channel.sha(path) != expected:
        raise ValueError("Existing cache mismatch: " + path.name)
    return path


def classpath(cache, work):
    """Supply source classifiers and Linux natives without modifying the Maven repository."""
    with (KIT / "licenses/dependencies/SOURCES.tsv").open(encoding="utf8") as f:
        pins = {row["jar"]: row for row in csv.DictReader(f, delimiter="\t")}
    paths = []
    for item in (GAME / "target/runtime-classpath.txt").read_text("utf-8-sig").strip().split(os.pathsep):
        jar = Path(item)
        if jar.name in pins or "-natives-" in jar.name:
            out = work / "deps" / jar.parent.parent.name / jar.parent.name
            out.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(jar, out / jar.name)
            if jar.name in pins:
                row = pins[jar.name]
                src = fetch(cache, row["source_url"], row["source_sha256"])
                shutil.copyfile(src, out / src.name)
            else:
                for platform in channel.FILES:
                    target = kits.package.native_variant(jar, platform)
                    if target == jar:
                        continue
                    url = f"https://repo.maven.apache.org/maven2/org/lwjgl/{jar.parent.parent.name}/{jar.parent.name}/{target.name}"
                    lib = fetch(cache, url, kits.package.LWJGL["jars"][target.name])
                    shutil.copyfile(lib, out / target.name)
            jar = out / jar.name
        paths.append(str(jar))
    manifest = work / "runtime-classpath.txt"
    manifest.write_text(os.pathsep.join(paths), "utf8")
    return manifest


def runtime(cache, platform):
    name = getattr(jdk, platform.upper())
    sidecar = name + ".sha256.txt"
    signature = fetch(cache, jdk.url(sidecar), jdk.ASSETS[sidecar][1]).read_bytes()
    jdk.check_metadata(sidecar, signature)
    jre = fetch(cache, jdk.url(name), signature.decode().split()[0])
    pin = codex.PACKAGES[platform + "-x64"]
    archive = fetch(cache, f"{codex.RELEASE}/codex-package-{pin.target}.tar.gz", pin.archive_sha256)
    return jre, archive


def launcher(downloads, work):
    folder = work / "launcher"
    folder.mkdir()
    for name in channel.EXTRA:
        shutil.copyfile(HERE / "steam" / name, folder / name)
    with zipfile.ZipFile(downloads / channel.FILES["windows"]) as z:
        (folder / "laevateinn.ico").write_bytes(z.read("windows/resources/www/icon/laevateinn.ico"))
    shell = Path(shutil.which("x86_64-w64-mingw32-gcc") or "gcc").with_name("bash.exe")
    run(shell if shell.exists() else "bash", "build.sh", cwd=folder)
    return folder / "Laevateinn.exe"


def verifier():
    spec = importlib.util.spec_from_file_location("verify_release", HERE / "verify-release.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def compile_and_test(work, cache, previous, commit):
    bundle = work / "bundle"
    bundle.mkdir()
    for mod in ("prepare_font", "prepare_openal"):
        run(*PY, KIT / (mod + ".py"))
    tools = kits.package.prepare_font.ROOT / "runtimes/laevateinn-toolchain"
    run("powershell.exe", "-NoProfile", "-File", HERE / "build-laevateinn.ps1", "-SkipTests")
    cp = classpath(cache, work)
    for platform in channel.FILES:
        run(*PY, KIT / "prepare_tools.py", platform, tools, "--download")
        jre, archive = runtime(cache, platform)
        run(*PY, KIT / "package.py", "--platform", platform, "--output", bundle / platform,
            "--classpath", cp, "--jre", jre, "--codex-archive", archive)
        run("node", KIT / "verify-inventory.mjs", platform, bundle / platform)
    for name in (kits.JAVA, kits.VOICE, kits.BWRAP):
        shutil.copyfile(previous / name, bundle / name)
    engine = subprocess.check_output(["git", "rev-parse", f"{commit}:engine/cyan_potion"], cwd=ROOT).decode().strip()
    (bundle / "SOURCE-MATERIALS.md").write_text(
        (KIT / "SOURCE-MATERIALS.md").read_text("utf8") + f"\n游戏提交 {commit}，引擎提交 {engine}。\n",
        encoding="utf8", newline="\n")
    run(*PY, KIT / "game_sources.py", "bundle", "--commit", commit, "--release-root", bundle,
        "--output", bundle / kits.game_sources.NAME)
    sums = kits.release_sums(bundle, commit)
    (bundle / "SHA256SUMS").write_text("".join(f"{v}  {k}\n" for k, v in sums.items()), "ascii", newline="\n")
    for flags in (["--headless"], []):
        run("node", KIT / "verify-windows.mjs", bundle / "windows", *flags)
    verifier().extract(previous / channel.FILES["windows"], work / "previous", "windows")
    run("node", KIT / "verify-upgrade.mjs", work / "previous/windows", bundle / "windows")
    return bundle


def prepare(folder, previous, cache, tag, commit):
    if os.name != "nt":
        raise RuntimeError("Packaging requires the Windows release station")
    verifier().verify_files(previous)
    jhome = ROOT / ".jdk/temurin-25"
    if channel.sha(jhome / "release") != jdk.RUNTIMES["windows"][1]:
        raise ValueError("Check the pinned Temurin JDK before building")
    os.environ.update(JAVA_HOME=str(jhome), PATH=str(jhome / "bin") + os.pathsep + os.environ["PATH"])
    downloads = folder / "downloads"
    with tempfile.TemporaryDirectory(dir=folder, prefix="building-") as tmp:
        work = Path(tmp)
        if not downloads.exists():
            bundle = compile_and_test(work, cache, previous, commit)
            run(*PY, HERE / "archive-release.py", bundle, work / "downloads")
            verifier().verify(work / "downloads", commit)
            (work / "downloads").rename(downloads)
        else:
            verifier().verify(downloads, commit)
        if not (folder / "depots").exists():
            channel.stage(downloads, work / "depots", launcher(downloads, work), tag, commit)
            (work / "depots").rename(folder / "depots")
