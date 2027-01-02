// Tiny offline releases only. Importing the Windows smoke test would launch the game.
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { link, mkdir, mkdtemp, readdir, readFile, realpath, rm, rmdir, symlink, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import test from 'node:test';
import { checkDependencyInventory, copyVerifiedRelease, LINUX_REQUIRED_FILES, REQUIRED_FILES,
  verifiedCodex, verifyContents, verifyInventory, checkTools } from './verify-inventory.mjs';
import { contents, row, supplemental } from './inventory-fixture.mjs';

test('isolated tool binaries cannot extend an unverified distribution', () => {
  for (const platform of ['windows', 'linux']) {
    assert.equal(checkTools([], platform), false);
    assert.equal(checkTools(['0'.repeat(64) + '  runtime/git/bin/git'], platform), false);
    assert.equal(checkTools(['1'.repeat(64) + '  runtime/texlive/bin/windows/pdflatex.exe'], platform), false);
  }
});

test('requires the indexed license and sources even when omitted from disk and SHA256SUMS', () => {
  const files = ['licenses/dependencies/example.txt', 'licenses/dependencies/example-sources.jar',
    'licenses/dependencies/SOURCES.tsv'];
  const index = 'jar\tlicense or notice\r\nlib/example.jar\t' + files.join(', ') + '\r\n'
    + 'lib/embedded.jar\tjar!/META-INF/LICENSE, jar!/META-INF/NOTICE\r\n';
  const inventory = new Set(['lib/example.jar', 'lib/embedded.jar', ...files]);
  checkDependencyInventory(index, inventory);
  for (const bad of ['unchecked', 'jar!/', 'jar!/../LICENSE', 'jar!/META-INF/MANIFEST.MF']) {
    assert.throws(() => checkDependencyInventory(index.replace('jar!/META-INF/LICENSE', bad), inventory),
      /Unexpected dependency notice/);
  }
  for (const name of files) {
    const missing = new Set(inventory);
    missing.delete(name);
    assert.throws(() => checkDependencyInventory(index, missing),
      { message: 'Missing dependency notice or source: ' + name });
  }
  assert.throws(() => checkDependencyInventory(index.replace('embedded.jar', 'example.jar'), inventory),
    /Unexpected dependency/);
  inventory.add('lib/extra.jar');
  assert.throws(() => checkDependencyInventory(index, inventory), /Missing dependency index/);
});

const lwjglIndex = 'licenses/lwjgl/SOURCES.json';
const catalogBytes = await readFile(new URL(lwjglIndex, import.meta.url));
const lwjgl = JSON.parse(catalogBytes);
const dependencyTable = 'licenses/dependencies/SOURCES.tsv';
const dependencyCatalog = await readFile(new URL(dependencyTable, import.meta.url), 'utf8');

async function externalFiles(jar) {
  const [, binaryHash, sourceHash, url, license] = dependencyCatalog.split(/\r?\n/)
    .find(line => line.startsWith(jar + '\t')).split('\t');
  const text = 'licenses/dependencies/' + license;
  const licenseHash = createHash('sha256').update(await readFile(new URL(text, import.meta.url))).digest('hex');
  return [['lib/' + jar, binaryHash], ['licenses/dependencies/' + url.split('/').at(-1), sourceHash], [text, licenseHash]];
}

const autolinkFiles = await externalFiles('autolink-0.11.0.jar');
const externalRows = entries => entries.map(([name, hash]) => hash + '  ' + name + '\n').join('');
const extra = 'lib/sample.jar';
const journalRules = ['math_research_public/docs/research/JOURNAL_POOL.md',
  'math_research_public/docs/research/TOPIC_SELECTION.md'];
// Check the packaging inputs independently of the verifier's list, including the original voice notices.
const proggyNotices = ['licenses/font/ProggyClean-LICENSE.txt', 'licenses/font/ProggyClean-SOURCES.md'];
const engineAndRuntimeNotices = [
  'licenses/cyan_potion/LICENSE', 'licenses/font/source-han-sans/LICENSE', ...proggyNotices,
  'licenses/script/LWJGL3/LICENSE.md', 'licenses/script/JOML/LICENSE', 'licenses/script/JXINPUT/LICENSE',
  'runtime/java/release', 'runtime/java/NOTICE', 'runtime/java/legal/java.base/LICENSE',
  'runtime/java/legal/java.base/ADDITIONAL_LICENSE_INFO', 'runtime/java/legal/java.base/ASSEMBLY_EXCEPTION',
];
const codexNotices = (await readdir(new URL('./licenses/codex/', import.meta.url)))
  .filter(name => !name.startsWith('.')).map(name => 'licenses/codex/' + name);
const voice = 'runtime/codex/0.180.0/codex-resources/voice/';
const voiceNotices = [
  'NOTICE.md', 'manifest.json', 'runtime.json', 'sources.json', 'windows-crt.json',
  'licenses/LGPL-2.1.txt', 'licenses/libffi.txt', 'licenses/Opus.txt', 'licenses/PCRE2.md',
  'licenses/proxy-libintl.txt', 'licenses/sljit.txt', 'licenses/zlib.txt',
].map(name => voice + name);
const voiceSamples = ['codex-voice-host.exe', 'opus.dll', 'gstopus.dll', 'vcruntime140.dll']
  .map(name => voice + 'bin/' + name);
const files = [...REQUIRED_FILES, extra];
const playerFiles = ['researches/notes.txt', 'research-workspaces/paper-42/Draft.lean',
  'paper_lessons_learned/list.md', '.laevateinn/studio/room.txt'];

async function fixture(t, names = files, extras = playerFiles) {
  const parent = await realpath(tmpdir());
  const root = await mkdtemp(join(parent, 'laevateinn-inventory-'));
  t.after(async () => {
    assert.equal(dirname(await realpath(root)), parent);
    await rm(root, { recursive: true, force: true, maxRetries: 5 });
  });
  const source = join(root, '发行目录 Læ');
  const destination = join(root, '验证副本');
  for (const name of [...names, ...extras]) {
    const path = join(source, name);
    await mkdir(dirname(path), { recursive: true });
    await writeFile(path, contents(name));
  }
  async function copy(inventory = names.map(row).join('\n') + '\n') {
    await writeFile(join(source, 'SHA256SUMS'), inventory);
    return copyVerifiedRelease(source, destination);
  }
  return { source, destination, copy };
}

test('copies exactly the listed release files and ignores empty directories and player data', async t => {
  const { source, destination, copy } = await fixture(t);
  await mkdir(join(source, 'runtime/empty/nested'), { recursive: true });
  const inventory = files.map(row).join('\r\n') + '\r\n';
  assert.deepEqual(await copy(inventory), new Set(files));
  assert.equal(await readFile(join(destination, 'SHA256SUMS'), 'utf8'), inventory);
  for (const name of files) assert.equal(await readFile(join(destination, name), 'utf8'), contents(name));
  for (const name of playerFiles) {
    await assert.rejects(readFile(join(destination, name)), { code: 'ENOENT' });
    assert.equal(await readFile(join(source, name), 'utf8'), name);
  }
});

test('accepts a final entry without a line terminator', async t => {
  const { copy } = await fixture(t);
  assert.deepEqual(await copy(files.map(row).join('\n')), new Set(files));
});

test('the Windows smoke test cannot copy a listed player archive', async t => {
  const { copy, destination } = await fixture(t, [...files, 'resources/CHAT-History/conversations.bin']);
  await assert.rejects(copy(), /Unexpected release path/);
  await assert.rejects(readdir(destination), { code: 'ENOENT' });
});

const platformFiles = {
  windows: [...REQUIRED_FILES, 'runtime/java/bin/server/classes.jsa', 'runtime/java/bin/javaw.exe'],
  linux: [...LINUX_REQUIRED_FILES, 'runtime/java/lib/server/classes.jsa'],
};

test('Linux requires Java, all launcher executables and the complete Codex voice library set', async t => {
  const { source } = await fixture(t, [], []);
  await mkdir(source);
  const sums = platformFiles.linux.map(row).join('\n') + '\n';
  const empty = createHash('sha256').digest('hex');
  const codex = 'runtime/codex/0.180.0/';
  const libraries = LINUX_REQUIRED_FILES.filter(path => path.startsWith(voice + 'lib/'));
  assert.equal(new Set(libraries).size, 26);
  assert.equal(libraries.filter(path => path.startsWith(voice + 'lib/gstreamer-1.0/')).length, 7);
  assert.ok(libraries.includes(voice + 'lib/libopus.so.0'));
  for (const name of [
    'runtime/java/lib/libjli.so', 'runtime/java/lib/libjava.so', 'runtime/java/bin/java', 'runtime/java/lib/jspawnhelper',
    codex + 'bin/codex', codex + 'bin/codex-code-mode-host', codex + 'bin/codex-exec-server',
    codex + 'codex-path/rg', codex + 'codex-resources/bwrap', voice + 'bin/codex-voice-host', ...libraries,
  ]) {
    await writeFile(join(source, 'SHA256SUMS'), sums.replace(row(name) + '\n', ''));
    await assert.rejects(verifyInventory(source, 'linux'), { message: 'Missing required release file: ' + name });
    await writeFile(join(source, 'SHA256SUMS'), sums.replace(row(name), empty + '  ' + name));
    await assert.rejects(verifyInventory(source, 'linux'), { message: 'Empty required release file: ' + name });
  }
});

for (const [platform, required] of Object.entries(platformFiles)) {
  const names = [...required, 'lib/java-jwt-4.5.0.jar', 'licenses/dependencies/example-sources.jar',
    'licenses/dependencies/commonx-java9/AtomicBooleanx.java', 'runtime/java/conf/management/jmxremote.password.template',
    'runtime/java/conf/security/policy/unlimited/default_US_export.policy', 'runtime/java/legal/java.base/asm.md'];
  const sums = names.map(row).join('\n') + '\n';
  test(platform + ' requires the official AGPL-3.0-only license even if SHA256SUMS is rewritten', async t => {
    const { source } = await fixture(t, [], []);
    await mkdir(source);
    const name = 'LICENSE';
    const manifest = join(source, 'SHA256SUMS');
    await writeFile(manifest, sums.replace(row(name) + '\n', ''));
    await assert.rejects(verifyInventory(source, platform), { message: 'Missing required release file: ' + name });
    const changed = createHash('sha256').update(contents(name).slice(0, -1)).digest('hex');
    await writeFile(manifest, sums.replace(row(name), changed + '  ' + name));
    await assert.rejects(verifyInventory(source, platform), /Unexpected AGPL-3.0-only game license/);
    await assert.rejects(verifyInventory(source, platform, true), /Unexpected AGPL-3.0-only game license/);
    for (const extra of ['licenses/GPL-3.0.txt', 'licenses/AGPL-3.0.txt']) {
      await writeFile(manifest, sums + row(extra) + '\n');
      await assert.rejects(verifyInventory(source, platform, true), /Unexpected release path/);
    }
  });

  test(platform + ' requires complete language packs and the native engine version of i18n', async t => {
    const { source } = await fixture(t, [], []);
    await mkdir(source);
    const manifest = join(source, 'SHA256SUMS');
    const translations = ['languages.json'];
    for (const tag of ['en', 'zh-CN']) {
      const files = await readdir(new URL('../../../resources/i18n/' + tag + '/', import.meta.url));
      assert.ok(files.includes('game.json') && files.includes('forms.json'));
      translations.push(...files.map(file => tag + '/' + file));
    }
    for (const name of translations) {
      const path = 'resources/i18n/' + name;
      assert.ok(required.includes(path));
      await writeFile(manifest, sums.replace(row(path) + '\n', ''));
      await assert.rejects(verifyInventory(source, platform), { message: 'Missing required release file: ' + path });
      await assert.rejects(verifyInventory(source, platform, true), { message: 'Missing required release file: ' + path });
    }
    await writeFile(manifest, sums + ['en', 'zh-CN'].map(tag => row('resources/i18n/' + tag + '/unlisted.json') + '\n').join(''));
    await assert.rejects(verifyInventory(source, platform), /Unexpected release path/);
    await writeFile(manifest, sums + row('resources/text/text.x8l') + '\n');
    await assert.rejects(verifyInventory(source, platform, true), /Unexpected release path/);
    const steam = '7e90601c974cf84b664461f75a6b4662e85f6a5b116c7183c0a2fdfaedbda9fd  lib/steamworks4j-1.10.0-java.jar\n';
    await writeFile(manifest, sums + steam + row('lib/base-1.jar') + '\n' + row('lib/i18n-2.jar') + '\n');
    await assert.rejects(verifyInventory(source, platform), { message: 'Missing required release file: lib/i18n-1.jar' });
  });

  test(platform + ' checks supplemental licenses, provenance and their original dependency entries', async t => {
    const { source } = await fixture(t, [], []);
    await mkdir(source);
    const catalog = 'licenses/supplemental/SOURCES.json';
    assert.deepEqual(Object.keys(supplemental).sort(),
      ['commonmark', 'groovy', 'jbig2', 'joml', 'jxinput', 'stax2-api', 'unicode', 'woodstox-core']);
    assert.deepEqual(Object.keys(supplemental.unicode.jars).sort(), ['fontbox-3.0.8.jar', 'pdfbox-3.0.8.jar']);
    const records = Object.entries(supplemental).flatMap(([name, group]) =>
      Object.entries(group.jars).map(([jar, sha256]) => [name, { ...group, jar, sha256 }]));
    const manifest = sums + row('lib/pdfbox-io-3.0.8.jar') + '\n' + row('lib/groovy-jsr223-6.0.2.jar') + '\n'
      + externalRows(autolinkFiles)
      + records.map(([, { jar, sha256 }]) => sha256 + '  lib/' + jar + '\n').join('');
    const reject = async (text, error) => {
      await writeFile(join(source, 'SHA256SUMS'), text);
      await assert.rejects(verifyInventory(source, platform), error);
    };
    // A complete manifest reaches the disk check without needing the runtime binaries.
    await reject(manifest, /Missing release file/);
    await reject(manifest.replace(externalRows(autolinkFiles), ''), /Missing required release file: lib\/autolink-/);
    await reject(manifest + row('lib/commonmark-ext-task-list-items-0.23.0.jar'), /Unreviewed supplemental dependency/);
    for (const jar of ['joml-0.0.jar', 'groovy-4.0.34.jar', 'JXInput-1.0.2.jar', 'jbig2-imageio-3.0.4.jar']) {
      await reject(manifest + row('lib/' + jar), /Unreviewed supplemental dependency/);
    }
    await reject(manifest + row('lib/pdfbox-3.0.9.jar'), /Unreviewed supplemental dependency/);
    await reject(manifest + row('lib/fontbox-3.0.9.jar'), /Unreviewed supplemental dependency/);
    await reject(manifest + row('licenses/supplemental/joml/extra.txt'), /Unexpected release path/);
    const replacements = new Set([catalog]);
    for (const [artifact, record] of records) {
      const jar = 'lib/' + record.jar;
      const original = record.sha256 + '  ' + jar;
      await reject(manifest.replace(original + '\n', ''), { message: 'Missing required release file: ' + jar });
      await reject(manifest.replace(original, row(jar)), /Changed supplemental dependency/);
      const extra = Object.keys(record.files).map(name => `licenses/supplemental/${artifact}/${name}`);
      for (const path of extra) replacements.add(path);
      const notices = [...record.existing, catalog, ...extra];
      const index = items => 'jar\tlicense or notice\n' + jar + '\t' + items.join(', ') + '\n';
      const inventory = new Set([jar, ...notices]);
      checkDependencyInventory(index(notices), inventory);
      for (const missing of notices) {
        assert.throws(() => checkDependencyInventory(index(notices.filter(name => name !== missing)), inventory),
          { message: 'Missing supplemental dependency notice: ' + missing });
      }
    }
    for (const name of replacements) {
      await reject(manifest.replace(row(name) + '\n', ''), { message: 'Missing required release file: ' + name });
      await reject(manifest.replace(row(name), 'f'.repeat(64) + '  ' + name), /Changed supplemental license file/);
      await assert.rejects(verifyInventory(source, platform, true), /Changed supplemental license file/);
    }
  });

  for (const [component, entries, other] of [
    ['ZXing', await externalFiles('core-3.5.1.jar'), 'lib/core-3.5.0.jar'],
    ['autolink', autolinkFiles, 'lib/autolink-0.10.0.jar'],
  ]) test(platform + ' pins ' + component + ', sources and upstream notices', async t => {
    const { source } = await fixture(t, [], []);
    await mkdir(source);
    const [[binary], [sources], [text]] = entries;
    const manifest = sums + externalRows(entries);
    const reject = async (input, error) => {
      await writeFile(join(source, 'SHA256SUMS'), input);
      await assert.rejects(verifyInventory(source, platform), error);
    };
    await reject(manifest, /Missing release file/);
    for (const [name, hash] of entries) {
      await reject(manifest.replace(hash + '  ' + name + '\n', ''), { message: 'Missing required release file: ' + name });
      const changed = new RegExp('Changed ' + component + ' file');
      await reject(manifest.replace(hash + '  ' + name, row(name)), changed);
      await assert.rejects(verifyInventory(source, platform, true), changed);
    }
    await reject(manifest + row(other), new RegExp('Unreviewed ' + component + ' file'));
    const notices = [text, sources, 'licenses/dependencies/SOURCES.md', dependencyTable];
    const inventory = new Set([binary, ...notices]);
    const index = paths => 'jar\tlicense or notice\n' + binary + '\t' + paths.join(', ') + '\n';
    checkDependencyInventory(index(notices), inventory);
    for (const missing of notices) {
      assert.throws(() => checkDependencyInventory(index(notices.filter(name => name !== missing)), inventory),
        { message: 'Missing ' + component + ' dependency notice: ' + missing });
    }
  });

  test(platform + ' requires the Java-only Steam client with its notices and rejects the original bundles', async t => {
    const { source } = await fixture(t, [], []);
    await mkdir(source);
    const jar = 'lib/steamworks4j-1.10.0-java.jar';
    const base = row('lib/base-0.167.3-SNAPSHOT.jar') + '\n';
    const notices = ['licenses/dependencies/steamworks4j-LICENSE.txt',
      'licenses/dependencies/steamworks4j-1.10.0-sources.jar',
      'licenses/dependencies/SOURCES.md', 'licenses/dependencies/SOURCES.tsv'];
    const catalog = await readFile(new URL('./licenses/dependencies/SOURCES.tsv', import.meta.url), 'utf8');
    const digest = catalog.split(/\r?\n/).find(line => line.startsWith(jar.slice(4) + '\t')).split('\t')[1];
    const client = digest + '  ' + jar + '\n';
    const reject = async (manifest, message) => {
      await writeFile(join(source, 'SHA256SUMS'), manifest);
      await assert.rejects(verifyInventory(source, platform), message);
    };
    await reject(sums + base, { message: 'Missing required release file: ' + jar });
    await reject(sums + base + row(jar), /Java-only steamworks4j/);
    for (const other of ['lib/steamworks4j-1.10.0.jar', 'lib/steamworks4j-server-1.10.0.jar',
      'lib/Steamworks4j-2.0.jar', 'licenses/dependencies/steamworks4j-server-1.10.0-sources.jar']) {
      await reject(sums + base + client + row(other), /Unexpected release path/);
    }
    const inventory = new Set([jar, ...notices]);
    const index = listed => 'jar\tlicense or notice\n' + jar + '\t' + listed.join(', ') + '\n';
    checkDependencyInventory(index(notices), inventory);
    for (const missing of notices) {
      await reject(sums.replace(row(missing) + '\n', '') + client + base,
        { message: 'Missing required release file: ' + missing });
      assert.throws(() => checkDependencyInventory(index(notices.filter(name => name !== missing)), inventory),
        { message: 'Missing steamworks4j dependency notice: ' + missing });
    }
  });

  test(platform + ' requires the Nuklear font notices on disk and in the native jar entry', async t => {
    const { source } = await fixture(t, [], []);
    await mkdir(source);
    const jar = 'lib/lwjgl-nuklear-3.4.3-natives-' + platform + '.jar';
    const notices = [lwjglIndex, ...Object.keys(lwjgl.notices.common),
      ...Object.keys(lwjgl.notices['lwjgl-nuklear']), ...proggyNotices];
    const inventory = new Set([jar, ...notices]);
    const index = listed => 'jar\tlicense or notice\n' + jar + '\t' + listed.join(', ') + '\n';
    checkDependencyInventory(index(notices), inventory);
    for (const missing of ['licenses/script/LWJGL3/LICENSE.md', ...proggyNotices]) {
      await writeFile(join(source, 'SHA256SUMS'), sums.replace(row(missing) + '\n', ''));
      await assert.rejects(verifyInventory(source, platform), { message: 'Missing required release file: ' + missing });
      assert.throws(() => checkDependencyInventory(index(notices.filter(name => name !== missing)), inventory),
        { message: 'Missing Nuklear dependency notice: ' + missing });
    }
  });

  test(platform + ' pins LWJGL binaries, native notices and OpenAL sources independently', async t => {
    const { source } = await fixture(t, [], []);
    await mkdir(source);
    const expected = new Map(names.map(name => [name, row(name).slice(0, 64)]));
    expected.set(lwjglIndex, createHash('sha256').update(catalogBytes).digest('hex'));
    for (const group of Object.values(lwjgl.notices)) {
      for (const [name, record] of Object.entries(group)) expected.set(name, record.sha256);
    }
    let count = 0;
    for (const [jar, hash] of Object.entries(lwjgl.jars)) {
      if (jar.includes('-natives-') && !jar.endsWith('-natives-' + platform + '.jar')) continue;
      expected.set('lib/' + jar, hash);
      count++;
    }
    assert.equal(count, 57);
    const check = async (map, error) => {
      await writeFile(join(source, 'SHA256SUMS'), [...map].map(([path, hash]) => hash + '  ' + path).join('\n'));
      await assert.rejects(verifyInventory(source, platform), error);
    };
    // The complete catalog reaches the file check. This fixture has no binaries on disk.
    await check(expected, /Missing release file/);
    for (const name of [lwjglIndex, 'licenses/lwjgl/lz4/lz4-1.10.0-LICENSE.txt', 'licenses/lwjgl/zstd/zstd_license.txt',
      'licenses/lwjgl/assimp/draco-1.5.7-LICENSE.txt', 'licenses/lwjgl/assimp/assimp-LWJGL-CI-02087824-LICENSE.txt',
      'licenses/lwjgl/assimp/NOTICE.md', 'licenses/lwjgl/assimp/binaries.tsv',
      'licenses/lwjgl/assimp/pugixml-02087824-LICENSE.txt', 'licenses/lwjgl/assimp/zlib-1.3.1-NOTICE.txt',
      'licenses/lwjgl/openal/COPYING',
      'licenses/lwjgl/openal/OpenAL-Soft-1.25.2-LWJGL-b874cc3-sources.tar.gz',
      'lib/lwjgl-openal-3.4.3-natives-' + platform + '.jar']) {
      const altered = new Map(expected);
      assert.ok(altered.delete(name));
      await check(altered, /Missing or changed LWJGL/);
      await assert.rejects(verifyInventory(source, platform, true), /Missing or changed LWJGL/);
      altered.set(name, 'f'.repeat(64));
      await check(altered, /Missing or changed LWJGL/);
    }
    await check(new Map(expected).set('lib/lwjgl-openal-3.4.4.jar', 'f'.repeat(64)), /Unreviewed LWJGL/);
    for (const module of ['lwjgl-openal', 'lwjgl-assimp']) {
      const jar = 'lib/' + module + '-3.4.3-natives-' + platform + '.jar';
      const locations = [lwjglIndex, ...Object.keys(lwjgl.notices.common), ...Object.keys(lwjgl.notices[module])];
      const index = files => 'jar\tlicense or notice\n' + jar + '\t' + files.join(', ') + '\n';
      checkDependencyInventory(index(locations), new Set([jar, ...locations]));
      for (const missing of locations) {
        const remaining = locations.filter(name => name !== missing);
        assert.throws(() => checkDependencyInventory(index(remaining), new Set([jar, ...remaining])),
          { message: 'Missing LWJGL dependency notice: ' + missing });
      }
    }
  });

  test(platform + ' requires each bundled Codex notice independently of the checksum list', async t => {
    const { source } = await fixture(t, [], []);
    await mkdir(source);
    const notices = voiceNotices.filter(name => platform === 'windows' || name !== voice + 'windows-crt.json');
    for (const missing of [...codexNotices, ...notices]) {
      await writeFile(join(source, 'SHA256SUMS'), sums.replace(row(missing) + '\n', ''));
      await assert.rejects(verifyInventory(source, platform), { message: 'Missing required release file: ' + missing });
    }
  });

  test(platform + ' requires the Adobe font with its source and license and rejects the old collection', async t => {
    const { source } = await fixture(t, [], []);
    await mkdir(source);
    const font = 'engine/cyan_potion/resources/www/fonts/SourceHanSansSC-Normal.otf';
    const old = 'engine/cyan_potion/resources/www/fonts/SourceHanSans-Normal.ttc';
    for (const missing of [font, 'licenses/font/source-han-sans/LICENSE', 'licenses/font/source-han-sans/SOURCES.md']) {
      await writeFile(join(source, 'SHA256SUMS'), sums.replace(row(missing) + '\n', ''));
      await assert.rejects(verifyInventory(source, platform), { message: 'Missing required release file: ' + missing });
    }
    await writeFile(join(source, 'SHA256SUMS'), sums + row(old) + '\n');
    await assert.rejects(verifyInventory(source, platform), /Unexpected release path/);
  });

  test(platform + ' rejects a self-consistent substitute for the Adobe font or settings', async t => {
    const { source } = await fixture(t, names, []);
    const table = 'licenses/dependencies.tsv';
    const index = 'jar\tlicense or notice\nlib/java-jwt-4.5.0.jar\tjar!/META-INF/LICENSE\n';
    await writeFile(join(source, table), index);
    const manifest = sums.replace(row(table), createHash('sha256').update(index).digest('hex') + '  ' + table);
    const settings = 'settings/LaevateinnSettings.x8l';
    const expected = 'defaultFontResourceURI=["com.xenoamess.cyan_potion.base.visual.Font","ttfFile",'
      + '"engine/cyan_potion/resources/www/fonts/SourceHanSansSC-Normal.otf"]';
    for (const config of [expected.replace('SourceHanSansSC-Normal.otf', 'SourceHanSans-Normal.ttc'),
      expected + '\n' + expected, expected]) {
      await writeFile(join(source, settings), config);
      const digest = createHash('sha256').update(config).digest('hex');
      await writeFile(join(source, 'SHA256SUMS'), manifest.replace(row(settings), digest + '  ' + settings));
      await assert.rejects(verifyInventory(source, platform),
        config === expected ? /Unexpected Adobe Source Han Sans 2.000R file/ : /Adobe Source Han Sans SC Normal descriptor/);
    }
  });

  test(platform + ' verifies content hashes offline and refuses unlisted player directories', async t => {
    const { source } = await fixture(t, names, []);
    const index = 'jar\tlicense or notice\nlib/java-jwt-4.5.0.jar\tjar!/META-INF/LICENSE\n';
    const table = 'licenses/dependencies.tsv';
    const manifest = sums.replace(row(table), createHash('sha256').update(index).digest('hex') + '  ' + table);
    await writeFile(join(source, table), index);
    await writeFile(join(source, 'SHA256SUMS'), manifest);
    assert.deepEqual(await verifyContents(source, platform), new Set(names));
    await assert.rejects(verifyInventory(source, platform === 'linux' ? 'windows' : 'linux'), /Unexpected release path/);
    await writeFile(join(source, extra), extra);
    await writeFile(join(source, 'SHA256SUMS'), manifest + row(extra) + '\n');
    await assert.rejects(verifyInventory(source, platform), /Missing dependency index/);
    for (const root of ['researches', 'research-workspaces']) {
      await mkdir(join(source, root));
      await assert.rejects(verifyInventory(source, platform), /Unexpected release root entry/);
      await rmdir(join(source, root));
    }
  });

  test(platform + ' rejects listed local files and aliases in every managed root', async t => {
    const { source } = await fixture(t, [], []);
    await mkdir(source);
    const key = 'a'.repeat(64);
    for (const path of [
      'runtime/java/bin/Python313.dll', 'runtime/java/lib/libpython3.13.so.1.0',
      'runtime/java/lib/libpypy3.11-c.so', 'runtime/java/lib/fontconfig.py',
      'app/accounts/roster.json', 'settings/account/ChatGPT-Registration.JSON', 'app/session/renewal.bin',
      'runtime/codex/0.180.0/auth.json', 'runtime/java/conf/management/jmxremote.password',
      'lib/auth.json.jar', 'lib/refresh_TOKEN.json.jar', 'licenses/dependencies/OAuth.txt',
      'licenses/dependencies/ROSTER.json.txt', 'lib/logs_2.sqlite.jar', 'lib/review.pyc.jar',
      'licenses/dependencies/archive.ReNeWaL.bin.txt', 'app/review-checkpoints/' + key + '.bin',
      'engine/cyan_potion/Chat-History/' + key, 'resources/CONVERSATIONS.bin', 'lib/Chat_History.jar',
      'research-workspaces/paper-42/Draft.lean', 'lib/research-workspaces.jar',
      'licenses/dependencies/archive.Research-Workspaces.txt', voice + 'lib/research-workspaces/draft.so',
      voice + 'licenses/extra.txt', voice + 'licenses/notes.md', voice + 'licenses/extra.so',
      voice + 'lib/extra.so.0', voice + 'lib/gstreamer-1.0/libextra.so',
      'math_research_public/analysis/__pycache__/review.pyc', 'resources/cache/models.json',
      'settings/sources/public-' + key + '.pdf', 'runtime/java/legal/java.base/cache.md',
      voice + 'lib/Review_Checkpoints/other.so', 'math_research_public/papers/private-draft.md',
      'lib/.codex/auth.json', 'app/../lib/sample.jar', 'lib\\auth.json', 'lib/sample.jar:auth.json',
      'app/%2e%2e/auth.json', 'app/renewal.bin.', 'lib/ａｕｔｈ.json.jar',
    ]) {
      await writeFile(join(source, 'SHA256SUMS'), sums + row(path) + '\n');
      await assert.rejects(verifyInventory(source, platform), /Unexpected release path|Invalid release path|Malformed SHA256SUMS/, path);
    }
  });

  test(platform + ' rejects renamed local records even at a required path with a matching hash', async t => {
    const { source, destination } = await fixture(t, names, []);
    const file = 'app/classpath.args', key = 'b'.repeat(64);
    const manifest = join(source, 'SHA256SUMS');
    for (const record of [
      'SQLite format 3\x00synthetic',
      'chat-history-v1\t' + key + '\n\x00', 'chat-history-v2\t' + key + '\n\x00',
      'review-checkpoint-v1\t' + key + '\t' + key + '\n',
      '{"host":"urn:uuid:synthetic","client":null,"subjectHash":null}',
      '{"tokens":{"access_token":"synthetic"}}', '\uFEFF{\n "refresh_token" : "synthetic"}',
    ]) {
      const hash = createHash('sha256').update(record).digest('hex');
      await writeFile(join(source, file), record);
      await writeFile(manifest, sums.replace(row(file), hash + '  ' + file));
      await assert.rejects(verifyInventory(source, platform), { message: 'Unexpected private record in release' });
      if (platform === 'windows') {
        await assert.rejects(copyVerifiedRelease(source, destination), /Unexpected private record/);
        await assert.rejects(readdir(destination), { code: 'ENOENT' });
      }
    }
    await writeFile(manifest, sums);
    await writeFile(join(source, file), 'changed');
    await assert.rejects(verifyInventory(source, platform), error => error.code === 'ERR_ASSERTION' && error.message.includes(file));
  });
}

for (const name of [extra, ...journalRules, ...engineAndRuntimeNotices, 'licenses/codex/NOTICE', voice + 'NOTICE.md',
  voice + 'licenses/LGPL-2.1.txt', voice + 'windows-crt.json']) {
  test('rejects same-size changes to ' + name, async t => {
    const { source, copy } = await fixture(t);
    await writeFile(join(source, name), name.toUpperCase());
    await assert.rejects(copy(), error => error.code === 'ERR_ASSERTION' && error.message.includes(name));
  });
}

test('rejects a file missing from the inventory in a managed directory', async t => {
  const { copy } = await fixture(t);
  await assert.rejects(copy(REQUIRED_FILES.map(row).join('\n')));
});

test('rejects a listed file absent from disk', async t => {
  const { copy } = await fixture(t, REQUIRED_FILES);
  await assert.rejects(copy(files.map(row).join('\n')));
});

test('requires all 26 DLLs listed by the Windows Codex 0.180.0 voice runtime', () => {
  const libraries = REQUIRED_FILES.filter(name => name.startsWith(voice + 'bin/') && name.endsWith('.dll'));
  assert.equal(new Set(libraries).size, 26);
});

test('checks the bundled rule set, shaders, notices and required JRE files before copying', async t => {
  const rules = JSON.parse(await readFile(new URL('../math_research_public/rules.json', import.meta.url), 'utf8'));
  const texts = new Set([...rules.common, ...Object.values(rules.steps).flat(), ...Object.values(rules.optional).flat(),
    'rules.json', 'analysis/test_review_metrics.py', 'analysis/test_review_topics.py', 'templates/author-card.example.json']);
  const names = [
    ...[...texts].map(name => 'math_research_public/' + name),
    ...['gui.vs', 'gui.fs', 'shader.vs', 'shader.fs'].map(name => 'resources/shaders/' + name),
    'licenses/font/source-han-sans/url.txt', 'licenses/script/LWJGL3/url.txt',
    'licenses/script/log4j/LICENSE', 'licenses/script/slf4j/LICENSE',
    'licenses/dependencies/SOURCES.md', 'licenses/dependencies/SOURCES.tsv',
    'runtime/java/conf/security/java.security', 'runtime/java/lib/security/cacerts', 'runtime/java/lib/jvm.cfg',
    'runtime/java/bin/awt.dll', 'runtime/java/bin/java.dll', 'runtime/java/bin/jli.dll',
    'runtime/java/legal/java.net.http/LICENSE', 'runtime/java/legal/jdk.httpserver/ASSEMBLY_EXCEPTION',
    'runtime/java/legal/java.desktop/ADDITIONAL_LICENSE_INFO',
  ];
  // A missing file must fail in the manifest parser, even when no managed files are present on disk.
  const { copy } = await fixture(t, []);
  for (const missing of names) {
    const manifest = files.filter(name => name !== missing).map(row).join('\n');
    await assert.rejects(copy(manifest), { message: 'Missing required release file: ' + missing });
  }
});

test('additional bundled Temurin modules also require the complete license set', async t => {
  const { copy } = await fixture(t, []);
  const module = 'runtime/java/legal/java.logging/';
  const manifest = [...files, module + 'LICENSE', module + 'ASSEMBLY_EXCEPTION'].map(row).join('\n');
  await assert.rejects(copy(manifest), { message: 'Missing required release file: ' + module + 'ADDITIONAL_LICENSE_INFO' });
});

test('an empty required notice cannot be approved by listing the matching SHA-256', async t => {
  const { source, copy } = await fixture(t);
  const notice = 'licenses/script/log4j/LICENSE';
  await writeFile(join(source, notice), '');
  const empty = createHash('sha256').digest('hex');
  const manifest = files.map(name => name === notice ? empty + '  ' + name : row(name)).join('\n');
  await assert.rejects(copy(manifest), { message: 'Empty required release file: ' + notice });
});

for (const missing of ['resources/www/icon/laevateinn.png', 'resources/www/icon/laevateinn.ico',
  'Create-Shortcut.cmd', 'Laevateinn.cmd', 'licenses/runtime/WINDOWS-CRT.md', 'README.txt', 'math_research_public/rules.json', ...journalRules,
  ...engineAndRuntimeNotices, ...codexNotices, ...voiceNotices, ...voiceSamples,
  'runtime/codex/0.180.0/bin/codex.exe', 'runtime/codex/0.180.0/codex-path/rg.exe']) {
  test('requires ' + missing + ' even when missing from both disk and inventory', async t => {
    const { copy } = await fixture(t, files.filter(name => name !== missing));
    await assert.rejects(copy(), { message: 'Missing required release file: ' + missing });
  });
}

test('a matching local inventory cannot authorize a substitute Codex binary for --version', async t => {
  const { copy, destination } = await fixture(t);
  await copy();
  await assert.rejects(verifiedCodex(destination), /Expected the original Codex 0\.180\.0/);
});

test('a differently cased LIB directory cannot hide an unlisted file', async t => {
  const { source, copy } = await fixture(t);
  await mkdir(join(source, 'LIB'), { recursive: true });
  await writeFile(join(source, 'LIB/omitted.jar'), 'omitted');
  await assert.rejects(copy());
});

for (const name of playerFiles) {
  test('a valid digest cannot authorize ' + name, async t => {
    const { destination, copy } = await fixture(t);
    await assert.rejects(copy([...files, name].map(row).join('\n')));
    await assert.rejects(readFile(join(destination, name)), { code: 'ENOENT' });
  });
}

for (const [label, entry] of [
  ['duplicate', row(extra) + '\n' + row(extra)],
  ['case alias', row(extra) + '\n' + row(extra).replace('sample.jar', 'SAMPLE.jar')],
  ['extra column', row(extra) + '  ignored'],
  ['empty segment', row(extra).replace('lib/', 'lib//')],
  ['dot segment', row(extra).replace('lib/', 'lib/./')],
  ['parent segment', row(extra).replace('lib/', 'lib/../lib/')],
  ['blank line', '\n' + row(extra)],
]) {
  test('rejects an invalid inventory row with ' + label, async t => {
    const { copy } = await fixture(t);
    await assert.rejects(copy([...REQUIRED_FILES.map(row), entry].join('\n') + '\n'));
  });
}

test('a managed subdirectory cannot redirect the copy into player data', async t => {
  const { source, destination, copy } = await fixture(t, REQUIRED_FILES);
  const privateDir = join(source, 'researches/draft');
  await mkdir(privateDir);
  await writeFile(join(privateDir, 'sample.jar'), extra);
  await symlink(privateDir, join(source, 'lib'), 'junction');
  await assert.rejects(copy(files.map(row).join('\n')));
  await assert.rejects(readFile(join(destination, extra)), { code: 'ENOENT' });
});

test('a managed file cannot be a hard link to a player file', async t => {
  const { source, destination, copy } = await fixture(t);
  await link(join(source, extra), join(source, 'researches/linked.jar'));
  await assert.rejects(copy());
  await assert.rejects(readFile(join(destination, extra)), { code: 'ENOENT' });
});
