// Verify the packaged launcher rather than starting the checkout's Java command.
import assert from 'node:assert/strict';
import { execFileSync, spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import { once } from 'node:events';
import { copyFile, mkdir, mkdtemp, readFile, readdir, realpath, writeFile } from 'node:fs/promises';
import { basename, dirname, join, resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { EngineMcpClient, waitForEngineReady } from '../../../scripts/mcp-client.mjs';
import { sampleScreenshotColors } from '../../../scripts/screenshot-pixels.mjs';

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
    assert.equal(state.runtime, headless ? 'headless' : 'native');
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
  assert.equal(state.papers, 1);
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

async function press(client, id) {
  assert.equal((await client.command('press', { id })).ok, true, id);
}

async function checkEvents(client, expected) {
  const history = await client.tool('engine_events');
  assert.equal(history._meta?.['com.xenoamess.cyan-potion/firstRetainedEvent'], undefined);
  const events = history.structuredContent.data;
  assert.deepEqual(events.map((event, index) => {
    assert.equal(event.sequence, index + 1);
    assert.equal(event.result.ok, true);
    if (event.command === 'press') return 'press ' + event.arguments.id;
    if (event.command === 'ui_key') return 'key ' + event.arguments.key;
    return event.command;
  }), expected);
}

async function checkManualCard(client, tag, papers) {
  async function check(screen) {
    const state = await client.state();
    assert.equal(state.screen, screen);
    assert.equal(state.badge, 'X');
    assert.equal(state.cards, 1);
    assert.equal(state.selected, 0);
    assert.equal(state.papers, papers);
    for (const id of ['start', screen === 'POOL' ? 'card_detail' : 'card_close']) {
      assert.equal(state.controls.find(control => control.id === id)?.nativeOnly, false, id);
    }
    // A linked card returns to the same paper and can no longer be discarded.
    if (screen === 'POOL') assert.equal(state.controls.some(c => c.id === 'trash'), papers === 0);
  }
  async function capture(view, centerY) {
    const path = join(run, tag + '-' + view + '.png');
    const png = await readFile(await client.screenshot(path));
    // Sample the central emblem at logical coordinates, independent of window size and palette.
    const points = Array.from({ length: 25 * 25 }, (_, i) => ({
      x: 193 + (i % 25 - 12) * 3, y: centerY + (Math.floor(i / 25) - 12) * 3,
    }));
    const brightness = sampleScreenshotColors(png, { width: 1440, height: 900 }, points)
      .map(([r, g, b]) => r + g + b);
    assert.ok(Math.max(...brightness) - Math.min(...brightness) > 150, 'Blank card emblem in ' + path);
    return png;
  }

  await check('POOL');
  const pool = await capture('pool', 448);
  await press(client, 'card_detail');
  await check('CARD');
  const detail = await capture('card', 349);
  assert.ok(!pool.equals(detail), 'Card detail retained the previous frame');
  await press(client, 'card_close');
  await check('POOL');
}

async function openReport(client, id) {
  await press(client, id);
  let current = await client.state();
  for (let retry = 0; current.busy && retry < 240; retry++) {
    await delay(50);
    current = await client.state();
  }
  assert.equal(current.busy, false, id);
  assert.equal(current.screen, 'REPORT', id);
  return current;
}

async function checkTimeline(client) {
  await press(client, 'research_record');
  const origin = await client.state();
  assert.equal(origin.screen, 'RESEARCH');
  let report = await openReport(client, 'timeline');
  let pages = 1;
  // state.page belongs to the PDF. Report pagination is exposed through controls.
  assert.ok(!report.controls.some(c => c.id === 'report_prev'));
  while (report.controls.some(c => c.id === 'report_next')) {
    assert.ok(pages < 32, 'Research timeline did not reach its last page');
    await press(client, 'report_next');
    pages++;
    report = await client.state();
    assert.equal(report.screen, 'REPORT');
    assert.ok(report.controls.some(c => c.id === 'report_prev'));
  }
  await client.screenshot(join(run, 'timeline-last.png'));
  await press(client, 'report_close');
  const restored = await client.state();
  for (const field of ['screen', 'papers', 'edition', 'versions', 'step', 'status', 'autoResearch']) {
    assert.equal(restored[field], origin[field], 'After closing timeline: ' + field);
  }
  await press(client, 'desk');
  checkResearchDesk(await client.state());
  return pages;
}

async function firstVisit(client, state) {
  assert.equal(state.cards + state.papers, 0);
  await client.screenshot(join(run, 'room.png'));
  for (const id of ['more', 'resources', 'resource_refresh']) await press(client, id);
  assert.equal((await client.state()).screen, 'RESOURCES');
  await client.screenshot(join(run, 'resources.png'));
  await press(client, 'pool');
  assert.equal((await client.command('add_topic', { title: '棋盘上的三行', question: '每行四格，共有几格？' })).ok, true);
  await checkManualCard(client, 'first', 0);
  await press(client, 'start');
  assert.equal((await client.command('save_draft', {
    title: 'Three rows', body: 'Three rows of four cells contain twelve cells.',
  })).ok, true);
  await openReport(client, 'step_rules');
  await client.screenshot(join(run, 'rules.png'));
  await press(client, 'report_close');
  checkResearchDesk(await client.state());
  await client.screenshot(join(run, 'desk.png'));
  const pages = await checkTimeline(client);
  const events = [
    'press more', 'press resources', 'press resource_refresh', 'press pool', 'add_topic',
    'press card_detail', 'press card_close', 'press start', 'save_draft', 'press step_rules',
    'press report_close', 'press research_record', 'press timeline',
    ...Array(pages - 1).fill('press report_next'), 'press report_close', 'press desk',
  ];
  await checkEvents(client, events);
  const shelf = join(game, 'researches');
  const books = (await readdir(shelf)).filter(name => name.startsWith('paper-'));
  assert.equal(books.length, 1);
  const archive = join(shelf, books[0], 'editions', 'v001');
  assert.match(await readFile(join(archive, 'main.tex'), 'utf8'), /Three rows of four cells/);
  assert.equal((await readFile(join(archive, 'main.pdf'))).subarray(0, 5).toString(), '%PDF-');
  console.log(basename(source), headless ? 'headless' : 'native', 'MCP events:', events.length, 'timeline pages:', pages);
}

async function restart(client, state) {
  assert.equal(state.cards, 1);
  assert.equal(state.badge, 'X');
  assert.equal(state.papers, 1);
  assert.equal((await client.command('ui_key', { key: 'F3' })).ok, true);
  assert.equal((await client.state()).screen, 'LIBRARY');
  await client.screenshot(join(run, 'library.png'));
  await press(client, 'book_0');
  checkResearchDesk(await client.state());
  await client.screenshot(join(run, 'reopened.png'));
  assert.equal((await client.command('ui_key', { key: 'ALT+2' })).ok, true);
  await checkManualCard(client, 'restart', 1);
  await press(client, 'start');
  checkResearchDesk(await client.state());
  const events = ['key F3', 'press book_0', 'key ALT+2', 'press card_detail', 'press card_close', 'press start'];
  await checkEvents(client, events);
  console.log(basename(source), headless ? 'headless' : 'native', 'restart MCP events:', events.length);
}
