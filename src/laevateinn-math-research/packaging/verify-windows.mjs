// Verify the packaged launcher rather than starting the checkout's Java command.
import assert from 'node:assert/strict';
import { execFileSync, spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import { once } from 'node:events';
import { copyFile, mkdir, mkdtemp, readFile, readdir, realpath, writeFile } from 'node:fs/promises';
import { basename, dirname, join, resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { EngineMcpClient, waitForEngineReady } from '../../../scripts/mcp-client.mjs';

assert.equal(process.platform, 'win32');
assert.ok(process.argv[2], 'Supply the freshly packaged Windows directory.');
const source = await realpath(process.argv[2]);
const temp = resolve(process.env.TEMP);
for (const folder of [source, temp]) assert.match(folder, /^F:\\/i);
const run = await mkdtemp(join(temp, 'packaged-'));
console.log('Artifacts ' + run);
const headless = process.argv.includes('--headless');
const game = join(run, headless ? 'Laevateinn' : '研究室 Lævateinn');
const profile = join(run, '玩家 Læ');
const tmp = join(run, 'tmp');
const user = join(run, 'user');
const fonts = join(run, 'fonts');
for (const name of [profile, tmp, user, fonts]) await mkdir(name);

// Deliberately exclude all non-release content, including any existing player directories.
const inventory = await readFile(join(source, 'SHA256SUMS'), 'utf8');
await mkdir(game);
await writeFile(join(game, 'SHA256SUMS'), inventory);
for (const entry of inventory.trimEnd().split('\n')) {
  const [hash, name] = entry.split('  ');
  assert.match(hash, /^[a-f0-9]{64}$/);
  assert.match(name, /^(?:(?:app|engine|lib|licenses|math_research_public|runtime|settings|resources)\/[\w.+/-]+|LICENSE|README\.txt|Laevateinn\.cmd)$/);
  assert.ok(!name.split('/').includes('..'));
  const input = join(source, name), output = join(game, name);
  assert.equal(await realpath(input), input);
  await mkdir(dirname(output), { recursive: true });
  await copyFile(input, output);
  assert.equal(createHash('sha256').update(await readFile(output)).digest('hex'), hash, name);
}

const encoded = text => Buffer.from(text, 'utf8').toString('base64');
const env = { ...process.env, TEMP: tmp, TMP: tmp, TMPDIR: tmp, USERPROFILE: user, HOME: user,
  CODEX_HOME: join(user, '.codex'), LAEVATEINN_START: join(game, 'Laevateinn.cmd'),
  JAVA_TOOL_OPTIONS: ['java.io.tmpdir=' + tmp, 'user.home=' + user, 'pdfbox.fontcache=' + fonts]
    .map(setting => '"-D' + setting + '"').join(' ') };
for (const name of ['JAVA_HOME', 'JDK_JAVA_OPTIONS', '_JAVA_OPTIONS', 'CLASSPATH', 'OPENAI_API_KEY', 'CODEX_API_KEY']) delete env[name];
if (inventory.includes('  runtime/codex/0.180.0/bin/codex.exe\n')) {
  const binary = join(game, 'runtime', 'codex', '0.180.0', 'bin', 'codex.exe');
  const line = execFileSync(binary, ['--version'], {
    env: { SystemRoot: env.SystemRoot, PATH: join(env.SystemRoot, 'System32'),
      TEMP: tmp, TMP: tmp, TMPDIR: tmp, CODEX_HOME: user, USERPROFILE: user, HOME: user },
    // A cold start from a fresh copy can be much slower than a second launch.
    cwd: run, encoding: 'utf8', timeout: 90000, windowsHide: true,
  }).trim();
  assert.match(line, /\b0\.180\.0$/);
  console.log('Bundled', line);
}

await launch('first', firstVisit);
await launch('restart', restart);

async function launch(tag, visit) {
  const session = join(run, tag + '-session.json');
  const args = ['--profile-base64', encoded(profile), '--session-base64', encoded(session)];
  if (headless) args.push('--headless');
  const engine = spawn(process.env.ComSpec, ['/d', '/v:off', '/s', '/c',
    '""%LAEVATEINN_START%" ' + args.join(' ') + '"'], {
    cwd: run, env, windowsHide: true, windowsVerbatimArguments: true, stdio: ['ignore', 'pipe', 'pipe'],
  });
  const closed = once(engine, 'close');
  let output = '';
  for (const stream of [engine.stdout, engine.stderr]) {
    stream.setEncoding('utf8');
    stream.on('data', chunk => { output = (output + chunk).slice(-100_000); });
  }
  const client = new EngineMcpClient(session);
  try {
    const { state } = await waitForEngineReady(client, engine, session, { timeoutMs: 60000, retryMs: 180 });
    assert.equal(state.screen, 'ROOM');
    assert.equal(state.shellEnabled, false);
    assert.equal(state.shortcuts.F3, 'library');
    await visit(client, state);
  } finally {
    if (engine.exitCode === null) await client.command('quit').catch(() => {});
    client.close();
    const exit = await Promise.race([closed, delay(15000, null, { ref: false })]);
    await writeFile(join(run, tag + '-engine.log'), output);
    if (!exit || exit[0]) console.error(output.slice(-2000));
    assert.equal(exit?.[0], 0, 'Packaged process did not exit cleanly');
    assert.ok(!(await readdir(tmp)).some(name => name.startsWith('laevateinn-')), 'Unexpected runtime copies');
  }
}

function checkResearchDesk(state) {
  assert.equal(state.screen, 'DESK');
  assert.equal(state.pages, 1);
  assert.equal(state.edition, 1);
  assert.equal(state.versions, 1);
  assert.equal(state.step, 1);
  assert.equal(state.status, 'READY');
  assert.equal(state.autoResearch, false);
  for (const id of ['folder', 'auto_start', 'target_rate']) {
    assert.equal(state.controls.find(control => control.id === id)?.nativeOnly, true, id);
  }
}

async function firstVisit(client, state) {
  assert.equal(state.cards + state.papers, 0);
  await client.screenshot(join(run, 'room.png'));
  for (const id of ['more', 'resources', 'resource_refresh']) {
    assert.equal((await client.command('press', { id })).ok, true, id);
  }
  assert.equal((await client.state()).screen, 'RESOURCES');
  await client.screenshot(join(run, 'resources.png'));
  for (const [name, values] of [
    ['press', { id: 'pool' }],
    ['add_topic', { title: '棋盘上的三行', question: '每行四格，共有几格？' }],
    ['press', { id: 'start' }],
    ['save_draft', { title: 'Three rows', body: 'Three rows of four cells contain twelve cells.' }],
    ['press', { id: 'step_rules' }],
  ]) assert.equal((await client.command(name, values)).ok, true, name);
  let current = await client.state();
  for (let retry = 0; current.busy && retry < 240; retry++) {
    await delay(50);
    current = await client.state();
  }
  assert.equal(current.screen, 'REPORT');
  await client.screenshot(join(run, 'rules.png'));
  await client.command('press', { id: 'report_close' });
  current = await client.state();
  checkResearchDesk(current);
  await client.screenshot(join(run, 'desk.png'));
  const events = (await client.tool('engine_events')).structuredContent.data;
  assert.deepEqual(events.map(item => item.command),
    ['press', 'press', 'press', 'press', 'add_topic', 'press', 'save_draft', 'press', 'press']);
  const shelf = join(game, 'researches');
  const books = (await readdir(shelf)).filter(name => name.startsWith('paper-'));
  assert.equal(books.length, 1);
  const archive = join(shelf, books[0], 'editions', 'v001');
  assert.match(await readFile(join(archive, 'main.tex'), 'utf8'), /Three rows of four cells/);
  assert.equal((await readFile(join(archive, 'main.pdf'))).subarray(0, 5).toString(), '%PDF-');
  console.log(basename(source), headless ? 'headless' : 'native', 'MCP events:', events.length);
}

async function restart(client, state) {
  assert.equal(state.cards, 1);
  assert.equal(state.badge, 'X');
  assert.equal(state.papers, 1);
  assert.equal((await client.command('ui_key', { key: 'F3' })).ok, true);
  assert.equal((await client.state()).screen, 'LIBRARY');
  await client.screenshot(join(run, 'library.png'));
  assert.equal((await client.command('press', { id: 'book_0' })).ok, true);
  checkResearchDesk(await client.state());
  await client.screenshot(join(run, 'reopened.png'));
  assert.equal((await client.command('ui_key', { key: 'ALT+2' })).ok, true);
  assert.equal((await client.state()).screen, 'POOL');
  assert.equal((await client.command('press', { id: 'start' })).ok, true);
  const linked = await client.state();
  assert.equal(linked.papers, 1);
  checkResearchDesk(linked);
  const events = (await client.tool('engine_events')).structuredContent.data;
  assert.deepEqual(events.map(item => item.command), ['ui_key', 'press', 'ui_key', 'press']);
  console.log(basename(source), headless ? 'headless' : 'native', 'restart MCP events:', events.length);
}
