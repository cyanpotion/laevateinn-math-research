import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { createReadStream } from 'node:fs';
import { constants, copyFile, lstat, mkdir, readFile, readdir, realpath, rmdir, statfs, unlink, writeFile } from 'node:fs/promises';
import { dirname, join, resolve } from 'node:path';

const roots = ['app', 'engine', 'lib', 'licenses', 'math_research_public', 'runtime', 'settings', 'resources'];
const top = ['LICENSE', 'README.txt', 'Laevateinn.cmd'];
const controlled = new Set([...roots, ...top].map(name => name.toLowerCase()));
const codexVersion = '0.180.0';
const codexRoot = `runtime/codex/${codexVersion}`;
const codexBinary = `${codexRoot}/bin/codex.exe`;
// package.py adds these notices to both platforms independently of the official runtime archive.
const codexNotices = [
  'Apache-2.0.txt', 'NOTICE', 'SOURCES.md', 'Ratatui-LICENSE.txt', 'WezTerm-LICENSE.txt',
  'ripgrep-COPYING.txt', 'ripgrep-LICENSE-MIT.txt', 'ripgrep-UNLICENSE.txt', 'PCRE2-LICENCE.md',
  'pcre2-sys-LICENSE-MIT.txt', 'sljit-LICENSE.txt', 'bubblewrap-COPYING.txt', 'libcap-License.txt',
  'libcap-NOTICE.txt',
];
// The pinned Windows archive ships its voice library notices and source information alongside the DLLs.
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
export const REQUIRED_FILES = Object.freeze([
  ...top, 'app/launch.ps1', 'app/classpath.args', 'app/laevateinn.jar', 'licenses/dependencies.tsv',
  'licenses/dependencies/SOURCES.md', 'licenses/dependencies/SOURCES.tsv',
  'licenses/cyan_potion/LICENSE', 'licenses/font/source-han-sans/LICENSE',
  'licenses/font/source-han-sans/url.txt', 'licenses/script/LWJGL3/url.txt',
  'licenses/script/log4j/LICENSE', 'licenses/script/slf4j/LICENSE',
  'licenses/script/LWJGL3/LICENSE.md', 'licenses/script/JOML/LICENSE', 'licenses/script/JXINPUT/LICENSE',
  'runtime/java/release', 'runtime/java/NOTICE', ...minimumModules.flatMap(javaNotices),
  'runtime/java/conf/security/java.security', 'runtime/java/lib/security/cacerts', 'runtime/java/lib/jvm.cfg',
  'runtime/java/bin/awt.dll', 'runtime/java/bin/java.dll',
  ...codexNotices.map(name => `licenses/codex/${name}`),
  ...voiceLicenses.map(name => `${voiceRoot}/licenses/${name}`),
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
  ...publicRules.map(name => 'math_research_public/' + name),
  ...['gui.vs', 'gui.fs', 'shader.vs', 'shader.fs'].map(name => 'resources/shaders/' + name),
  'settings/LaevateinnSettings.x8l', 'resources/text/text.x8l',
  'resources/www/icon/icon.png', 'engine/cyan_potion/resources/www/fonts/SourceHanSans-Normal.ttc',
  'runtime/java/bin/java.exe', 'runtime/java/bin/server/jvm.dll', 'runtime/java/lib/modules',
  codexBinary, `${codexRoot}/codex-package.json`, `${codexRoot}/codex-path/rg.exe`,
  `${codexRoot}/bin/codex-code-mode-host.exe`, `${codexRoot}/bin/codex-exec-server.exe`,
  `${codexRoot}/codex-resources/codex-command-runner.exe`, `${codexRoot}/codex-resources/codex-windows-sandbox-setup.exe`,
]);

function parseInventory(text) {
  const lines = text.split(/\r?\n/);
  if (lines.at(-1) === '') lines.pop();
  const hashes = new Map(), seen = new Set(), required = new Set(REQUIRED_FILES);
  for (const [index, line] of lines.entries()) {
    const row = /^([a-f0-9]{64})  ([\w.+/-]+)$/.exec(line);
    assert.ok(row, 'Malformed SHA256SUMS line ' + (index + 1));
    const [, hash, name] = row;
    const parts = name.split('/');
    assert.ok(top.includes(name) || (parts.length > 1 && roots.includes(parts[0])), 'Unexpected release path');
    for (const part of parts) {
      assert.ok(part && !part.startsWith('.') && !part.endsWith('.')
        && !/^(?:con|prn|aux|nul|com[1-9]|lpt[1-9])(?:\.|$)/i.test(part), 'Invalid Windows path segment');
    }
    const key = name.toLowerCase();
    assert.ok(!seen.has(key), 'Duplicate Windows release path');
    seen.add(key);
    if (name.startsWith('runtime/java/legal/')) {
      for (const notice of javaNotices(parts[3])) required.add(notice);
    }
    hashes.set(name, hash);
  }
  const empty = createHash('sha256').digest('hex');
  for (const name of required) {
    assert.ok(hashes.has(name), 'Missing required release file: ' + name);
    assert.notEqual(hashes.get(name), empty, 'Empty required release file: ' + name);
  }
  return hashes;
}

// Match the two embedded notice forms emitted by package.py's license_locations.
const embeddedNotice = /^jar!\/(?:META-INF\/|license\/)?(?:[\w.+-]+-)?(?:licen[cs]e|notice|copying|copyright)(?:[._-][\w.-]+)?$/i;
const embeddedLicense = /^jar!\/META-INF\/licenses\/[\w+-][\w.+-]*$/i;

// A file and its checksum can both be missing. Cross-check the independent
// dependency index before launching the JVM, without following paths from it.
export function checkDependencyInventory(index, inventory) {
  const rows = index.trimEnd().split(/\r?\n/);
  assert.equal(rows.shift(), 'jar\tlicense or notice');
  const jars = new Set([...inventory].filter(name => name.startsWith('lib/') && name.endsWith('.jar')));
  assert.ok(jars.size, 'Expected runtime dependencies');
  for (const row of rows) {
    const fields = row.split('\t');
    assert.ok(fields.length === 2 && fields[1] && jars.delete(fields[0]), 'Unexpected dependency index entry');
    for (const location of fields[1].split(', ')) {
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

// Compare names before copying. Never descend into player data or follow links.
async function checkContents(source, remaining, prefix = '') {
  let bytes = 0n;
  for (const entry of await readdir(join(source, prefix), { withFileTypes: true })) {
    const name = prefix + entry.name;
    if (!prefix && !controlled.has(name.toLowerCase())) continue;
    const path = join(source, name);
    if (entry.isDirectory()) {
      assert.ok(await realpath(path) === path, 'Unexpected release directory alias');
      bytes += await checkContents(source, remaining, name + '/');
    } else {
      assert.ok(entry.isFile() && remaining.delete(name), 'Unlisted file or link in release content');
      bytes += (await checkFile(path)).size;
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

async function copyRelease(source, destination, directories, files, signal) {
  source = await realpath(source);
  const manifest = join(source, 'SHA256SUMS');
  await checkFile(manifest);
  const inventory = await readFile(manifest, 'utf8');
  const hashes = parseInventory(inventory);
  const remaining = new Set(hashes.keys());
  const bytes = await checkContents(source, remaining);
  assert.equal(remaining.size, 0, 'Missing release file or mismatched path spelling');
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
    { keepCopy = false, inUse = () => false, signal } = {}) {
  destination = resolve(destination);
  const directories = new Map(), files = new Map();
  try {
    const inventory = await copyRelease(source, destination, directories, files, signal);
    signal?.throwIfAborted();
    const result = await verify(inventory);
    signal?.throwIfAborted();
    return result;
  } finally {
    if (directories.size) {
      if (keepCopy || inUse()) {
        console.warn('Retained verification copy', destination, keepCopy ? '(--keep-copy)' : '(exit unconfirmed)',
          'Review after all processes exit. Preserve papers and profiles.');
      } else {
        await reclaim(destination, directories, files).catch(error =>
          console.warn('Check remaining verification files', destination, error.message));
      }
    }
  }
}
