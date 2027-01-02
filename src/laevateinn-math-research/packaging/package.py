"""Stage a desktop distribution from local release inputs, without executing the supplied binaries."""
import argparse
from binascii import crc32
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import struct
import sys
import tarfile
import tempfile
import wave
import xml.etree.ElementTree as ET
from zipfile import BadZipFile, ZipFile, ZipInfo

HERE = Path(__file__).absolute().parent
GAME = HERE.parent
ROOT = GAME.parents[1]
ENGINE = ROOT / "engine/cyan_potion"
sys.path.insert(0, str(HERE))
sys.path.insert(0, str(GAME / "tools"))
import install_codex as codex
import game_sources
import prepare_font
import prepare_tools
import sync_public_rules as rules

MODULE = "laevateinn-math-research"
AGPL_SHA256 = "0d96a4ff68ad6d4b6f1f30f713b18d5184912ba8dd389f86aa7710db079abcb0"
STEAM_CLIENT = "steamworks4j-1.10.0.jar"
STEAM_CLIENT_SHA256 = "2da3d053f0405b6aeb68f94ab281f8eb827e7a9fc66230b7efb077be8aec2d64"
STEAM_JAVA = "steamworks4j-1.10.0-java.jar"
JBIG2 = "jbig2-imageio-3.0.3.jar"
JBIG2_SHA256 = "c80110fda57128563d3d0656bff78da8bf35a934cf54edfa10e8b76fc6389929"
ZXING = "core-3.5.1.jar"
ZXING_LICENSE_SHA256 = "88077f197552f77cf89f8af63b587d4cba3f0cc8311d2731ca1b91e1c7ebcc08"
AUTOLINK = "autolink-0.11.0.jar"
AUTOLINK_LICENSE_SHA256 = "2d7b0f54def673747d75e8399c26f313ac1ee3e00dc86d2c488ebd0b790bb022"
MAIN = "com.xenoamess.cyan_potion.laevateinn.window.MathematicalDays"
FONT = "engine/cyan_potion/resources/www/fonts/" + prepare_font.NAME
WORKSPACE_FONT = "engine/cyan_potion/resources/www/fonts/SourceHanSans-Normal.ttc"
SETTINGS = "settings/LaevateinnSettings.x8l"
PINS = f"codex-{codex.VERSION}.properties"
CUES = {f"laevateinn/music/{track}.wav" for track in ("theme", "question", "draw", "gold", "bells")}
SCORES = {f"laevateinn/music/{track}.ogg" for track in (
    "office", "morning", "shelf", "tea", "reading", "margin", "proof", "lamp")}
MUSIC = CUES | SCORES
EXPRESSIONS = {"art/studio-laugh.png", "art/studio-puzzle.png", "art/studio-faces.png"}
CARD_SKINS = ("campus", "orbit", "paper", "print", "ink", "glass", "folded", "plan", "crystal", "chalk")
TOPIC_CARDS = {f"art/topic-cards/{key}.png" for key in CARD_SKINS}
DISCARD_CARDS = {f"art/topic-cards/discard/{key}.png" for key in CARD_SKINS}
# StudioDrawArtwork loads these exact enum names, including case, on both platforms.
DRAW_SUBJECTS = ("AC", "AG", "AP", "AT", "CA", "CO", "CT", "CV", "DG", "DS", "FA", "GM", "GN", "GR", "GT", "HO",
                 "IT", "KT", "LO", "MG", "MP", "NA", "NT", "OA", "OC", "PR", "QA", "RA", "RT", "SG", "SP", "ST")
DRAW_POOLS = ("MIXED", "ALGEBRA", "NUMBER", "ANALYSIS", "GEOMETRY", "DISCRETE", "PROBABILITY", "LOGIC", "APPLIED")
DRAW_PORTRAITS = {f"art/draw-pools/{subject}.png" for subject in DRAW_SUBJECTS}
DRAW_SCENES = {f"art/draw-pools/scenes/{pool}.png" for pool in DRAW_POOLS}
# Each skin keeps its six horizontal tiles and adds a separate F card.
CARD_HEADER = struct.pack(">I4sII", 13, b"IHDR", 6 * 224, 278)
DISCARD_HEADER = struct.pack(">I4sII", 13, b"IHDR", 224, 278)
DRAW_HEADER = struct.pack(">I4sII", 13, b"IHDR", 1672, 941)
PNG_LAYOUTS = {
    **dict.fromkeys(TOPIC_CARDS, (CARD_HEADER, "1344x278 topic-card sheet")),
    **dict.fromkeys(DISCARD_CARDS, (DISCARD_HEADER, "224x278 discard card")),
    **dict.fromkeys(DRAW_PORTRAITS | DRAW_SCENES, (DRAW_HEADER, "1672x941 draw-pool image")),
}
PUBLIC = {*rules.PACKAGE, *rules.OPTIONAL_TESTS}
WORKSPACE_ENTRY = re.compile(r"(?:^|[/\\._+-])research[-_.]workspaces(?:[/\\._+-]|$)", re.I | re.ASCII)
JAVA_MODULES = {"java.base", "java.desktop", "java.management", "java.net.http", "jdk.httpserver", "jdk.management"}
# The commonx 0.13.1 Maven source jar omits its two Java 9 overrides.
COMMONX_JAVA9 = {
    "AtomicBooleanUtilsx.java": "59b0f9f683ec24ab1ee9bd5a1da44adc9988a572403b2200fa76bd1df8ebd72e",
    "AtomicBooleanx.java": "6c30fb9cd0964430d960187267392327e0a69e476467c1f6f4eca6b1e9cc03a5",
}


def in_paper_workspace(path):
    return any(part.casefold() == "research-workspaces" for part in path.absolute().parts)


def copy(source, destination):
    """Only named, ordinary files. Never recurse through an application data directory."""
    source = codex.checked_path(source, directory=False)
    destination.parent.mkdir(parents=True, exist_ok=True)
    with source.open("rb") as reader, destination.open("xb") as writer:
        shutil.copyfileobj(reader, writer, 1024 * 1024)
    return destination


def steam_java(source, destination):
    """GameManager links Steam callbacks even with runWithSteam=0. Keep only the pinned client classes."""
    source = codex.checked_path(source, directory=False)
    with source.open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != STEAM_CLIENT_SHA256:
            raise ValueError("Unexpected steamworks4j client SHA-256.")
        stream.seek(0)
        destination.parent.mkdir(parents=True, exist_ok=True)
        with ZipFile(stream) as client, ZipFile(destination, "x") as output:
            for name in sorted(client.namelist()):
                if re.fullmatch(r"com/codedisaster/steamworks/[\w$]+\.class", name, re.ASCII):
                    # Store unchanged bytecode with fixed ZIP metadata on every host.
                    entry = ZipInfo(name, (2000, 1, 1, 0, 0, 0))
                    entry.create_system = 3
                    output.writestr(entry, client.read(name))
    return destination


def digest(file):
    with file.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


LWJGL_INDEX = "licenses/lwjgl/SOURCES.json"
LWJGL_SHA256 = "9616da16e09004368edb9bceaa25f1d0b4de704733049351be7fedc308e197da"
SUPPLEMENTAL_SHA256 = "aca2d0e599b5a87a7bf7b5db1566dc7b0d09cf62ecaec28f1cf4b51ad41ff7b9"
OPENAL_SOURCE = "OpenAL-Soft-1.25.2-LWJGL-b874cc3-sources.tar.gz"
OPENAL_CACHE = prepare_font.ROOT / "runtimes/openal-soft-1.25.2" / OPENAL_SOURCE


def lwjgl_catalog():
    """Only the reviewed repository catalog can add files to the release."""
    data = codex.checked_path(HERE / LWJGL_INDEX, directory=False).read_bytes()
    if hashlib.sha256(data).hexdigest() != LWJGL_SHA256:
        raise ValueError("Unexpected LWJGL source catalog.")
    return json.loads(data)


LWJGL = lwjgl_catalog()


def lwjgl_notices(stage, archive):
    """Copy upstream texts and the exact LWJGL-CI source snapshot without unpacking it."""
    if digest(copy(HERE / LWJGL_INDEX, stage / LWJGL_INDEX)) != LWJGL_SHA256:
        raise ValueError("Unexpected LWJGL source catalog.")
    for files in LWJGL["notices"].values():
        for relative, record in files.items():
            if relative == "licenses/script/LWJGL3/LICENSE.md":
                notice = copy(ENGINE / relative, stage / relative)
                notice.write_bytes(notice.read_bytes().replace(b"\r\n", b"\n"))
            elif relative == "licenses/lwjgl/openal/" + OPENAL_SOURCE:
                try:
                    notice = copy(archive, stage / relative)
                except FileNotFoundError:
                    raise ValueError("Missing OpenAL Soft source archive. Run prepare_openal.py first "
                                     "or supply --openal-sources.") from None
            else:
                notice = copy(HERE / relative, stage / relative)
            if digest(notice) != record["sha256"]:
                raise ValueError(f"LWJGL notice or source SHA-256 mismatch: {relative}")


# Keep notices versioned with the verified release. Never copy arbitrary local files.
PROGGY_NOTICES = {
    "licenses/font/ProggyClean-LICENSE.txt": "fe61d069df303c697e04200f5f8232c2cb09dd3572f4357b323469f7d592d142",
    "licenses/font/ProggyClean-SOURCES.md": "49cb72c553965598d9b35b9b04c6dbe8e736dc4070b531cff0070e827eac5025",
}
CODEX_RUST_SHA256 = {
    "RUST-NOTICES.txt": "e1c81f82916cd59e86c636c337730a6a8e7956fc21d8e1091f11f3681402d3a3",
    "RUST-SOURCES.tsv": "c2468feb51a13033301ab3866a7e18a06e4999c0cefa0396b583cd7e03989e91",
    "GIT-SOURCES.tsv": "c27f4fd6c04e6f382d7a904a4a4a771ae90e3cab5d4ddcf56aed92cbe07dbc81",
}
CODEX_NOTICES = (
    "Apache-2.0.txt", "NOTICE", "SOURCES.md", "Ratatui-LICENSE.txt", "WezTerm-LICENSE.txt",
    "NATIVE-SOURCES.md", "V8-LICENSE.txt", "rusty_v8-LICENSE.txt", "OpenSSL-LICENSE.txt",
    "ripgrep-COPYING.txt", "ripgrep-LICENSE-MIT.txt", "ripgrep-UNLICENSE.txt", "PCRE2-LICENCE.md",
    "pcre2-sys-LICENSE-MIT.txt", "sljit-LICENSE.txt", "bubblewrap-COPYING.txt", "libcap-License.txt",
    "libcap-NOTICE.txt", *CODEX_RUST_SHA256,
)


def codex_notices(stage):
    for name in CODEX_NOTICES:
        notice = copy(HERE / "licenses/codex" / name, stage / "licenses/codex" / name)
        if not notice.stat().st_size:
            raise ValueError(f"Empty Codex notice: {name}")
        if name in CODEX_RUST_SHA256 and digest(notice) != CODEX_RUST_SHA256[name]:
            raise ValueError(f"Codex Rust notice SHA-256 mismatch: {name}")


def windows_crt_notice(stage):
    """Keep the Temurin and voice runtime origins paired with the shipped DLLs."""
    name = "licenses/runtime/WINDOWS-CRT.md"
    source = copy(HERE / name, stage / name)
    if digest(source) != "8229e153ac0d80f59791796b402426dfdd337dd60700a0bbaf81d2fbb87b11ab":
        raise ValueError("Unexpected Windows CRT notice.")
    for line in source.read_text("utf-8").splitlines():
        if line.startswith("| runtime/"):
            path, _, expected = line.strip("| ").split(" | ")
            if digest(stage / path) != expected:
                raise ValueError(f"Update the Windows CRT origins for {path}.")


def proggy_notices(stage):
    """Nuklear includes a compressed copy of ProggyClean inside each native library."""
    for relative, checksum in PROGGY_NOTICES.items():
        if digest(copy(HERE / relative, stage / relative)) != checksum:
            raise ValueError(f"Unexpected ProggyClean notice: {relative}")


def stage_public_rules(public):
    """Use Git LF for bundled text only. Leave source files and private approvals untouched."""
    try:
        expected = {}
        for relative in sorted(PUBLIC):
            if not relative.endswith((".md", ".json", ".py")):
                raise ValueError()
            data = rules.read_file(rules.PUBLIC / relative).replace(b"\r\n", b"\n")
            # Reject binary data and stray CRs. Preserve the BOM, spacing and final newline as supplied.
            if re.search(r"[\x00-\x08\x0b-\x1f\x7f-\x9f]", data.decode("utf-8")):
                raise ValueError()
            destination = public / relative
            destination.parent.mkdir(parents=True, exist_ok=True)
            with destination.open("xb") as writer:
                writer.write(data)
            expected[relative] = hashlib.sha256(data).digest()

        # Check the staged allowlist, tool pins and actual bytes, including the optional tests.
        rules.check_package(public)
        for relative, checksum in expected.items():
            if hashlib.sha256(rules.read_file(public / relative)).digest() != checksum:
                raise ValueError()
    except (rules.InvalidEntry, *rules.INVALID):
        raise ValueError("Check the staged public rule paths, documents, templates and tools.") from None


def stage_source_han(stage, source):
    # Change just the path in the staged descriptor. Keep the checkout and engine assets untouched.
    settings = copy(ROOT / SETTINGS, stage / SETTINGS)
    original = settings.read_bytes()
    descriptor = ('defaultFontResourceURI=["com.xenoamess.cyan_potion.base.visual.Font",'
                  f'"ttfFile","{WORKSPACE_FONT}"]').encode("ascii")
    lines = [line.strip() for line in original.splitlines()]
    if (original.count(b"defaultFontResourceURI") != 1 or descriptor not in lines
            or original.count(WORKSPACE_FONT.encode("ascii")) != 1 or b"runWithSteam=0" not in lines):
        raise ValueError("Check the game settings and the release font before packaging.")
    settings.write_bytes(original.replace(WORKSPACE_FONT.encode("ascii"), FONT.encode("ascii")))
    data = prepare_font.read_local(source)
    destination = stage / FONT
    destination.parent.mkdir(parents=True, exist_ok=True)
    with destination.open("xb") as writer:
        writer.write(data)

    notices = "licenses/font/source-han-sans"
    # The engine copy of Adobe's license omits the final LF. Restore the exact upstream bytes.
    license_file = copy(ENGINE / notices / "LICENSE", stage / notices / "LICENSE")
    license_file.write_bytes(license_file.read_bytes().replace(b"\r\n", b"\n").rstrip(b"\n") + b"\n")
    if digest(license_file) != "9d30aaa9b7278806d2cacbf272b748a84d1bfd97efcc53bba1be4eb0be20c1c4":
        raise ValueError("Unexpected Adobe Source Han Sans 2.000R license.")
    sources = copy(HERE / notices / "SOURCES.md", stage / notices / "SOURCES.md")
    if digest(sources) != "38e21f2e230ca5820efd8899ac6b0c28fec0e3ca83ef850d65acaba32a8eb790":
        raise ValueError("Unexpected Adobe Source Han Sans source index.")


def game_license(stage):
    if digest(copy(ROOT / "LICENSE", stage / "LICENSE")) != AGPL_SHA256:
        raise ValueError("Unexpected AGPL-3.0-only game license.")


def check_dictionary(path, seen):
    def check_entries(pairs):
        for key, text in pairs:
            if not key.strip() or not isinstance(text, str) or key in seen:
                raise ValueError(f"Invalid or duplicate translation in {path}: {key}")
            seen.add(key)
        return dict(pairs)

    try:
        entries = json.loads(path.read_text("utf8"), object_pairs_hook=check_entries)
    except json.JSONDecodeError as error:
        raise ValueError(f"Invalid language file {path}: {error}") from None
    if not isinstance(entries, dict):
        raise ValueError(f"Expected a translation dictionary: {path}")


def stage_languages(stage):
    """Stage the same dictionaries the engine discovers, without following directory links."""
    packs = ROOT / game_sources.I18N
    manifest = f"{game_sources.I18N}/languages.json"
    paths = [manifest]
    for tag in game_sources.LOCALES:
        paths.extend(path.relative_to(ROOT).as_posix() for path in codex.checked_path(packs / tag).iterdir())
    seen = {tag: set() for tag in game_sources.LOCALES}
    for name in game_sources.language_files(paths):
        path = copy(ROOT / name, stage / name)
        if name != manifest:
            check_dictionary(path, seen[path.parent.name])
    if unmatched := seen["en"] ^ seen["zh-CN"]:
        raise ValueError(f"English and Chinese translation keys differ: {min(unmatched)}")


def public_assets(stage, source_han_font):
    stage_public_rules(stage / "math_research_public")
    stage_source_han(stage, source_han_font)
    stage_languages(stage)
    icon = "resources/www/icon/laevateinn.png"
    copy(ROOT / icon, stage / icon)
    for shader in ("gui.vs", "gui.fs", "shader.vs", "shader.fs"):
        copy(ROOT / "resources/shaders" / shader, stage / "resources/shaders" / shader)
    game_license(stage)
    copy(ENGINE / "LICENSE", stage / "licenses/cyan_potion/LICENSE")
    proggy_notices(stage)
    for path in ("font/source-han-sans/url.txt",
                 "script/LWJGL3/url.txt", "script/JOML/LICENSE",
                 "script/JXINPUT/LICENSE", "script/log4j/LICENSE"):
        copy(ENGINE / "licenses" / path, stage / "licenses" / path)


def windows_assets(stage):
    icon = "resources/www/icon/laevateinn.ico"
    copy(ROOT / icon, stage / icon)
    script = "Create-Shortcut.cmd"
    template = codex.checked_path(HERE / script, directory=False)
    (stage / script).write_text(template.read_text("ascii"), encoding="ascii", newline="\r\n")


def check_music(stream, track):
    if track in SCORES:
        # The Java tests decode every track. Reject stale or truncated copies in a rebuilt jar.
        with (GAME / "src/main/resources" / track).open("rb") as reference:
            header = stream.read(35)
            if (not header.startswith(b"OggS") or b"\x01vorbis" not in header
                    or header != reference.read(35)):
                raise ValueError(f"Invalid Vorbis score: {track}")
            while block := reference.read(65536):
                if block != stream.read(len(block)):
                    raise ValueError(f"Changed Vorbis score: {track}")
            if stream.read(1):
                raise ValueError(f"Extra data in Vorbis score: {track}")
        return
    try:
        with wave.open(stream, "rb") as audio:
            if (audio.getnchannels() != 2 or audio.getsampwidth() != 2 or not audio.getnframes()
                    or not 8000 <= audio.getframerate() <= 192000 or audio.getcomptype() != "NONE"):
                raise ValueError(f"Expected stereo 16-bit PCM: {track}")
            # A WAV truncated before archiving still has a valid ZIP CRC. Count bytes
            # through EOF so a partial last frame cannot be rounded down unnoticed.
            expected = audio.getnframes() * audio.getnchannels() * audio.getsampwidth()
            actual = 0
            while block := audio.readframes(16384):
                actual += len(block)
            if actual != expected:
                raise ValueError(f"Incomplete PCM frames in {track}: expected {expected} bytes, read {actual}.")
    except (wave.Error, EOFError, struct.error) as error:
        raise ValueError(f"Invalid WAV file: {track}") from error


def game_jar(source, stage, platform):
    name = "app/laevateinn.jar"
    with ZipFile(copy(source, stage / name)) as jar:
        metadata = f"META-INF/maven/com.xenoamess.cyan_potion/{MODULE}"
        notices = {"META-INF/LICENSE": ROOT / "LICENSE",
                   "META-INF/NOTICE": GAME / "src/main/resources/META-INF/NOTICE"}
        images = {"art/studio.png", *EXPRESSIONS, *PNG_LAYOUTS}
        assets = {*MUSIC, *images, "META-INF/MANIFEST.MF", *notices,
                  metadata + "/pom.properties", metadata + "/pom.xml", "story/prologue.json",
                  "log4j.properties", PINS}
        files = [item.filename for item in jar.infolist() if not item.is_dir()]
        if not MUSIC.issubset(files):
            raise ValueError("Missing music in game jar: " + ", ".join(sorted(MUSIC.difference(files))))
        if missing := TOPIC_CARDS.difference(files):
            raise ValueError("Missing topic-card sheets in game jar: " + ", ".join(sorted(missing)))
        if missing := DISCARD_CARDS.difference(files):
            raise ValueError("Missing discard cards in game jar: " + ", ".join(sorted(missing)))
        if missing := (DRAW_PORTRAITS | DRAW_SCENES).difference(files):
            raise ValueError("Missing draw-pool images in game jar: " + ", ".join(sorted(missing)))
        for entry, path in notices.items():
            expected = codex.checked_path(path, directory=False).read_bytes()
            if (entry not in files or not expected.strip() or jar.getinfo(entry).file_size != len(expected)
                    or jar.read(entry) != expected):
                raise ValueError(f"Missing or changed {entry} in game jar.")
        if not assets.issubset(files) or MAIN.replace(".", "/") + ".class" not in files:
            raise ValueError("Expected the built desktop game jar with its art, story and Codex pins.")
        client = GAME / "src/main/resources" / game_sources.ITCH_CLIENT
        public_id = codex.checked_path(client, directory=False).read_bytes() if os.path.lexists(client) else None
        game_sources.check_itch_client(jar, public_id)
        if public_id is not None:
            assets.add(game_sources.ITCH_CLIENT)
        if any(WORKSPACE_ENTRY.search(name) for name in jar.namelist()) or len(set(files)) != len(files) or any(
                entry not in assets and not re.fullmatch(r"com/xenoamess/cyan_potion/laevateinn/[\w$/-]+\.class", entry)
                for entry in files):
            raise ValueError("Unexpected game jar contents. Rebuild from clean sources.")
        for track in MUSIC:
            with jar.open(track) as stream:
                check_music(stream, track)
        for image in images:
            with jar.open(image) as stream:
                if stream.read(8) != b"\x89PNG\r\n\x1a\n":
                    raise ValueError(f"Missing PNG data in {image}.")
                if image in PNG_LAYOUTS:
                    header = stream.read(25)  # Length, IHDR, 13 bytes of image metadata, CRC.
                    expected, shape = PNG_LAYOUTS[image]
                    if (len(header) != 25 or not header.startswith(expected)
                            or crc32(header[4:-4]) != int.from_bytes(header[-4:], "big")):
                        raise ValueError(f"Expected a {shape} in {image}.")
                    # PNG color type 6 carries an explicit alpha channel. Check the IHDR only.
                    if image in DISCARD_CARDS and (header[16] not in (8, 16) or header[17:21] != bytes((6, 0, 0, 0))):
                        raise ValueError(f"Expected a non-interlaced RGBA PNG in {image}.")
        if bad := jar.testzip():
            raise ValueError(f"Invalid file in game jar: {bad}")
        version = re.search(r"(?m)^version=([\w.+-]+)\r?$", jar.read(metadata + "/pom.properties").decode())
        if not version:
            raise ValueError("Game version unavailable.")
        # Java Properties lets a later entry override a matching line. Both
        # platforms ship the same jar and need the same unambiguous pins.
        expected = [f"{target}={entry.executable_sha256}".encode("ascii")
                    for target, entry in codex.PACKAGES.items()]
        if sorted(jar.read(PINS).splitlines()) != sorted(expected):
            raise ValueError(f"Expected the complete Codex executable pins in the {platform} game jar.")
        return name, version.group(1)


def native_variant(path, platform):
    """Resolve a different target's classifier only beside the same local artifact version."""
    name = path.name
    if "-natives-" not in name:
        return path
    if not re.fullmatch(r"lwjgl[\w.-]*-natives-(windows|linux)\.jar", name):
        raise ValueError(f"Unsupported native artifact: {name}")
    return path.with_name(name.split("-natives-")[0] + f"-natives-{platform}.jar")


def check_binary(stream, platform, name):
    """Check PE/ELF machine type independently of the archive name and release metadata."""
    header = stream.read(4096)
    if platform == "windows":
        offset = int.from_bytes(header[60:64], "little")
        match = header.startswith(b"MZ") and header[offset:offset + 6] == b"PE\0\0\x64\x86"
    else:
        match = header.startswith(b"\x7fELF\x02\x01") and header[18:20] == b"\x3e\0"
    if not match:
        raise ValueError(f"Expected a {platform} x64 binary in {name}.")


def license_locations(source, names):
    """Preserve notices inside jars and index them without exposing local repository paths."""
    notices = []
    if source.name.lower().startswith("lwjgl-"):
        if source.name not in LWJGL["jars"]:
            raise ValueError(f"Unreviewed LWJGL dependency: {source.name}")
        artifact = source.name.split("-" + LWJGL["version"])[0]
        notices.extend([LWJGL_INDEX, *LWJGL["notices"]["common"], *LWJGL["notices"].get(artifact, {})])
    for prefix, path in ((("engine-mcp-", "base-", "i18n-"), "cyan_potion/LICENSE"),
                         ("joml-", "script/JOML/LICENSE"), ("JXInput-", "script/JXINPUT/LICENSE")):
        if source.name.startswith(prefix):
            notices.append("licenses/" + path)
    if source.name.startswith("lwjgl-nuklear-") and "-natives-" in source.name:
        notices.extend(PROGGY_NOTICES)
    notices.extend("jar!/" + name for name in sorted(names) if re.fullmatch(
        r"(?i)(?:META-INF/|license/)?(?:[\w.+-]+-)?(?:licen[cs]e|notice|copying|copyright)(?:[._-][\w.-]+)?"
        r"|META-INF/licenses/[\w.+-]+", name))
    return ", ".join(notices)


def dependency_notices(stage, artifacts):
    """Supply reviewed notices and matching source jars for dependencies without bundled texts."""
    folder = "licenses/dependencies"
    source, target = HERE / folder, stage / folder
    copy(source / "SOURCES.md", target / "SOURCES.md")
    table = copy(source / "SOURCES.tsv", target / "SOURCES.tsv").read_text("utf-8").splitlines()
    if not table or table[0] != "jar\tsha256\tsource_sha256\tsource_url\tlicense":
        raise ValueError("Invalid dependency source index.")
    locations = {}
    for row in table[1:]:
        name, binary_hash, source_hash, _, license_file = row.split("\t")
        if (name not in artifacts or name in locations
                or not re.fullmatch(r"[\w+-][\w.+-]*\.txt", license_file, re.ASCII)):
            raise ValueError("Unexpected or duplicate dependency source record.")
        if digest(stage / "lib" / name) != binary_hash:
            raise ValueError(f"Dependency SHA-256 mismatch: {name}")
        sources = artifacts[name].with_name(artifacts[name].stem + "-sources.jar")
        if digest(copy(sources, target / sources.name)) != source_hash:
            raise ValueError(f"Source SHA-256 mismatch: {sources.name}")
        if not (target / license_file).exists():
            notice = copy(source / license_file, target / license_file)
            if not notice.stat().st_size:
                raise ValueError(f"Empty dependency notice: {license_file}")
        if name == ZXING and digest(target / license_file) != ZXING_LICENSE_SHA256:
            raise ValueError("Unexpected ZXing NOTICE or LICENSE.")
        if name == AUTOLINK and digest(target / license_file) != AUTOLINK_LICENSE_SHA256:
            raise ValueError("Unexpected autolink LICENSE.")
        files = [license_file, sources.name, "SOURCES.md", "SOURCES.tsv"]
        if name == "commonx-0.13.1.jar":
            for java, expected in COMMONX_JAVA9.items():
                relative = "commonx-java9/" + java
                if digest(copy(source / relative, target / relative)) != expected:
                    raise ValueError(f"Source SHA-256 mismatch: {relative}")
                files.append(relative)
        locations[name] = ", ".join(f"{folder}/{file}" for file in files)
    if missing := artifacts.keys() - locations.keys():
        raise ValueError("Missing dependency source and license records: " + ", ".join(sorted(missing)))
    return locations


def slf4j_notice(stage, licenses):
    """Keep the standalone API license in sync with the staged jar, including its original line endings."""
    api = [name for name in licenses if name.startswith("slf4j-api-")]
    if len(api) != 1:
        raise ValueError("Expected exactly one SLF4J API jar.")
    name = api[0]
    entry = "META-INF/LICENSE.txt"
    with ZipFile(stage / "lib" / name) as jar:
        if jar.namelist().count(entry) != 1 or not (notice := jar.read(entry)).strip():
            raise ValueError(f"Expected one nonempty {entry} in {name}.")
    relative = "licenses/script/slf4j/LICENSE"
    target = stage / relative
    target.parent.mkdir(parents=True, exist_ok=True)
    with target.open("xb") as writer:
        writer.write(notice)
    licenses[name] += ", " + relative


def supplemental_notices(stage, licenses):
    """Retain the engine and embedded notices and add the reviewed upstream originals."""
    source, target = HERE / "supplemental-licenses", "licenses/supplemental"
    index = target + "/SOURCES.json"
    data = copy(source / "SOURCES.json", stage / index).read_bytes()
    if hashlib.sha256(data).hexdigest() != SUPPLEMENTAL_SHA256:
        raise ValueError("Unexpected supplemental license catalog.")
    for artifact, record in json.loads(data).items():
        for jar, expected in record["jars"].items():
            prefix = jar.lower().rsplit("-", 1)[0] + "-"
            # These sibling artifacts do not bundle the same third-party components.
            siblings = {"pdfbox-io-3.0.8.jar", "groovy-jsr223-6.0.2.jar"}
            # CommonMark's core and reviewed extensions share the commonmark- prefix.
            matches = [name for name in licenses if name.lower().startswith(prefix)
                       and name not in siblings and (name == jar or name not in record["jars"])]
            if matches != [jar] or digest(stage / "lib" / jar) != expected:
                raise ValueError(f"Missing or changed supplemental dependency: {jar}")
            if not set(record["existing"]).issubset(licenses[jar].split(", ")):
                raise ValueError(f"Missing original dependency notice: {jar}")
        locations = [index]
        for name, expected in record["files"].items():
            relative = f"{target}/{artifact}/{name}"
            if digest(copy(source / artifact / name, stage / relative)) != expected:
                raise ValueError(f"Supplemental notice SHA-256 mismatch: {relative}")
            locations.append(relative)
        for jar in record["jars"]:
            licenses[jar] += ", " + ", ".join(locations)


def check_jbig2(jar):
    """PDFBox discovers this reader at runtime. Keep its SPI and notices in the same jar."""
    service = "META-INF/services/javax.imageio.spi.ImageReaderSpi"
    provider = "org.apache.pdfbox.jbig2.JBIG2ImageReaderSpi"
    names = jar.namelist()
    for path in (service, "META-INF/LICENSE", "META-INF/NOTICE", provider.replace(".", "/") + ".class",
                 "org/apache/pdfbox/jbig2/JBIG2ImageReader.class"):
        if names.count(path) != 1 or not jar.read(path).strip():
            raise ValueError(f"Expected one nonempty JBIG2 entry: {path}")
    lines = jar.read(service).decode("utf-8").splitlines()
    if [name for line in lines if (name := line.partition("#")[0].strip())] != [provider]:
        raise ValueError("Unexpected JBIG2 ImageReaderSpi registration.")


def dependencies(manifest, stage, platform, version, openal_sources=OPENAL_CACHE):
    lines = codex.checked_path(manifest, directory=False).read_text("utf-8-sig").strip()
    entries = lines.split(os.pathsep)
    classpath = []
    licenses = {}
    supplemental = {}
    seen = set()
    required = {"com/xenoamess/cyan_potion/i18n/I18n.class", "com/ibm/icu/text/MessageFormat.class",
                "org/apache/pdfbox/pdmodel/PDDocument.class", "com/auth0/jwt/JWT.class",
                "com/codedisaster/steamworks/SteamUserCallback.class",
                "com/fasterxml/jackson/databind/ObjectMapper.class", "com/xenoamess/cyan_potion/base/GameManager.class",
                "com/xenoamess/cyan_potion/mcp/AutomationBridge.class", "org/lwjgl/glfw/GLFW.class"}
    natives = set()
    for entry in entries:
        path = native_variant(Path(entry), platform)
        if in_paper_workspace(path):
            raise ValueError("Classpath entries cannot come from a paper workspace.")
        if not path.is_absolute() or not re.fullmatch(r"[\w.+-]+\.jar", path.name, re.ASCII):
            raise ValueError("Classpath must contain absolute paths to individual Maven jars.")
        expected = path.parent.parent.name + "-" + path.parent.name
        if (path.name not in {f"base-{version}.jar", f"engine-mcp-{version}.jar", f"i18n-{version}.jar"}
                and path.name not in {expected + ".jar", expected + f"-natives-{platform}.jar"}):
            raise ValueError(f"Expected a dependency in the local Maven repository: {path.name}")
        if path.name.lower() in seen:
            raise ValueError(f"Duplicate jar in runtime classpath: {path.name}")
        seen.add(path.name.lower())
        if path.name == "steamworks4j-server-1.10.0.jar":
            continue
        if path.name.lower().startswith("steamworks4j-") and path.name != STEAM_CLIENT:
            raise ValueError(f"Unreviewed Steam dependency: {path.name}")
        name = STEAM_JAVA if path.name == STEAM_CLIENT else path.name
        relative = "lib/" + name
        if not path.is_file():
            raise ValueError(f"Missing local dependency: {path.name}. Supply the target platform's native jars.")
        stage_jar = steam_java if path.name == STEAM_CLIENT else copy
        with ZipFile(stage_jar(path, stage / relative)) as jar:
            names = jar.namelist()
            if re.match(r"core-\d", name, re.I):
                if name != ZXING or names.count("com/google/zxing/qrcode/QRCodeWriter.class") != 1:
                    raise ValueError(f"Expected ZXing QRCodeWriter in {ZXING}, got {name}.")
            if name.lower().startswith("jbig2-imageio-"):
                if name != JBIG2:
                    raise ValueError(f"Unexpected JBIG2 dependency: {name}")
                check_jbig2(jar)
                if digest(stage / relative) != JBIG2_SHA256:
                    raise ValueError(f"JBIG2 SHA-256 mismatch: {name}")
            if any(WORKSPACE_ENTRY.search(name) or re.search(
                    r"(?i)(?:^|[/\\])(?:\.git|\.laevateinn|researches|paper_lessons_learned|auth\.json)(?:[/\\]|$)",
                    name) for name in names):
                raise ValueError(f"Unexpected local data in {path.name}.")
            required.difference_update(names)
            if "-natives-" in path.name:
                ext = ".dll" if platform == "windows" else ".so"
                libraries = [n for n in names if n.startswith(platform + "/x64/") and n.endswith(ext)]
                if not libraries:
                    raise ValueError(f"No matching x64 native library in {path.name}")
                for library in libraries:
                    with jar.open(library) as stream:
                        check_binary(stream, platform, path.name)
                natives.add(path.name.rsplit("-", 3)[0])
            if locations := license_locations(path, names):
                licenses[name] = locations
            else:
                supplemental[name] = path
        classpath.append(relative)
    if required or not {"lwjgl", "lwjgl-glfw", "lwjgl-openal", "lwjgl-opengl", "lwjgl-stb"} <= natives:
        raise ValueError("Incomplete engine, game or native dependencies. Use target/runtime-classpath.txt.")
    if JBIG2 not in licenses:
        raise ValueError(f"Missing {JBIG2}. Rebuild target/runtime-classpath.txt with runtime dependencies.")
    # ZXing Core contains no standalone notice. Its binary and source digests are checked in dependency_notices.
    if ZXING not in supplemental:
        raise ValueError(f"Expected ZXing {ZXING}. Rebuild target/runtime-classpath.txt with runtime dependencies.")
    if AUTOLINK not in supplemental:
        raise ValueError(f"Missing {AUTOLINK}. Rebuild target/runtime-classpath.txt with runtime dependencies.")
    for artifact in ("base", "engine-mcp", "i18n"):
        if f"{artifact}-{version}.jar".lower() not in seen:
            raise ValueError("Game and Cyan Potion jars must come from the same build version.")
    for name, sha256 in LWJGL["jars"].items():
        if "-natives-" in name and not name.endswith(f"-natives-{platform}.jar"):
            continue
        if name not in licenses or digest(stage / "lib" / name) != sha256:
            raise ValueError(f"Missing LWJGL dependency or SHA-256 mismatch: {name}")
    lwjgl_notices(stage, openal_sources)
    slf4j_notice(stage, licenses)
    licenses.update(dependency_notices(stage, supplemental))
    supplemental_notices(stage, licenses)
    rows = [f"{relative}\t{licenses[Path(relative).name]}" for relative in classpath]
    (stage / "licenses/dependencies.tsv").write_text("jar\tlicense or notice\n" + "\n".join(rows) + "\n",
                                                    encoding="utf-8", newline="\n")
    return classpath


def check_runtime_notices(destination, metadata):
    for key in ("SOURCE", "SOURCE_REPO", "BUILD_SOURCE", "BUILD_SOURCE_REPO"):
        if not metadata.get(key):
            raise ValueError(f"Missing Temurin source information: {key}.")
    legal = destination / "legal"
    # The JRE release metadata can also list JDK-only modules absent from the JRE.
    modules = JAVA_MODULES | {entry.name for entry in legal.iterdir() if entry.is_dir()}
    required = ["NOTICE"]
    for module in sorted(modules):
        required.extend(f"legal/{module}/{name}" for name in ("LICENSE", "ASSEMBLY_EXCEPTION", "ADDITIONAL_LICENSE_INFO"))
    for name in required:
        path = destination / name
        if not path.is_file() or not path.stat().st_size:
            raise ValueError(f"Missing or empty Temurin notice: {name}.")


# Official JDK archives are authenticated before any member is read. Never import
# local extensions, settings or credentials from a developer's installed JDK.
JDK_ARCHIVES = {
    "windows": "849d380ab0a64d9098e7d3a2de28beb73841c3b255c8284f019ccd8748c5eb5b",
    "linux": "760f91b22c3efc9bd1b64ff950598231be82928cc807e30691a0e7a2995a62c0",
}


def full_jdk(source, destination, platform):
    def output(name, reader):
        root, sep, relative = name.partition("/")
        if (root != "jdk-25.0.5.1+2" or not sep or
                not all(re.fullmatch(r"[\w.+-]+", part, re.ASCII) and not part.startswith(".")
                        for part in relative.split("/"))):
            raise ValueError("Invalid JDK path.")
        target = destination / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        with reader, target.open("xb") as writer:
            shutil.copyfileobj(reader, writer)
        if platform == "linux" and (relative.startswith("bin/") or relative in {"lib/jexec", "lib/jspawnhelper"}):
            target.chmod(0o755)

    with codex.checked_path(source, directory=False).open("rb") as raw:
        if hashlib.file_digest(raw, "sha256").hexdigest() != JDK_ARCHIVES[platform]:
            raise ValueError("Expected the official Eclipse Temurin JDK 25.0.5.1+2 archive.")
        raw.seek(0)
        if platform == "windows":
            with ZipFile(raw) as archive:
                for member in archive.infolist():
                    if not member.is_dir():
                        output(member.filename, archive.open(member))
        else:
            # Stream once. Seeking backwards through gzip for every license link
            # would decompress the JDK hundreds of times.
            links = []
            with tarfile.open(fileobj=raw, mode="r|gz") as archive:
                for member in archive:
                    if member.isfile():
                        output(member.name, archive.extractfile(member))
                    elif member.issym():
                        links.append((member.name, member.linkname))
                    elif not member.isdir():
                        raise ValueError("Unexpected JDK file type.")
            for name, target in links:
                relative = name.split("/", 1)[1]
                actual = (destination / relative).parent.joinpath(target).resolve(strict=True)
                if not actual.is_relative_to((destination / "legal").resolve()):
                    raise ValueError("Unexpected JDK link target.")
                output(name, actual.open("rb"))
    for tool in ("java", "javac", "jar"):
        name = tool + (".exe" if platform == "windows" else "")
        with (destination / "bin" / name).open("rb") as binary:
            check_binary(binary, platform, name)
    return "25.0.5.1+2"


def runtime(source, destination, platform):
    if source.is_file():
        return full_jdk(source, destination, platform)
    # The repository's .jdk/temurin-25 is commonly a junction to a centrally installed JDK.
    source = codex.checked_path(source.resolve(strict=True))
    release = codex.checked_path(source / "release", directory=False).read_text("utf-8")
    metadata = dict(re.findall(r'(?m)^(\w+)="([^"\r\n]+)"\r?$', release))
    if (metadata.get("IMPLEMENTOR") != "Eclipse Adoptium"
            or metadata.get("JAVA_VERSION", "").split(".")[0] != "25"
            or metadata.get("OS_NAME", "").lower() != platform
            or metadata.get("OS_ARCH") not in {"x86_64", "amd64"}
            or not JAVA_MODULES <= set(metadata.get("MODULES", "").split())):
        raise ValueError(f"Supply an unmodified Eclipse Temurin 25 {platform} x64 runtime or JDK.")
    windows = platform == "windows"
    java = "bin/java.exe" if windows else "bin/java"
    vm = "bin/server/jvm.dll" if windows else "lib/server/libjvm.so"
    for file in (java, vm):
        with codex.checked_path(source / file, directory=False).open("rb") as binary:
            check_binary(binary, platform, file)
    with codex.checked_path(source / "lib/modules", directory=False).open("rb") as image:
        if image.read(4) != b"\xda\xda\xfe\xca":
            raise ValueError("Missing Java runtime module image.")

    # Restrict the copy to distribution components. Never take arbitrary home directories, keys,
    # management passwords, source archives, JDK build tools or unrelated files next to the JRE.
    patterns = {
        "bin": r"(?:javaw?\.exe|(?:server/)?[\w.+-]+\.(?:dll|jsa))" if windows else r"java",
        "lib": (r"(?:classlist|modules|jvm\.cfg|jrt-fs\.jar|fontconfig[\w.-]*|psfont[\w.-]*|tzdb\.dat|tzmappings|"
                r"jfr/[\w.-]+\.jfc|security/(?:blocked\.certs|cacerts|public_suffix_list\.dat)|"
                r"(?:server/)?[\w.+-]+\.(?:so(?:\.\d+)*|jsa)|jspawnhelper|jexec|jvm\.cfg-default)"),
        "conf": (r"(?:jaxp(?:-strict)?\.properties(?:\.template)?|(?:logging|net|sound)\.properties|"
                 r"management/(?:jmxremote\.(?:access|password\.template)|management\.properties)|"
                 r"security/(?:java\.security|policy/(?:README\.txt|\w+/[\w.-]+\.policy)))"),
        "legal": r"[\w.]+/(?:LICENSE|ADDITIONAL_LICENSE_INFO|ASSEMBLY_EXCEPTION|[\w.+-]+\.md)",
    }
    for file in ("release", "NOTICE"):
        copy(source / file, destination / file)
    for directory, pattern in patterns.items():
        base = codex.checked_path(source / directory)
        for item in base.rglob("*"):
            if not re.fullmatch(pattern, item.relative_to(base).as_posix(), re.ASCII):
                continue
            # DLL/SO and fontconfig* globs also match unrelated Python files beside a JRE.
            if re.fullmatch(r"(?:lib)?(?:python|pypy)[\w.+-]*\.(?:dll|so(?:\.\d+)*)|[\w.-]+\.py[cdowz]?",
                            item.name, re.ASCII | re.I):
                continue
            # Temurin's Linux image may link the per-module license files to java.base.
            actual = item.resolve(strict=True) if directory == "legal" else item
            if not actual.is_relative_to(base):
                raise ValueError("Java legal file points outside the runtime.")
            target = copy(actual, destination / item.relative_to(source))
            if not windows and item.name in {"java", "jspawnhelper", "jexec"}:
                target.chmod(0o755)
    check_runtime_notices(destination, metadata)
    # The Java launcher loads JLI before it can start any game code.
    native = (("bin/awt.dll", "bin/java.dll", "bin/jli.dll") if windows else
              ("lib/libawt.so", "lib/libjava.so", "lib/libjli.so", "lib/jspawnhelper"))
    for required in ("conf/security/java.security", "lib/security/cacerts", "lib/jvm.cfg", *native):
        path = destination / required
        if not path.is_file() or not path.stat().st_size:
            raise ValueError(f"Incomplete Temurin runtime: missing or empty {required}.")
    return metadata["JAVA_VERSION"]


def release_files(directory):
    """Reject private workspace trees before listing their contents or hashing the release."""
    for path in directory.iterdir():
        if WORKSPACE_ENTRY.search(path.name):
            raise ValueError("Unexpected research workspace in the release.")
        if path.is_dir():
            yield from release_files(codex.checked_path(path))
        else:
            yield codex.checked_path(path, directory=False)


def build(stage, args):
    # The standalone installer may download when given None. Staging is always offline.
    if args.codex_archive is None:
        raise ValueError(f"A local --codex-archive for Codex {codex.VERSION} is required.")
    game, version = game_jar(args.game_jar, stage, args.platform)
    public_assets(stage, args.source_han_font)
    dependencies_cp = dependencies(args.classpath, stage, args.platform, version, args.openal_sources)
    java_version = runtime(args.jre, stage / "runtime/java", args.platform)
    # install() checks the exact archive digest, layout, extracted paths and binary digest.
    codex.install(stage, codex.PACKAGES[args.platform + "-x64"], args.codex_archive)
    codex_notices(stage)
    prepare_tools.stage(args.tools_dir, args.platform, stage / "runtime")
    for notice in ("EULA.md", "EULA.en.md"):
        copy(HERE / notice, stage / notice)
    copy(HERE / "tool-sources.md", stage / "licenses/runtime/tool-sources.md")
    windows = args.platform == "windows"
    launcher = "Laevateinn.cmd" if windows else "Laevateinn.sh"
    newline = "\r\n" if windows else "\n"
    template = codex.checked_path(HERE / launcher, directory=False)
    (stage / launcher).write_text(template.read_text("utf-8"), encoding="utf-8", newline=newline)
    if windows:
        windows_crt_notice(stage)
        windows_assets(stage)
        copy(HERE / "launch.ps1", stage / "app/launch.ps1")
    else:
        (stage / launcher).chmod(0o755)
    classpath = (";" if windows else ":").join([game, *dependencies_cp])
    (stage / "app/classpath.args").write_text(
        f"--enable-native-access=ALL-UNNAMED\n-Djava.net.useSystemProxies=true\n-cp\n{classpath}\n{MAIN}\n", encoding="ascii", newline="\n")
    # The Maven module uses the engine version. Player-facing versions come from the game POM.
    game_version = ET.parse(ROOT / "pom.xml").findtext("{*}version")
    if not game_version or not re.fullmatch(r"\d+\.\d+\.\d+", game_version):
        raise ValueError("Missing public game version")
    for source, target in (("README-runtime.txt", "README.txt"), ("README-runtime.en.txt", "README.en.txt")):
        readme = codex.checked_path(HERE / source, directory=False).read_text("utf-8").format(
            launcher=launcher if windows else "bash Laevateinn.sh", version=game_version, platform=args.platform,
            java=java_version, codex=codex.VERSION)
        (stage / target).write_text(readme, encoding="utf-8", newline=newline)
    files = sorted(release_files(stage))
    inventory = "".join(f"{digest(path)}  {path.relative_to(stage).as_posix()}\n" for path in files)
    (stage / "SHA256SUMS").write_text(inventory, encoding="utf-8", newline="\n")
    return version, len(dependencies_cp)


def project_directory(path):
    """Keep releases under project roots and out of persistent paper workspaces."""
    return (path.is_absolute() and re.fullmatch(r"[A-Za-z]:", path.drive) is not None
            and ".." not in path.parts and not in_paper_workspace(path)
            and (ROOT in path.parents or Path(path.anchor, "cyan_potion") in path.parents))


def main():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--platform", choices=("windows", "linux"), required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--game-jar", type=Path)
    parser.add_argument("--jre", type=Path, default=ROOT / ".jdk/temurin-25")
    parser.add_argument("--classpath", type=Path, default=GAME / "target/runtime-classpath.txt")
    parser.add_argument("--codex-archive", type=Path, required=True,
                        help=f"Official local Codex {codex.VERSION} package (.tar.gz) for the target platform")
    parser.add_argument("--source-han-font", type=Path, default=prepare_font.CACHE,
                        help="Local Adobe Source Han Sans SC Normal 2.000R OTF (defaults to prepare_font.py cache)")
    parser.add_argument("--tools-dir", type=Path, default=prepare_font.ROOT / "runtimes/laevateinn-toolchain",
                        help="Local directory containing the verified Git and TinyTeX inputs from prepare_tools.py")
    parser.add_argument("--openal-sources", type=Path, default=OPENAL_CACHE,
                        help="Local LWJGL-CI OpenAL Soft b874cc3 source archive (.tar.gz)")
    args = parser.parse_args()
    if sys.version_info < (3, 11):
        parser.error("Python 3.11 or newer is required.")
    if any(in_paper_workspace(path) for path in (args.codex_archive, args.game_jar, args.classpath, args.jre,
                                                args.source_han_font, args.openal_sources, args.tools_dir) if path is not None):
        parser.error("Use release inputs outside research-workspaces.")
    args.codex_archive = codex.checked_path(args.codex_archive, directory=False)
    if args.game_jar is None:
        candidates = [path for path in (GAME / "target").glob(MODULE + "-*.jar")
                      if not path.name.endswith(("-sources.jar", "-javadoc.jar", "-tests.jar"))]
        if len(candidates) != 1:
            parser.error("Supply -GameJar or build a single game jar in target first.")
        args.game_jar = candidates[0]
    output = args.output
    if not project_directory(output) or os.path.lexists(output):
        parser.error("Use a new directory under the workspace or <drive>:/cyan_potion, outside research-workspaces. "
                     "No existing directory will be replaced.")
    for base in reversed(output.parents):
        if not os.path.lexists(base):
            base.mkdir()
        codex.checked_path(base)
    with tempfile.TemporaryDirectory(prefix=".laevateinn-package-", dir=output.parent) as directory:
        stage = Path(directory) / "game"
        stage.mkdir()
        version, count = build(stage, args)
        codex.publish(stage, output)
    print(f"Prepared {MODULE} {version} {args.platform}-x64 with {count} dependencies: {output}")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError, BadZipFile, EOFError, tarfile.TarError,
            wave.Error) as failure:
        sys.exit(f"Offline packaging failed: {failure}")
