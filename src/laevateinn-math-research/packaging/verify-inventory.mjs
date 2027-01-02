import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { createReadStream } from 'node:fs';
import { constants, copyFile, lstat, mkdir, open, readFile, readdir, realpath, rmdir, statfs, unlink, writeFile } from 'node:fs/promises';
import { dirname, join, resolve } from 'node:path';

const roots = ['app', 'engine', 'lib', 'licenses', 'math_research_public', 'runtime', 'settings', 'resources'];
const top = ['EULA.en.md', 'README.en.txt', 'EULA.md', 'LICENSE', 'README.txt', 'Laevateinn.cmd', 'Create-Shortcut.cmd', 'Laevateinn.sh'];
const controlled = new Set([...roots, ...top].map(name => name.toLowerCase()));
const codexVersion = '0.180.0';
const codexRoot = `runtime/codex/${codexVersion}`;
const codexBinary = `${codexRoot}/bin/codex.exe`;
const agplSha256 = '0d96a4ff68ad6d4b6f1f30f713b18d5184912ba8dd389f86aa7710db079abcb0';
const proggyNotices = ['licenses/font/ProggyClean-LICENSE.txt', 'licenses/font/ProggyClean-SOURCES.md'];
// Pin this checkout's catalog. A release cannot supply its own policy.
const lwjglIndex = 'licenses/lwjgl/SOURCES.json';
const lwjglSha256 = '9616da16e09004368edb9bceaa25f1d0b4de704733049351be7fedc308e197da';
const lwjglBytes = await readFile(new URL(lwjglIndex, import.meta.url));
assert.equal(createHash('sha256').update(lwjglBytes).digest('hex'), lwjglSha256, 'Unexpected LWJGL source catalog');
const lwjgl = JSON.parse(lwjglBytes);
const lwjglFiles = new Map([[lwjglIndex, lwjglSha256]]);
for (const group of Object.values(lwjgl.notices)) {
  for (const [path, record] of Object.entries(group)) lwjglFiles.set(path, record.sha256);
}
const supplementalIndex = 'licenses/supplemental/SOURCES.json';
const supplementalSha256 = 'aca2d0e599b5a87a7bf7b5db1566dc7b0d09cf62ecaec28f1cf4b51ad41ff7b9';
const supplementalBytes = await readFile(new URL('supplemental-licenses/SOURCES.json', import.meta.url));
assert.equal(createHash('sha256').update(supplementalBytes).digest('hex'), supplementalSha256,
  'Unexpected supplemental license catalog');
const supplementalFiles = new Map([[supplementalIndex, supplementalSha256]]);
const supplementalJars = new Map();
const supplementalPrefixes = [];
const siblings = new Set(['lib/pdfbox-io-3.0.8.jar', 'lib/groovy-jsr223-6.0.2.jar']);
for (const [artifact, record] of Object.entries(JSON.parse(supplementalBytes))) {
  const notices = [...record.existing, supplementalIndex];
  for (const [name, hash] of Object.entries(record.files)) {
    const path = `licenses/supplemental/${artifact}/${name}`;
    supplementalFiles.set(path, hash);
    notices.push(path);
  }
  for (const [jar, hash] of Object.entries(record.jars)) {
    supplementalPrefixes.push('lib/' + jar.toLowerCase().slice(0, jar.lastIndexOf('-') + 1));
    supplementalJars.set('lib/' + jar, { hash, notices });
  }
}
// Only the old side of an upgrade may use one of these previously verified Windows inventories.
// v0.1.2 shipped the engine catalog before editable forms had their own translations.
const beforeForms = 'baa7060f6bd60207c8c954216fdbd8d424253ad1c30588d5687039e2b9260e4a';
// These Windows releases predate the feature-specific dictionaries.
const beforeFeaturePacks = new Set([
  beforeForms,
  '373997072c87ad6d8e534d64f7ed2624ea86491829f44fa35b4688d3a8c01794', // v0.1.3
  'd18c6a407f3208a7486a6b611447954b33bb5c47f64263b13d2bb026f89aeef0', // v0.2.0
  '385d3d304bd041b9242ee11f9a1b56ac11643eb7fcda1d95d9730476863ba166', // v0.2.1
  '19fc884b93d697f85a7d182313497af54d222e71c578b1d8edfbd5cf8fb03db3', // v0.3.0
]);
const priorWindows = new Set([
  'ff519cb6fa60355eb4e231d8945680648e398d4bbc610cf7f8987a8e34811f19', // v0.1.0
  '17e7235f71c0c8cd7e1ca6755a899512c7a90c66525ea9bdb910baeb5180ebb1', // v0.1.1
  'daef8f668d0be421be20d782557e5cec8e378e28ee9048e81dcd967f2185f687', // 00e3aa39e
  '8f45466cd8c517b6777f5dff8cee7a80a6802fb37b84dc542514d3be2bdbfb55', // 02e70306e
  'f384c1bd69d2b1b3e28d835a0fdfa66a2772c6df157c7b0794b4c57609f0c6fc', // 3fd281e06
  '6f1e9f6f393a913b0a399a8308278b389cda5bec637f3e5940ea5a2a88b71b17', // 4a0255109
  '1c0f05206e0f62a6490ff11edf6be24be18066214fcff5b6bf7a294d71841d89', // 0ecdfafdd
  'f328d8d4a9136fa5d73c7ebc8cb175e456e4a3454a341cf1d75afdf0403c1c3c', // 61d8bbdc2
  'edc63d616b9a23671299bbf26e5f935549942dfb09b3832cc4f92a57e6a2309a', // f4972d7ce
  'd1fb9f4a29b9561fecec816b38268568f017c407874faa3e5cd4ca7afefac517', // 66489587d
]);
const sourceHan = 'engine/cyan_potion/resources/www/fonts/SourceHanSansSC-Normal.otf';
const sourceHanNotices = 'licenses/font/source-han-sans';
const steamJava = 'lib/steamworks4j-1.10.0-java.jar';
const steamNotices = ['licenses/dependencies/steamworks4j-LICENSE.txt',
  'licenses/dependencies/steamworks4j-1.10.0-sources.jar',
  'licenses/dependencies/SOURCES.md', 'licenses/dependencies/SOURCES.tsv'];
// Check the reviewed Core JAR, matching sources and upstream NOTICE + LICENSE independently of the release.
const zxingJar = 'lib/core-3.5.1.jar';
const zxingSource = 'licenses/dependencies/core-3.5.1-sources.jar';
const zxingLicense = 'licenses/dependencies/zxing-core-LICENSE.txt';
const zxingFiles = new Map([
  [zxingJar, '1ba7c0fbb6c267e2fb74e1497d855adae633ccc98edc8c75163aa64bc08e3059'],
  [zxingSource, '57cd4543bfb94f301800b8b28d37b91194fa38ee3d87c10d412d49d522a37965'],
  [zxingLicense, '88077f197552f77cf89f8af63b587d4cba3f0cc8311d2731ca1b91e1c7ebcc08'],
]);
const autolinkJar = 'lib/autolink-0.11.0.jar';
const autolinkSource = 'licenses/dependencies/autolink-0.11.0-sources.jar';
const autolinkLicense = 'licenses/dependencies/autolink-LICENSE.txt';
const autolinkFiles = new Map([
  [autolinkJar, '39c6588948ab31b98ab1fea4a6abab37243f387cb48cb50ae599410effb70038'],
  [autolinkSource, '08db5e7510f752de55fd91c05e7a3199f6789633dc423ce313bd3f71eebdf9cf'],
  [autolinkLicense, '2d7b0f54def673747d75e8399c26f313ac1ee3e00dc86d2c488ebd0b790bb022'],
]);
// package.py adds these notices to both platforms independently of the official runtime archive.
const codexRustNotices = ['RUST-NOTICES.txt', 'RUST-SOURCES.tsv', 'GIT-SOURCES.tsv'];
const codexNotices = [
  'Apache-2.0.txt', 'NOTICE', 'SOURCES.md', 'Ratatui-LICENSE.txt', 'WezTerm-LICENSE.txt',
  'NATIVE-SOURCES.md', 'V8-LICENSE.txt', 'rusty_v8-LICENSE.txt', 'OpenSSL-LICENSE.txt',
  'ripgrep-COPYING.txt', 'ripgrep-LICENSE-MIT.txt', 'ripgrep-UNLICENSE.txt', 'PCRE2-LICENCE.md',
  'pcre2-sys-LICENSE-MIT.txt', 'sljit-LICENSE.txt', 'bubblewrap-COPYING.txt', 'libcap-License.txt',
  'libcap-NOTICE.txt', ...codexRustNotices,
];
// Both Codex 0.180.0 archives ship the same seven license files listed in the voice NOTICE.
const voiceRoot = `${codexRoot}/codex-resources/voice`;
const voiceLicenses = ['LGPL-2.1.txt', 'libffi.txt', 'Opus.txt', 'PCRE2.md', 'proxy-libintl.txt', 'sljit.txt', 'zlib.txt'];
// Match package.py's public allowlist independently of the supplied release and its own rules.json.
const publicRules = [
  'AGENTS.md', 'README.md', 'MEMORY.md', 'rules.json', 'papers/INDEX.md', 'templates/author-card.example.json',
  'analysis/render_review_zh.py', 'analysis/review_topics.py', 'analysis/test_review_metrics.py',
  'analysis/test_review_topics.py', 'docs/paper_lessons_learned/README.md', 'docs/paper_lessons_learned/paper_checklist.md',
  ...[
    'ITERATION_PROTOCOL.md', 'JOURNAL_POOL.md', 'LITERATURE_MONITORING.md', 'PALOMAR_RELEASE_GUIDE.md',
    'REFERENCE_AUDIT.md', 'REFERENCE_AUDIT_PROMPT.md', 'REFERENCE_AUDIT_TEMPLATE.md', 'RESEARCH_REVIEW_V2.json',
    'Research_Scouting_Index.md', 'Research_Storage.md', 'REVIEW_RUBRIC.md', 'TOPIC_REVIEW.md', 'TOPIC_SELECTION.md',
    'ZENODO_RELEASE_GUIDE.md',
  ].map(name => 'docs/research/' + name),
];
const minimumModules = ['java.base', 'java.desktop', 'java.management', 'java.net.http', 'jdk.httpserver', 'jdk.management'];
const javaNotices = module => ['LICENSE', 'ASSEMBLY_EXCEPTION', 'ADDITIONAL_LICENSE_INFO']
  .map(name => `runtime/java/legal/${module}/${name}`);
// Derive required filenames from this checkout, never from the release being inspected.
const languageFiles = ['resources/i18n/languages.json'];
const featurePacks = [];
const locales = ['en', 'zh-CN'];
const dictionaries = new Set(['game.json', 'forms.json']);
for (const locale of locales) {
  const directory = new URL('../../../resources/i18n/' + locale + '/', import.meta.url);
  const entries = await readdir(directory, { withFileTypes: true });
  for (const entry of entries) {
    assert.ok(entry.isFile() && /^[a-zA-Z0-9][\w-]*\.json$/.test(entry.name), 'Unexpected language file: ' + entry.name);
    dictionaries.add(entry.name);
  }
}
for (const file of dictionaries) {
  for (const locale of locales) {
    const path = 'resources/i18n/' + locale + '/' + file;
    languageFiles.push(path);
    if (file !== 'game.json' && file !== 'forms.json') featurePacks.push(path);
  }
}
const commonFiles = [
  'EULA.md', 'licenses/runtime/tool-sources.md',
  'LICENSE', 'README.txt', 'app/classpath.args', 'app/laevateinn.jar', 'licenses/dependencies.tsv',
  ...steamNotices, ...supplementalFiles.keys(),
  'licenses/cyan_potion/LICENSE', 'licenses/font/source-han-sans/LICENSE', ...proggyNotices,
  'licenses/font/source-han-sans/url.txt', 'licenses/font/source-han-sans/SOURCES.md', 'licenses/script/LWJGL3/url.txt',
  'licenses/script/log4j/LICENSE', 'licenses/script/slf4j/LICENSE',
  'licenses/script/LWJGL3/LICENSE.md', 'licenses/script/JOML/LICENSE', 'licenses/script/JXINPUT/LICENSE',
  'runtime/java/release', 'runtime/java/NOTICE', ...minimumModules.flatMap(javaNotices),
  'runtime/java/conf/security/java.security', 'runtime/java/lib/security/cacerts', 'runtime/java/lib/jvm.cfg',
  ...codexNotices.map(name => `licenses/codex/${name}`),
  ...voiceLicenses.map(name => `${voiceRoot}/licenses/${name}`),
  ...publicRules.map(name => 'math_research_public/' + name),
  ...['gui.vs', 'gui.fs', 'shader.vs', 'shader.fs'].map(name => 'resources/shaders/' + name),
  'settings/LaevateinnSettings.x8l', ...languageFiles,
  'resources/www/icon/laevateinn.png', sourceHan,
  'runtime/java/lib/modules', `${codexRoot}/codex-package.json`,
];
export const LINUX_REQUIRED_FILES = Object.freeze([
  ...commonFiles, 'Laevateinn.sh', 'runtime/java/bin/java', 'runtime/java/lib/server/libjvm.so',
  'runtime/java/lib/libawt.so', 'runtime/java/lib/jspawnhelper', 'runtime/java/lib/libjli.so', 'runtime/java/lib/libjava.so',
  `${codexRoot}/bin/codex-code-mode-host`, `${codexRoot}/bin/codex-exec-server`, `${voiceRoot}/bin/codex-voice-host`,
  `${codexRoot}/bin/codex`, `${codexRoot}/codex-path/rg`, `${codexRoot}/codex-resources/bwrap`,
  `${voiceRoot}/NOTICE.md`, `${voiceRoot}/manifest.json`, `${voiceRoot}/runtime.json`, `${voiceRoot}/sources.json`,
  // The pinned 0.180.0 Linux voice runtime lists 19 shared libraries and 7 GStreamer plugins.
  ...[
    'libffi.so.8', 'libgio-2.0.so.0', 'libglib-2.0.so.0', 'libgmodule-2.0.so.0', 'libgobject-2.0.so.0',
    'libgstallocators-1.0.so.0', 'libgstapp-1.0.so.0', 'libgstaudio-1.0.so.0', 'libgstbase-1.0.so.0',
    'libgstnet-1.0.so.0', 'libgstpbutils-1.0.so.0', 'libgstreamer-1.0.so.0', 'libgstrtp-1.0.so.0',
    'libgsttag-1.0.so.0', 'libgstvideo-1.0.so.0', 'libintl.so.8', 'libopus.so.0', 'libpcre2-8.so.0',
    'libz.so.1',
  ].map(name => `${voiceRoot}/lib/${name}`),
  ...[
    'libgstapp.so', 'libgstaudioconvert.so', 'libgstaudioresample.so', 'libgstcoreelements.so',
    'libgstopus.so', 'libgstrtp.so', 'libgstrtpmanager.so',
  ].map(name => `${voiceRoot}/lib/gstreamer-1.0/${name}`),
]);
export const REQUIRED_FILES = Object.freeze([
  ...commonFiles, 'resources/www/icon/laevateinn.ico', 'Create-Shortcut.cmd',
  'licenses/runtime/WINDOWS-CRT.md', 'Laevateinn.cmd', 'app/launch.ps1', 'runtime/java/bin/awt.dll', 'runtime/java/bin/java.dll',
  `${voiceRoot}/NOTICE.md`, `${voiceRoot}/manifest.json`, `${voiceRoot}/runtime.json`,
  `${voiceRoot}/sources.json`, `${voiceRoot}/windows-crt.json`,
  // Pin the host and libraries from the 0.180.0 Windows voice manifest independently of the release inventory.
  ...[
    'codex-voice-host.exe', 'gio-2.0-0.dll', 'glib-2.0-0.dll', 'gmodule-2.0-0.dll', 'gobject-2.0-0.dll',
    'gstapp-1.0-0.dll', 'gstapp.dll', 'gstaudio-1.0-0.dll', 'gstaudioconvert.dll', 'gstaudioresample.dll',
    'gstbase-1.0-0.dll', 'gstcoreelements.dll', 'gstnet-1.0-0.dll', 'gstopus.dll', 'gstpbutils-1.0-0.dll',
    'gstreamer-1.0-0.dll', 'gstrtp-1.0-0.dll', 'gstrtp.dll', 'gstrtpmanager.dll', 'gsttag-1.0-0.dll',
    'gstvideo-1.0-0.dll', 'intl-8.dll', 'libffi-8.dll', 'opus.dll', 'pcre2-8.dll', 'vcruntime140.dll', 'z.dll',
  ].map(name => `${voiceRoot}/bin/${name}`),
  'runtime/java/bin/java.exe', 'runtime/java/bin/jli.dll', 'runtime/java/bin/server/jvm.dll', codexBinary, `${codexRoot}/codex-path/rg.exe`,
  `${codexRoot}/bin/codex-code-mode-host.exe`, `${codexRoot}/bin/codex-exec-server.exe`,
  `${codexRoot}/codex-resources/codex-command-runner.exe`, `${codexRoot}/codex-resources/codex-windows-sandbox-setup.exe`,
]);

// Only the dependency catalog and JRE have variable names.
// A checksum supplied by the same directory cannot expand package.py's public inputs.
const optionalFiles = [
  /^lib\/[\w.+-]+\.jar$/,
  /^licenses\/dependencies\/(?:[\w.+-]+(?:\.txt|-sources\.jar)|commonx-java9\/AtomicBoolean(?:Utils)?x\.java)$/,
  /^runtime\/java\/legal\/[\w.]+\/(?:LICENSE|ADDITIONAL_LICENSE_INFO|ASSEMBLY_EXCEPTION|[\w.+-]+\.md)$/,
  /^runtime\/java\/conf\/(?:jaxp(?:-strict)?\.properties(?:\.template)?|(?:logging|net|sound)\.properties)$/,
  /^runtime\/java\/conf\/management\/(?:jmxremote\.(?:access|password\.template)|management\.properties)$/,
  /^runtime\/java\/conf\/security\/policy\/(?:README\.txt|\w+\/[\w.-]+\.policy)$/,
  /^runtime\/java\/lib\/(?:classlist|jrt-fs\.jar|(?:fontconfig|psfont)[\w.-]*|tzdb\.dat|tzmappings|jvm\.cfg-default)$/,
  /^runtime\/java\/lib\/(?:jfr\/[\w.-]+\.jfc|security\/(?:blocked\.certs|public_suffix_list\.dat))$/,
];

function optionalFile(name, platform) {
  // Pre-0.2.1 upgrade sources only had the Chinese originals.
  if (name === 'EULA.en.md' || name === 'README.en.txt') return true;
  if (/^(?:lib|licenses\/dependencies)\/steamworks4j-/i.test(name)) return name === steamJava;
  if (name.startsWith('runtime/java/')
    && /\/(?:(?:lib)?(?:python|pypy)[\w.+-]*\.(?:dll|so(?:\.\d+)*)|[\w.-]+\.py[cdowz]?)$/i.test(name)) return false;
  if (optionalFiles.some(rule => rule.test(name))) return true;
  if (platform === 'windows') return /^runtime\/java\/bin\/(?:javaw\.exe|(?:server\/)?[\w.+-]+\.(?:dll|jsa))$/.test(name);
  return /^runtime\/java\/lib\/(?:jexec|(?:server\/)?[\w.+-]+\.(?:so(?:\.\d+)*|jsa))$/.test(name);
}

// Reject backup suffixes and mixed-case names even inside the variable file patterns.
function privateName(part) {
  return /(?:^|[._+-])research[-_.]workspaces(?:[._+-]|$)/i.test(part)
    || /(?:^|[._+-])(?:chat[-_.]?history|conversations|review[-_.]?checkpoints?|__pycache__|cache|pyc|sqlite\d*|config\.toml)(?:[._+-]|$)/i.test(part)
    || /(?:^|[._+-])(?:accounts|roster|send[-_.]?accounts|auth\.json|oauth2?|chatgpt[-_.]?registration|renewal|(?:access|refresh|id)[-_.]?token|credentials?)(?:[._+-]|$)/i.test(part);
}

// The complete official Temurin images have a fixed path and hash set.
// Keep the older minimal-runtime allowlist for upgrades and development fixtures.
export function checkFullJdk(rows, platform) {
  const pinned = {
    windows: '6e981a238a962e672d4b411330a568de63116b37115649444e1bb953885dccd6',
    linux: '183fa4a3ecdb40e90dd524ee79cfd63c348e7cfc996fce7d8ea64c56e7a7aa58'
  };
  const files = rows.filter(line => /^[a-f0-9]{64}  runtime\/java\//.test(line))
    .map(line => line.slice(79) + ' ' + line.slice(0, 64) + '\n');
  return createHash('sha256').update(files.sort().join('')).digest('hex') === pinned[platform];
}

// Only the exact Git and TeX payloads staged by prepare_tools.py may extend the release.
export function checkTools(rows, platform) {
  const pinned = {
    windows: 'fe3ec4b60bbc875e5c087f9c19f9e4d3756df2f0e036982db009a646203645c2',
    linux: '7449860e8fb7945b403b956a167ed1df2725364175f569528244b8e51ee01b28'
  };
  const files = rows.filter(line => /^[a-f0-9]{64}  runtime\/(?:git|texlive)\//.test(line))
    .map(line => line.slice(74) + ' ' + line.slice(0, 64) + '\n');
  return createHash('sha256').update(files.sort().join('')).digest('hex') === pinned[platform];
}

function parseInventory(text, platform, legacy, prior) {
  assert.ok(platform === 'windows' || platform === 'linux', 'Expected windows or linux');
  const lines = text.split(/\r?\n/);
  if (lines.at(-1) === '') lines.pop();
  const hashes = new Map(), seen = new Set();
  const fullJdk = checkFullJdk(lines, platform);
  const tools = !legacy && checkTools(lines, platform);
  const required = new Set(platform === 'windows' ? REQUIRED_FILES : LINUX_REQUIRED_FILES);
  if (beforeFeaturePacks.has(prior)) {
    for (const file of featurePacks) required.delete(file);
  }
  if (prior === beforeForms) {
    required.delete('resources/i18n/en/forms.json');
    required.delete('resources/i18n/zh-CN/forms.json');
  }
  if (legacy) {
    required.delete('EULA.md');
    required.delete('licenses/runtime/tool-sources.md');
    for (const file of languageFiles) required.delete(file);
    required.add('resources/text/text.x8l');
  }
  for (const [index, line] of lines.entries()) {
    const row = /^([a-f0-9]{64})  ([\w.+/-]+)$/.exec(line);
    assert.ok(row, 'Malformed SHA256SUMS line ' + (index + 1));
    const [, hash, name] = row;
    const parts = name.split('/');
    for (const part of parts) {
      assert.ok(part && !part.startsWith('.') && !part.endsWith('.')
        && !/^(?:con|prn|aux|nul|com[1-9]|lpt[1-9])(?:\.|$)/i.test(part), 'Invalid release path segment');
    }
    // Only a pinned pre-AGPL upgrade source can include the old standalone GPL text.
    if (legacy && name === 'licenses/GPL-3.0.txt') required.add(name);
    assert.ok(required.has(name) || lwjglFiles.has(name) || (fullJdk && name.startsWith('runtime/java/'))
      || (tools && /^runtime\/(?:git|texlive)\//.test(name))
      || (optionalFile(name, platform) && !parts.some(privateName)),
      'Unexpected release path at SHA256SUMS line ' + (index + 1));
    const key = name.toLowerCase();
    assert.ok(!seen.has(key), 'Duplicate release path');
    seen.add(key);
    // GameManager links the client callbacks even with runWithSteam=0. Pin the class-only jar independently.
    if (name.startsWith('lib/base-')) {
      required.add(steamJava);
      if (!legacy) {
        const version = name.slice('lib/base-'.length);
        required.add('lib/i18n-' + version);
        required.add('lib/engine-mcp-' + version);
        required.add('lib/icu4j-79.1.jar');
        required.add('licenses/dependencies/icu4j-LICENSE.txt');
        required.add('licenses/dependencies/icu4j-79.1-sources.jar');
      }
    }
    if (!legacy && (key.startsWith('lib/base-') || zxingFiles.has(name))) {
      for (const path of zxingFiles.keys()) required.add(path);
    }
    if (!legacy && /^(?:lib|licenses\/dependencies)\/(?:core-\d|zxing-core-)/i.test(name)) {
      assert.ok(zxingFiles.has(name), 'Unreviewed ZXing file: ' + name);
      assert.equal(hash, zxingFiles.get(name), 'Changed ZXing file: ' + name);
    }
    if (!legacy && (key.startsWith('lib/base-') || key.startsWith('lib/commonmark-') || autolinkFiles.has(name))) {
      for (const path of autolinkFiles.keys()) required.add(path);
    }
    if (!legacy && /^(?:lib|licenses\/dependencies)\/autolink-/i.test(name)) {
      assert.ok(autolinkFiles.has(name), 'Unreviewed autolink file: ' + name);
      assert.equal(hash, autolinkFiles.get(name), 'Changed autolink file: ' + name);
    }
    if (!legacy && name.startsWith('lib/')) {
      if (!siblings.has(name) && supplementalPrefixes.some(prefix => key.startsWith(prefix))) {
        assert.ok(supplementalJars.has(name), 'Unreviewed supplemental dependency: ' + name);
      }
      if (key.startsWith('lib/base-') || supplementalJars.has(name)) {
        for (const jar of supplementalJars.keys()) required.add(jar);
      }
    }
    if (name === steamJava) {
      assert.equal(hash, '7e90601c974cf84b664461f75a6b4662e85f6a5b116c7183c0a2fdfaedbda9fd',
        'Expected the Java-only steamworks4j client');
    }
    if (name.startsWith('runtime/java/legal/')) {
      for (const notice of javaNotices(parts[3])) required.add(notice);
    }
    hashes.set(name, hash);
  }
  const empty = createHash('sha256').digest('hex');
  // Previously verified upgrade sources may have a subset of today's notices.
  // Check allowed paths before relaxing presence checks for these pinned manifests.
  if (legacy) {
    for (const name of supplementalFiles.keys()) required.delete(name);
    required.delete('licenses/runtime/WINDOWS-CRT.md');
    for (const name of codexRustNotices) required.delete('licenses/codex/' + name);
  }
  for (const name of required) {
    assert.ok(hashes.has(name), 'Missing required release file: ' + name);
    assert.notEqual(hashes.get(name), empty, 'Empty required release file: ' + name);
  }
  if (!legacy) {
    assert.equal(hashes.get('LICENSE'), agplSha256, 'Unexpected AGPL-3.0-only game license');
    for (const [path, hash] of supplementalFiles) {
      assert.equal(hashes.get(path), hash, 'Changed supplemental license file: ' + path);
    }
    for (const [jar, { hash }] of supplementalJars) {
      if (hashes.has(jar)) assert.equal(hashes.get(jar), hash, 'Changed supplemental dependency: ' + jar);
    }
  }
  if (!legacy && [...hashes.keys()].some(name => /^lib\/(?:lwjgl|base)-|^licenses\/lwjgl\//i.test(name))) {
    for (const name of hashes.keys()) {
      if (!/^lib\/lwjgl-/i.test(name)) continue;
      assert.ok(Object.hasOwn(lwjgl.jars, name.slice(4))
        && (!name.includes('-natives-') || name.endsWith('-natives-' + platform + '.jar')),
        'Unreviewed LWJGL dependency: ' + name);
    }
    for (const [jar, expected] of Object.entries(lwjgl.jars)) {
      if (jar.includes('-natives-') && !jar.endsWith('-natives-' + platform + '.jar')) continue;
      assert.equal(hashes.get('lib/' + jar), expected, 'Missing or changed LWJGL dependency: ' + jar);
    }
    for (const [path, expected] of lwjglFiles) {
      assert.equal(hashes.get(path), expected, 'Missing or changed LWJGL notice or source: ' + path);
    }
  }
  if (fullJdk && !legacy) assert.ok(tools, 'Missing or modified bundled Git and TeX');
  return hashes;
}

// Match the two embedded notice forms emitted by package.py's license_locations.
const embeddedNotice = /^jar!\/(?:META-INF\/|license\/)?(?:[\w.+-]+-)?(?:licen[cs]e|notice|copying|copyright)(?:[._-][\w.-]+)?$/i;
const embeddedLicense = /^jar!\/META-INF\/licenses\/[\w+-][\w.+-]*$/i;

// A file and its checksum can both be missing. Cross-check the independent
// dependency index before launching the JVM, without following paths from it.
export function checkDependencyInventory(index, inventory, legacy = false) {
  const rows = index.trimEnd().split(/\r?\n/);
  assert.equal(rows.shift(), 'jar\tlicense or notice');
  const jars = new Set([...inventory].filter(name => name.startsWith('lib/') && name.endsWith('.jar')));
  assert.ok(jars.size, 'Expected runtime dependencies');
  for (const row of rows) {
    const fields = row.split('\t');
    assert.ok(fields.length === 2 && fields[1] && jars.delete(fields[0]), 'Unexpected dependency index entry');
    const locations = fields[1].split(', ');
    if (fields[0] === autolinkJar) {
      for (const notice of [autolinkSource, autolinkLicense, 'licenses/dependencies/SOURCES.md', 'licenses/dependencies/SOURCES.tsv']) {
        assert.ok(locations.includes(notice), 'Missing autolink dependency notice: ' + notice);
      }
    }
    if (fields[0] === zxingJar) {
      for (const notice of [zxingSource, zxingLicense, 'licenses/dependencies/SOURCES.md', 'licenses/dependencies/SOURCES.tsv']) {
        assert.ok(locations.includes(notice), 'Missing ZXing dependency notice: ' + notice);
      }
    }
    if (!legacy && supplementalJars.has(fields[0])) {
      for (const notice of supplementalJars.get(fields[0]).notices) {
        assert.ok(locations.includes(notice), 'Missing supplemental dependency notice: ' + notice);
      }
    }
    if (fields[0] === steamJava) {
      for (const notice of steamNotices) {
        assert.ok(locations.includes(notice), 'Missing steamworks4j dependency notice: ' + notice);
      }
    }
    if (fields[0].startsWith('lib/lwjgl-nuklear-') && fields[0].includes('-natives-')) {
      for (const notice of ['licenses/script/LWJGL3/LICENSE.md', ...proggyNotices]) {
        assert.ok(locations.includes(notice), 'Missing Nuklear dependency notice: ' + notice);
      }
    }
    if (!legacy && /^lib\/lwjgl-/i.test(fields[0])) {
      const jar = fields[0].slice(4);
      assert.ok(Object.hasOwn(lwjgl.jars, jar), 'Unreviewed LWJGL dependency: ' + jar);
      const artifact = jar.split('-' + lwjgl.version)[0];
      const required = [lwjglIndex, ...Object.keys(lwjgl.notices.common), ...Object.keys(lwjgl.notices[artifact] ?? {})];
      for (const name of required) {
        assert.ok(locations.includes(name), 'Missing LWJGL dependency notice: ' + name);
      }
    }
    for (const location of locations) {
      if (location.startsWith('licenses/')) {
        assert.ok(inventory.has(location), 'Missing dependency notice or source: ' + location);
      } else {
        assert.ok(embeddedNotice.test(location) || embeddedLicense.test(location), 'Unexpected dependency notice');
      }
    }
  }
  assert.equal(jars.size, 0, 'Missing dependency index entries');
}

async function checkFile(path) {
  const info = await lstat(path, { bigint: true });
  assert.ok(info.isFile() && info.nlink === 1n && await realpath(path) === path, 'Expected a regular release file');
  return info;
}

// These records can survive a rename to an otherwise valid release filename.
// Inspect only their distinctive headers before creating any verification copy.
async function checkHeader(path) {
  const file = await open(path, 'r');
  try {
    const { buffer, bytesRead } = await file.read({ length: 4096 });
    const text = buffer.toString('utf8', 0, bytesRead).trimStart();
    const archive = /^(?:chat-history|review-checkpoint|proof-scratch|manuscript-scratch|stage-history)-v\d+\t/.test(text);
    const account = text.startsWith('{') && (/"host"\s*:\s*"urn:uuid:/.test(text)
      || /"(?:access_token|refresh_token|id_token|OPENAI_API_KEY|subjectHash)"\s*:/i.test(text));
    assert.ok(!archive && !account && !text.startsWith('SQLite format 3\x00'), 'Unexpected private record in release');
  } finally {
    await file.close();
  }
}

// Compare names before copying. Never descend into player data or follow links.
async function checkContents(source, remaining, prefix = '') {
  let bytes = 0n;
  for (const entry of await readdir(join(source, prefix), { withFileTypes: true })) {
    const name = prefix + entry.name;
    if (!prefix && !controlled.has(name.toLowerCase())) continue;
    const path = join(source, name);
    if (entry.isDirectory()) {
      // MinGit ships license texts here. Enter only when covered by the pinned Git tree.
      const notices = name === 'runtime/git/ucrt64/doc/git-credential-manager' && remaining.has(name + '/LICENSE');
      assert.ok(!entry.name.startsWith('.') && (notices || !privateName(entry.name)), 'Unexpected release directory');
      assert.ok(await realpath(path) === path, 'Unexpected release directory alias');
      bytes += await checkContents(source, remaining, name + '/');
    } else {
      assert.ok(entry.isFile() && remaining.delete(name), 'Unlisted file or link in release content');
      bytes += (await checkFile(path)).size;
      await checkHeader(path);
    }
  }
  return bytes;
}

async function space(path) {
  const { bavail, bsize } = await statfs(path, { bigint: true });
  return bavail * bsize;
}

async function directoryId(path) {
  const info = await lstat(path, { bigint: true });
  assert.ok(info.isDirectory() && await realpath(path) === path, 'Expected an unaliased release directory');
  return [info.dev, info.ino, info.birthtimeNs];
}

async function fileId(path) {
  const info = await checkFile(path);
  const { dev, ino, birthtimeNs, mtimeNs, size } = info;
  return { dev, ino, birthtimeNs, mtimeNs, size };
}

async function digest(path) {
  const hash = createHash('sha256');
  for await (const chunk of createReadStream(path)) hash.update(chunk);
  return hash.digest('hex');
}

// An internally consistent release inventory alone cannot identify the executable we are about to run.
export async function verifiedCodex(directory) {
  const pins = await readFile(new URL(`../src/main/resources/codex-${codexVersion}.properties`, import.meta.url), 'ascii');
  const expected = /^windows-x64=([a-f0-9]{64})$/m.exec(pins)?.[1];
  const binary = join(directory, codexBinary);
  await checkFile(binary);
  assert.equal(await digest(binary), expected, `Expected the original Codex ${codexVersion} Windows executable`);
  return binary;
}

// Authenticate the files independently of the supplied SHA256SUMS, including the Windows smoke copy.
export async function verifySourceHan(directory) {
  const settings = join(directory, 'settings/LaevateinnSettings.x8l');
  await checkFile(settings);
  const text = await readFile(settings, 'utf8');
  const descriptors = text.split(/\r?\n/).map(line => line.trim()).filter(line => line.includes('defaultFontResourceURI'));
  assert.deepEqual(descriptors, [
    'defaultFontResourceURI=["com.xenoamess.cyan_potion.base.visual.Font","ttfFile","' + sourceHan + '"]',
  ], 'Expected the Adobe Source Han Sans SC Normal descriptor');
  assert.ok(!text.includes('SourceHanSans-Normal.ttc'), 'Unexpected old font collection reference');
  for (const [name, sha] of [
    [sourceHan, 'c06f2a5873c8ddbc18aff8cdfe99acefbb4bef5b40a8aa8033f2ea5707327b9a'],
    [sourceHanNotices + '/LICENSE', '9d30aaa9b7278806d2cacbf272b748a84d1bfd97efcc53bba1be4eb0be20c1c4'],
    [sourceHanNotices + '/SOURCES.md', '38e21f2e230ca5820efd8899ac6b0c28fec0e3ca83ef850d65acaba32a8eb790'],
  ]) {
    const path = join(directory, name);
    await checkFile(path);
    assert.equal(await digest(path), sha, 'Unexpected Adobe Source Han Sans 2.000R file: ' + name);
  }
}

async function inspectRelease(source, platform, previous) {
  const manifest = join(source, 'SHA256SUMS');
  await checkFile(manifest);
  const inventory = await readFile(manifest, 'utf8');
  const prior = previous && platform === 'windows' ? createHash('sha256').update(inventory).digest('hex') : '';
  const legacy = priorWindows.has(prior);
  const hashes = parseInventory(inventory, platform, legacy, prior);
  const remaining = new Set(hashes.keys());
  const bytes = await checkContents(source, remaining);
  assert.equal(remaining.size, 0, 'Missing release file or mismatched path spelling');
  return { hashes, inventory, bytes, legacy };
}

// A clean candidate must contain only distribution files. Unlike the smoke copy,
// reject even unlisted top-level player directories without entering them.
export async function verifyContents(source, platform, previous = false) {
  source = await realpath(source);
  const { hashes, legacy } = await inspectRelease(source, platform, previous);
  for (const name of await readdir(source)) {
    assert.ok(name === 'SHA256SUMS' || roots.includes(name) || hashes.has(name), 'Unexpected release root entry');
  }
  for (const [name, hash] of hashes) assert.equal(await digest(join(source, name)), hash, name);
  const inventory = new Set(hashes.keys());
  checkDependencyInventory(await readFile(join(source, 'licenses/dependencies.tsv'), 'utf8'), inventory, legacy);
  return inventory;
}

export async function verifyInventory(source, platform, previous = false) {
  const directory = await realpath(source);
  const inventory = await verifyContents(directory, platform, previous);
  await verifySourceHan(directory);
  return inventory;
}

if (import.meta.main) {
  assert.equal(process.argv.length, 4, 'Usage: node verify-inventory.mjs <windows|linux> <release-directory>');
  const files = await verifyInventory(process.argv[3], process.argv[2]);
  console.log('Verified', files.size, process.argv[2], 'release files.');
}

async function copyRelease(source, destination, directories, files, signal, previous) {
  source = await realpath(source);
  const { hashes, inventory, bytes } = await inspectRelease(source, 'windows', previous);
  assert.ok(await space(dirname(destination)) >= bytes + BigInt(Buffer.byteLength(inventory)),
    'Insufficient space for the verification copy');

  await mkdir(destination);
  directories.set(destination, await directoryId(destination));
  for (const [name, hash] of hashes) {
    signal?.throwIfAborted();
    const input = join(source, name), output = join(destination, name);
    let folder = destination;
    for (const part of name.split('/').slice(0, -1)) {
      folder = join(folder, part);
      if (!directories.has(folder)) {
        assert.deepEqual(await directoryId(dirname(folder)), directories.get(dirname(folder)));
        await mkdir(folder);
        directories.set(folder, await directoryId(folder));
      }
    }
    assert.deepEqual(await directoryId(folder), directories.get(folder));
    await checkFile(input);
    try {
      await copyFile(input, output, constants.COPYFILE_EXCL);
      const id = await fileId(output);
      assert.equal(await digest(output), hash, name);
      files.set(output, { id, hash });
    } catch (error) {
      console.warn('Check possible unverified copy. It will not be removed automatically.', output);
      throw error;
    }
  }
  assert.deepEqual(await directoryId(destination), directories.get(destination));
  await writeFile(join(destination, 'SHA256SUMS'), inventory, { flag: 'wx' });
  return new Set(hashes.keys());
}

export async function copyVerifiedRelease(source, destination) {
  return copyRelease(source, resolve(destination), new Map(), new Map());
}

// Only use this invocation's in-memory receipts. Never walk a populated game home,
// trust a mutable on-disk inventory, or remove the home itself (it contains papers).
async function reclaim(destination, directories, files) {
  let removed = 0, bytes = 0n;
  const checkParent = async path => {
    assert.ok(directories.has(path), 'Unexpected directory outside verification copy');
    if (path !== destination) await checkParent(dirname(path));
    assert.deepEqual(await directoryId(path), directories.get(path));
  };
  for (const [path, { id, hash }] of files) {
    try {
      await checkParent(dirname(path));
      assert.deepEqual(await fileId(path), id);
      assert.equal(await digest(path), hash);
      await checkParent(dirname(path));
      assert.deepEqual(await fileId(path), id);
      await unlink(path);
      removed++;
      bytes += id.size;
    } catch (error) {
      console.warn('Skipped changed or inaccessible copy', path, error.code ?? error.message);
    }
  }
  for (const path of [...directories.keys()].reverse()) {
    if (path === destination) continue;
    try {
      await checkParent(path);
      await rmdir(path); // Refuses extra files and directories.
    } catch (error) {
      console.warn('Retained nonempty or changed directory', path, error.code ?? error.message);
    }
  }
  console.log('Removed', removed, 'verified files totaling', String(bytes), 'bytes. Free bytes',
    String(await space(dirname(destination))));
}

export async function withVerifiedRelease(source, destination, verify,
    { keepCopy = false, inUse = () => false, signal, previous = false } = {}) {
  destination = resolve(destination);
  const directories = new Map(), files = new Map();
  try {
    const inventory = await copyRelease(source, destination, directories, files, signal, previous);
    signal?.throwIfAborted();
    const result = await verify(inventory);
    signal?.throwIfAborted();
    return result;
  } finally {
    if (directories.size) {
      if (keepCopy || inUse()) {
        console.warn('Retained verification copy', destination, keepCopy ? '(--keep-copy)' : '(exit unconfirmed)',
          'Review after all processes exit. Preserve papers, research-workspaces and profiles.');
      } else {
        await reclaim(destination, directories, files).catch(error =>
          console.warn('Check remaining verification files', destination, error.message));
      }
    }
  }
}
