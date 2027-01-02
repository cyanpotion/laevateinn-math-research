// Windows-only, offline. Supply two trusted packaged Windows directories, oldest first.
import assert from 'node:assert/strict';
import { checkUpgradePair, readGameVersion } from './upgrade-pair.mjs';
import { execFileSync, spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import { once } from 'node:events';
import { cp, lstat, mkdir, mkdtemp, readFile, readdir, realpath, rename, writeFile } from 'node:fs/promises';
import { join, resolve, sep } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { withEngineLog } from '../../../scripts/laevateinn-engine-log.mjs';
import { EngineMcpClient, waitForEngineReady } from '../../../scripts/mcp-client.mjs';
import { forEachScreenshotRow } from '../../../scripts/screenshot-pixels.mjs';
import { verifyInventory, withVerifiedRelease } from './verify-inventory.mjs';
import { verifyPaperCommand } from './verify-paper-command.mjs';

assert.equal(process.platform, 'win32');
assert.equal(process.argv.length, 4, 'Usage: node verify-upgrade.mjs <old-windows> <new-windows>');
const temp = await realpath(resolve(process.env.TEMP));
const workspace = await realpath(new URL('../../../', import.meta.url));
assert.ok(/^[a-z]:\\cyan_potion\\./i.test(temp) || temp.startsWith(workspace + sep),
  'Set TEMP to a dedicated directory under the workspace or <drive>:/cyan_potion.');
const sources = await Promise.all(process.argv.slice(2).map(name => realpath(name)));
assert.notEqual(sources[0], sources[1]);
for (const source of sources) {
  assert.match(source, /^[a-z]:\\/i);
  assert.ok(!(temp + sep).startsWith(source + sep), 'Keep TEMP outside the release');
}
const run = await mkdtemp(join(temp, 'upgrade-'));
console.log('Synthetic test artifacts', run);
const older = join(run, 'old'), newer = join(run, 'new');
const data = join(run, 'data'), backup = join(run, 'backup');
const profile = join(data, 'profile'), library = join(data, 'papers');
const home = join(run, 'home'), tmp = join(run, 'tmp'), fonts = join(run, 'fonts');
for (const path of [data, profile, library, home, tmp, fonts]) await mkdir(path);
await writeFile(join(profile, 'collection.txt'), library, { flag: 'wx' });

// Keep the host's credentials, Git configuration, proxy overrides and JVM flags out of the game.
const { SystemRoot, ComSpec, PATH } = process.env;
const env = { SystemRoot, ComSpec, PATH, TEMP: tmp, TMP: tmp, TMPDIR: tmp, HOME: home, USERPROFILE: home,
  LOCALAPPDATA: join(home, 'Local'), APPDATA: join(home, 'Roaming'), CODEX_HOME: join(home, '.codex'),
  PSModuleAnalysisCachePath: join(tmp, 'powershell.cache'), GIT_ALLOW_PROTOCOL: 'file',
  GIT_CONFIG_NOSYSTEM: '1', GIT_CONFIG_GLOBAL: join(home, '.gitconfig'), GIT_TERMINAL_PROMPT: '0',
  JAVA_TOOL_OPTIONS: ['java.io.tmpdir=' + tmp, 'user.home=' + home, 'pdfbox.fontcache=' + fonts]
    .map(setting => '"-D' + setting + '"').join(' ') };
const sha = bytes => createHash('sha256').update(bytes).digest('hex');
const report = { mode: 'Windows headless', releases: {}, launches: [] };
const cancellation = new AbortController();
const cancel = () => cancellation.abort();
const signals = ['SIGINT', 'SIGBREAK', 'SIGTERM'];
let running = false;
const options = { signal: cancellation.signal, inUse: () => running };
for (const signal of signals) process.on(signal, cancel);
try {
  await withVerifiedRelease(sources[0], older, () =>
    withVerifiedRelease(sources[1], newer, exercise, options), { ...options, previous: true });
  for (const game of [older, newer]) assert.deepEqual(await readdir(game), ['SHA256SUMS']);
  await writeFile(join(run, 'result.json'), JSON.stringify(report, null, 2) + '\n', { flag: 'wx' });
  console.log('Verified', report.events, 'events and', report.screenshots, 'reader screenshots');
} finally {
  for (const signal of signals) process.off(signal, cancel);
}

async function launch(game, tag, visit) {
  cancellation.signal.throwIfAborted();
  const session = join(run, tag + '-session.json');
  const encoded = value => Buffer.from(value).toString('base64');
  const args = '--headless --profile-base64 ' + encoded(profile) + ' --session-base64 ' + encoded(session);
  const engine = spawn(ComSpec, ['/d', '/v:off', '/s', '/c', '""%LAEVATEINN_START%" ' + args + '"'], {
    cwd: run, env: { ...env, LAEVATEINN_START: join(game, 'Laevateinn.cmd') },
    windowsHide: true, windowsVerbatimArguments: true, stdio: ['ignore', 'pipe', 'pipe'],
  });
  running = Boolean(engine.pid);
  const closed = once(engine, 'close').catch(() => null);
  await withEngineLog(engine, join(run, tag + '.log'), 100_000, async () => {
    const client = new EngineMcpClient(session);
    try {
      const { state } = await waitForEngineReady(client, engine, session, { timeoutMs: 60000, retryMs: 180 });
      cancellation.signal.throwIfAborted();
      assert.equal(state.runtime, 'headless');
      assert.equal(state.screen, 'ROOM');
      assert.equal(state.shellEnabled, false);
      await visit(client, state);
    } finally {
      if (engine.exitCode === null) await client.command('quit').catch(() => {});
      client.close();
      const exit = await Promise.race([closed, delay(15000, null, { ref: false })]);
      if (Number.isInteger(exit?.[0]) && !exit[1]) running = false;
      assert.equal(exit?.[0], 0, 'Packaged process did not exit cleanly');
    }
  });
}

// Reject links before copying a complete synthetic library, including its local Git history.
async function snapshot(root) {
  const hash = createHash('sha256');
  async function inspect(path) {
    const attributes = await lstat(path);
    assert.equal(await realpath(path), path);
    assert.ok(!attributes.isSymbolicLink());
    if (attributes.isDirectory()) {
      hash.update(JSON.stringify([path.slice(root.length)]));
      for (const name of (await readdir(path)).sort()) await inspect(join(path, name));
    } else {
      assert.ok(attributes.isFile() && attributes.nlink === 1);
      hash.update(JSON.stringify([path.slice(root.length), sha(await readFile(path))]));
    }
  }
  await inspect(root);
  return hash.digest('hex');
}

// StudioCanvas added the usage button and a page-specific chat label. Check the
// rest of the frame across builds and the entire PNG on every same-build reopen.
function readerDigests(png) {
  assert.equal(png.readUInt32BE(16), 1440);
  assert.equal(png.readUInt32BE(20), 900);
  const page = createHash('sha256'), controls = createHash('sha256');
  forEachScreenshotRow(png, (row, y, channels) => {
    const span = y >= 28 && y < 77 ? [1098, 1242] : y >= 795 && y < 842 ? [1194, 1352] : null;
    if (!span) {
      page.update(row);
      return;
    }
    const start = span[0] * channels, end = span[1] * channels;
    page.update(row.subarray(0, start)).update(row.subarray(end));
    controls.update(row.subarray(start, end));
  });
  return { page: page.digest('hex'), controls: controls.digest('hex'), png: sha(png) };
}

async function exercise() {
  for (const [label, game] of [['old', older], ['new', newer]]) {
    const inventory = await verifyInventory(game, 'windows', label === 'old');
    report.releases[label] = { files: inventory.size, manifest: sha(await readFile(join(game, 'SHA256SUMS'))),
      version: readGameVersion(await readFile(join(game, 'settings/LaevateinnSettings.x8l'), 'utf8')),
      jar: sha(await readFile(join(game, 'app/laevateinn.jar'))) };
  }
  checkUpgradePair(report.releases.old, report.releases.new);
  let paper;
  const git = (...args) => execFileSync('git.exe', ['--no-optional-locks', '--git-dir=.git', '--work-tree=.',
    '-c', 'core.fsmonitor=false', '-c', 'core.hooksPath=/dev/null', ...args],
  { cwd: paper, env, windowsHide: true, timeout: 15000 }).toString('utf8').trim();
  const head = () => git('rev-parse', 'HEAD');
  const title = 'Three rows';
  const drafts = ['Three rows have four seats each.', 'The total is twelve seats.', 'Multiplication gives twelve.'];
  const screens = new Map(), pages = new Map();
  const archived = [];
  async function visit(game, tag, versions, save = false) {
    const entry = { tag, release: game === older ? 'old' : 'new', reader: {} };
    await launch(game, tag, async (client, state) => {
      assert.equal(state.papers, versions ? 1 : 0);
      const expected = [];
      async function act(command, args) {
        cancellation.signal.throwIfAborted();
        await verifyPaperCommand(client, command, args);
        expected.push([command, args]);
      }
      const press = id => act('press', { id });
      async function check(screen, edition, count) {
        const view = await client.state();
        assert.equal(view.screen, screen);
        assert.equal(view.papers, 1);
        assert.equal(view.edition, edition);
        assert.equal(view.versions, count);
        assert.equal(view.autoResearch, false);
        if (edition) assert.equal(view.pages, 1);
      }
      async function draft(number) {
        await act('save_draft', { title, body: drafts[number - 1] });
        await check('DESK', number, number);
      }
      if (!versions) {
        await press('pool');
        await act('add_topic', { title, question: 'How many seats are there in three rows of four?' });
        await press('start');
        await draft(1);
        await draft(2);
      } else {
        await act('ui_key', { key: 'F3' });
        await press('book_0');
        await check('DESK', versions, versions);
        await press('reader');
        for (let index = versions; index > 0; index--) {
          if (index < versions) await press('older');
          await check('READER', index, versions);
          const png = await readFile(await client.screenshot(join(run, tag + '-' + index + '.png')));
          assert.equal(png.subarray(0, 8).toString('hex'), '89504e470d0a1a0a');
          const key = versions + '-' + index;
          const digest = readerDigests(png);
          const buildKey = entry.release + '-' + key;
          if (screens.has(buildKey)) assert.equal(digest.png, screens.get(buildKey), 'Reader changed for ' + buildKey);
          if (pages.has(key)) assert.equal(digest.page, pages.get(key), 'Reader content changed for ' + key);
          const release = report.releases[entry.release];
          release.controls ??= digest.controls;
          assert.equal(digest.controls, release.controls, 'Unstable reader controls for ' + buildKey);
          screens.set(buildKey, entry.reader[index] = digest.png);
          pages.set(key, digest.page);
        }
        for (let index = 1; index < versions; index++) {
          await press('newer');
          await check('READER', index + 1, versions);
        }
        await press('reader_close');
        await check('DESK', versions, versions);
        if (save) await draft(3);
        if (tag === 'blocked') {
          await assert.rejects(client.command('save_draft', { title, body: drafts[2] }),
            /Research room action unavailable/);
          await check('DESK', 2, 2);
        }
      }
      const history = await client.tool('engine_events');
      assert.equal(history._meta?.['com.xenoamess.cyan-potion/firstRetainedEvent'], undefined);
      assert.deepEqual(history.structuredContent.data.map((event, index) => {
        assert.equal(event.sequence, index + 1);
        assert.equal(event.result.ok, true);
        return [event.command, event.arguments];
      }), expected);
      entry.events = expected.length;
    });
    const books = (await readdir(library)).filter(name => name.startsWith('paper-'));
    assert.equal(books.length, 1);
    paper ??= join(library, books[0]);
    assert.equal(paper, join(library, books[0]));
    entry.head = head();
    entry.versions = JSON.parse(git('show', 'HEAD:paper.json')).versions.length;
    assert.equal(entry.versions, save ? 3 : versions || 2);
    for (let i = 0; i < entry.versions; i++) {
      const edition = join(paper, 'editions', 'v00' + (i + 1));
      const tex = await readFile(join(edition, 'main.tex'));
      const pdf = await readFile(join(edition, 'main.pdf'));
      assert.ok(tex.includes(drafts[i]));
      assert.equal(pdf.subarray(0, 5).toString(), '%PDF-');
      archived[i] ??= [sha(tex), sha(pdf)];
      assert.deepEqual([sha(tex), sha(pdf)], archived[i]);
    }
    report.launches.push(entry);
    console.log(tag, entry.head.slice(0, 10), entry.versions, 'editions,', entry.events, 'events');
  }

  await visit(older, 'baseline', 0);
  const baseline = head();
  await visit(older, 'baseline-reopen', 2);
  assert.equal(head(), baseline);
  const copyOptions = { recursive: true, errorOnExist: true, force: false };
  report.snapshot = await snapshot(data);
  await cp(data, backup, copyOptions);
  assert.equal(await snapshot(backup), report.snapshot);

  // Only block the final Git ref update in this freshly created paper. Keep the failed copy intact.
  await writeFile(join(paper, '.git/refs/heads/master.lock'), 'upgrade fixture', { flag: 'wx' });
  await visit(newer, 'blocked', 2);
  assert.equal(head(), baseline);
  assert.equal((await readFile(join(paper, '.local/save-pending.json'), 'utf8')).trim(), git('show', 'HEAD:paper.json'));
  const staged = git('diff', '--cached', '--name-only', '--').split('\n');
  for (const name of ['paper.json', 'editions/v003/main.pdf', 'editions/v003/main.tex']) assert.ok(staged.includes(name));
  report.failedPaper = await snapshot(paper);
  await visit(older, 'rollback-unrepaired', 2);
  assert.equal(head(), baseline);
  assert.equal(await snapshot(paper), report.failedPaper);

  assert.equal(await snapshot(backup), report.snapshot);
  await rename(data, join(run, 'failed'));
  await cp(backup, data, copyOptions);
  assert.equal(await snapshot(data), report.snapshot);
  await visit(older, 'rollback-restored', 2);
  assert.equal(head(), baseline);
  await visit(newer, 'upgrade', 2, true);
  const upgraded = head();
  assert.equal(git('rev-list', '--parents', '-1', upgraded), upgraded + ' ' + baseline);
  await visit(older, 'rollback-after-upgrade', 3);
  assert.equal(head(), upgraded);
  await visit(newer, 'upgrade-reopen', 3);
  assert.equal(head(), upgraded);
  assert.equal(await snapshot(backup), report.snapshot);
  report.readerContent = Object.fromEntries(pages);
  assert.equal(pages.size, 5);
  report.archived = archived;
  report.events = report.launches.reduce((sum, entry) => sum + entry.events, 0);
  report.screenshots = report.launches.reduce((sum, entry) => sum + Object.keys(entry.reader).length, 0);
  assert.equal(report.events, 52);
  assert.equal(report.screenshots, 16);
}
