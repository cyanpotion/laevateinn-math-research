// Synthetic bytes only. Never import the Windows launcher or use a real release.
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { link, lstat, mkdir, mkdtemp, readFile, realpath, rename, rm, symlink, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import test from 'node:test';
import { REQUIRED_FILES, withVerifiedRelease } from './verify-inventory.mjs';

const binary = 'runtime/java/bin/java.exe';
const row = name => createHash('sha256').update(name).digest('hex') + '  ' + name;
const inventory = REQUIRED_FILES.map(row).join('\n') + '\n';
const missing = path => assert.rejects(lstat(path), { code: 'ENOENT' });

async function put(path, value) {
  await mkdir(dirname(path), { recursive: true });
  await writeFile(path, value);
}

async function fixture(t) {
  const parent = await realpath(tmpdir());
  const run = await mkdtemp(join(parent, 'laevateinn-cleanup-'));
  t.after(async () => {
    assert.equal(await realpath(run), run);
    assert.equal(dirname(run), parent);
    await rm(run, { recursive: true, force: true });
  });
  const warnings = [];
  t.mock.method(console, 'warn', (...parts) => warnings.push(parts.join(' ')));
  const source = join(run, '原包');
  const game = join(run, '研究室 Lævateinn');
  for (const name of REQUIRED_FILES) await put(join(source, name), name);
  await put(join(source, 'SHA256SUMS'), inventory);
  const verify = (visit, options) => withVerifiedRelease(source, game, visit, options);
  return { run, game, source, verify, warnings };
}

test('cleans only this copy and keeps the manifest, papers, logs, screenshots and profile', async t => {
  const { run, game, source, verify, warnings } = await fixture(t);
  const evidence = ['first-engine.log', 'room.png', '玩家 Læ/studio/room.txt',
    '研究室 Lævateinn/researches/paper-1/editions/v001/main.pdf',
    '研究室 Lævateinn/research-workspaces/paper-1/Draft.lean', 'other-run/' + binary];
  await verify(async files => {
    assert.deepEqual(files, new Set(REQUIRED_FILES));
    assert.equal(await readFile(join(game, binary), 'utf8'), binary);
    for (const name of evidence) await put(join(run, name), name);
  });
  for (const name of REQUIRED_FILES) {
    await missing(join(game, name));
    assert.equal(await readFile(join(source, name), 'utf8'), name);
  }
  await missing(join(game, 'runtime'));
  assert.equal(await readFile(join(game, 'SHA256SUMS'), 'utf8'), inventory);
  for (const name of evidence) assert.equal(await readFile(join(run, name), 'utf8'), name);
  assert.deepEqual(warnings, []);
});

test('a failed check still reclaims the copied runtime and propagates the original failure', async t => {
  const { game, verify } = await fixture(t);
  const failure = new Error('synthetic assertion');
  await assert.rejects(verify(() => { throw failure; }), error => error === failure);
  await missing(join(game, 'runtime'));
});

test('an interrupted verification cleans up after the child exits', async t => {
  const { game, verify } = await fixture(t);
  const work = join(game, 'research-workspaces/paper-42/local.md');
  const controller = new AbortController();
  let busy = true;
  await assert.rejects(verify(async () => {
    await put(work, 'unfinished');
    controller.abort();
    busy = false;
  }, { signal: controller.signal, inUse: () => busy }), { name: 'AbortError' });
  await missing(join(game, 'runtime'));
  assert.equal(await readFile(work, 'utf8'), 'unfinished');
});

test('failed copying reclaims only previously verified files', async t => {
  const { game, source, verify, warnings } = await fixture(t);
  const last = REQUIRED_FILES.at(-1);
  await put(join(source, last), 'unverified');
  await assert.rejects(verify(assert.fail), error => error.code === 'ERR_ASSERTION' && error.message.startsWith(last));
  await missing(join(game, binary));
  assert.equal(await readFile(join(game, last), 'utf8'), 'unverified');
  assert.ok(warnings.some(message => message.includes('unverified copy') && message.includes(join(game, last))));
});

test('an existing destination is never claimed, even if its binary matches', async t => {
  const { game, verify } = await fixture(t);
  await put(join(game, binary), binary);
  await assert.rejects(verify(assert.fail), { code: 'EEXIST' });
  assert.equal(await readFile(join(game, binary), 'utf8'), binary);
});

test('a forged inventory cannot authorize extra files or edits inside managed directories', async t => {
  const { game, verify, warnings } = await fixture(t);
  const extra = 'app/notes.txt';
  await verify(async files => {
    files.add(extra);
    await put(join(game, extra), extra);
    await put(join(game, binary), binary.toUpperCase());
    await put(join(game, 'SHA256SUMS'), row(extra) + '\n');
  });
  assert.equal(await readFile(join(game, extra), 'utf8'), extra);
  assert.equal(await readFile(join(game, binary), 'utf8'), binary.toUpperCase());
  await missing(join(game, 'app/launch.ps1'));
  assert.ok(warnings.length);
});

test('hard links and same-byte replacements are retained', async t => {
  const { run, game, verify } = await fixture(t);
  const replaced = join(game, 'app/launch.ps1');
  await verify(async () => {
    await link(join(game, binary), join(run, 'linked'));
    await rename(replaced, join(run, 'original'));
    await put(replaced, 'app/launch.ps1');
  });
  assert.equal(await readFile(replaced, 'utf8'), 'app/launch.ps1');
  assert.equal(await readFile(join(game, binary), 'utf8'), binary);
  assert.equal(await readFile(join(run, 'linked'), 'utf8'), binary);
});

for (const name of ['', 'runtime']) {
  test('never follows a junction replacing ' + (name || 'the game home'), async t => {
    const { run, game, verify, warnings } = await fixture(t);
    const moved = join(run, 'moved');
    const target = join(game, name);
    await verify(async () => {
      await rename(target, moved);
      await symlink(moved, target, 'junction');
    });
    assert.ok((await lstat(target)).isSymbolicLink());
    assert.equal(await readFile(join(game, binary), 'utf8'), binary);
    assert.ok(warnings.length);
  });
}

for (const [reason, options] of [
  ['exit unconfirmed', { inUse: () => true }],
  ['--keep-copy', { keepCopy: true }],
]) {
  test('retains the entire copy on failure with ' + reason, async t => {
    const { game, verify, warnings } = await fixture(t);
    await assert.rejects(verify(() => { throw new Error('failed'); }, options), /failed/);
    for (const name of REQUIRED_FILES) assert.equal(await readFile(join(game, name), 'utf8'), name);
    assert.ok(warnings.some(message => message.includes(reason) && message.includes(game)));
  });
}
