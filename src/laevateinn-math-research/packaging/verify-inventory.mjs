import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { copyFile, lstat, mkdir, readFile, readdir, realpath, writeFile } from 'node:fs/promises';
import { dirname, join } from 'node:path';

const roots = ['app', 'engine', 'lib', 'licenses', 'math_research_public', 'runtime', 'settings', 'resources'];
const top = ['LICENSE', 'README.txt', 'Laevateinn.cmd'];
const controlled = new Set([...roots, ...top].map(name => name.toLowerCase()));
export const REQUIRED_FILES = Object.freeze([
  ...top, 'app/launch.ps1', 'app/classpath.args', 'app/laevateinn.jar', 'licenses/dependencies.tsv',
  'math_research_public/rules.json', 'settings/LaevateinnSettings.x8l', 'resources/text/text.x8l',
  'resources/www/icon/icon.png', 'engine/cyan_potion/resources/www/fonts/SourceHanSans-Normal.ttc',
  'runtime/java/bin/java.exe', 'runtime/java/bin/server/jvm.dll', 'runtime/java/lib/modules',
]);

function parseInventory(text) {
  const lines = text.split(/\r?\n/);
  if (lines.at(-1) === '') lines.pop();
  const hashes = new Map(), seen = new Set();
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
    hashes.set(name, hash);
  }
  for (const name of REQUIRED_FILES) assert.ok(hashes.has(name), 'Missing required release file: ' + name);
  return hashes;
}

async function checkFile(path) {
  const info = await lstat(path);
  assert.ok(info.isFile() && info.nlink === 1 && await realpath(path) === path, 'Expected a regular release file');
}

// Compare names before copying. Never descend into player data or follow links.
async function checkContents(source, remaining, prefix = '') {
  for (const entry of await readdir(join(source, prefix), { withFileTypes: true })) {
    const name = prefix + entry.name;
    if (!prefix && !controlled.has(name.toLowerCase())) continue;
    const path = join(source, name);
    if (entry.isDirectory()) {
      assert.ok(await realpath(path) === path, 'Unexpected release directory alias');
      await checkContents(source, remaining, name + '/');
    } else {
      assert.ok(entry.isFile() && remaining.delete(name), 'Unlisted file or link in release content');
    }
  }
}

export async function copyVerifiedRelease(source, destination) {
  source = await realpath(source);
  const manifest = join(source, 'SHA256SUMS');
  await checkFile(manifest);
  const inventory = await readFile(manifest, 'utf8');
  const hashes = parseInventory(inventory);
  const remaining = new Set(hashes.keys());
  await checkContents(source, remaining);
  assert.equal(remaining.size, 0, 'Missing release file or mismatched path spelling');

  await mkdir(destination);
  for (const [name, hash] of hashes) {
    const input = join(source, name), output = join(destination, name);
    await mkdir(dirname(output), { recursive: true });
    await checkFile(input);
    await copyFile(input, output);
    assert.equal(createHash('sha256').update(await readFile(output)).digest('hex'), hash, name);
  }
  await writeFile(join(destination, 'SHA256SUMS'), inventory);
  return new Set(hashes.keys());
}
