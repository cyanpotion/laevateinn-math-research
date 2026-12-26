import assert from 'node:assert/strict';
import { once } from 'node:events';
import { cp, mkdir, mkdtemp, readdir, readFile, rm, writeFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { parseArgs } from 'node:util';
import { EngineMcpClient, root, waitForEngineReady } from './mcp-client.mjs';
import { runtimeClassPath, spawnRuntimeJava } from './runtime-classpath.mjs';
import { sampleScreenshotColors } from './screenshot-pixels.mjs';

const { values: { headless = false, 'artifacts-dir': output } } = parseArgs({
  options: { headless: { type: 'boolean' }, 'artifacts-dir': { type: 'string' } },
});
const runtime = headless ? 'headless' : 'native';
const target = resolve(output ?? 'F:/cp-audit-tmp');
assert.match(target, /^F:\\/i, 'Use a Windows artifacts directory on F:');
const moduleName = 'laevateinn-math-research';
const classPath = runtimeClassPath(moduleName, 'engine-mcp', 'base');
await mkdir(target, { recursive: true });
const artifacts = await mkdtemp(resolve(target, 'laevateinn-' + runtime + '-'));
console.log('Artifacts ' + artifacts);
const home = resolve(artifacts, '研究室 Lævateinn');
const profile = resolve(artifacts, '玩家档案 Lævateinn');
const temp = resolve(artifacts, 'tmp');
const user = resolve(artifacts, 'user-home');
const fonts = resolve(artifacts, 'fontcache');
for (const dir of [home, profile, temp, user, fonts]) await mkdir(dir);
await cp(resolve(root, 'src', moduleName, 'math_research_public'), resolve(home, 'math_research_public'), { recursive: true });

// The stdio adapter and its JVM inherit this environment too.
const jvm = ['-Djava.io.tmpdir=' + temp, '-Duser.home=' + user, '-Dpdfbox.fontcache=' + fonts];
Object.assign(process.env, {
  TEMP: temp, TMP: temp, TMPDIR: temp, USERPROFILE: user, HOME: user, CODEX_HOME: resolve(user, '.codex'),
  JAVA_TOOL_OPTIONS: jvm.map(option => '"' + option + '"').join(' '),
});
for (const key of ['JDK_JAVA_OPTIONS', '_JAVA_OPTIONS', 'OPENAI_API_KEY', 'CODEX_API_KEY']) delete process.env[key];

const checks = [];
const screenshots = [];
const transitions = [];
const passed = message => { checks.push(message); console.log('PASS ' + message); };
const instruction = '先检查前四行的计数，再核对通式。';
const title = 'Counting seats in triangular rows';
const first = 'Row n has n seats. The first four rows contain 1 + 2 + 3 + 4 = 10 seats.';
const second = [first, '', 'Two copies fit into an n by (n + 1) rectangle. The total is n(n + 1)/2.',
  '', 'Table 1. Cumulative counts for the first fifty rows.',
  ...Array.from({ length: 50 }, (_, i) => 'Row ' + (i + 1) + '      Total seats: ' + ((i + 1) * (i + 2) / 2)),
].join('\n');

async function runEngine(tag) {
  const session = resolve(artifacts, tag + '-session.json');
  // The Windows Java launcher converts ordinary arguments through the system code page.
  const encoded = path => Buffer.from(path, 'utf8').toString('base64');
  const args = [...jvm, '-cp', classPath, 'com.xenoamess.cyan_potion.laevateinn.window.MathematicalDays',
    '--session-base64', encoded(session), '--home-base64', encoded(home), '--profile-base64', encoded(profile)];
  if (headless) args.push('--headless');
  const engine = spawnRuntimeJava(args, { cwd: root, windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'] });
  const closed = new Promise(done => engine.once('close', done));
  let client, clientClosed, log = '';
  for (const stream of [engine.stdout, engine.stderr]) {
    stream.setEncoding('utf8');
    stream.on('data', chunk => { log = (log + chunk).slice(-200_000); });
  }
  try {
    await once(engine, 'spawn');
    client = new EngineMcpClient(session);
    clientClosed = new Promise(done => client.process.once('close', done));
    const { tools, state } = await waitForEngineReady(client, engine, session, { timeoutMs: 45_000, retryMs: 180 });
    const available = tools.tools.map(tool => tool.name);
    for (const tool of ['engine_status', 'engine_commands', 'engine_command', 'engine_events', 'engine_screenshot']) {
      assert.ok(available.includes(tool), 'Missing MCP tool ' + tool);
    }
    await exercise(client, state, tag);
    await client.command('quit');
    const exit = await Promise.race([closed, delay(12_000, 'timeout', { ref: false })]);
    assert.equal(exit, 0, 'Game must exit cleanly on quit');
  } finally {
    client?.close();
    if (engine.exitCode === null && engine.signalCode === null) engine.kill();
    await Promise.all([closed, clientClosed]);
    await rm(session, { force: true });
    await writeFile(resolve(artifacts, tag + '-engine.log'), log);
  }
}

async function exercise(client, state, tag) {
  function expect(fields) {
    for (const [name, expected] of Object.entries(fields)) assert.equal(state[name], expected, tag + ' ' + name);
  }
  function control(id) {
    const item = state.controls.find(button => button.id === id);
    assert.ok(item, 'Missing ' + id + ' on ' + state.screen + ': ' + state.controls.map(c => c.id).join(', '));
    return item;
  }
  async function act(command, args, expected, action = args.id ?? args.key ?? command) {
    const before = state.revision;
    const result = await client.command(command, args).catch(error => {
      throw new Error(action + ' on ' + state.screen + ': ' + error.message, { cause: error });
    });
    assert.equal(result.ok, true, action);
    state = await client.state();
    assert.ok(state.revision > before, 'Unchanged revision after ' + action);
    expect({ shellEnabled: false, busy: false, ...expected });
    const { screen, cards, trash, papers, kind, step, status, versions, edition, page, pages } = state;
    transitions.push({ tag, action, screen, cards, trash, papers, kind, step, status, versions, edition, page, pages });
  }
  function click(id, expected) {
    const { x, y, nativeOnly } = control(id);
    assert.equal(nativeOnly, false, id + ' requires local input');
    return act('ui_click', { x, y }, expected, id);
  }
  const key = (key, expected) => act('ui_key', { key }, expected);
  const press = (id, expected) => act('press', { id }, expected);

  let previous;
  async function capture(name) {
    const file = name + '.png';
    const png = await readFile(await client.screenshot(resolve(artifacts, file)));
    const width = png.readUInt32BE(16), height = png.readUInt32BE(20);
    assert.ok(width >= 800 && height >= 500, 'Unexpected screenshot size');
    const colors = sampleScreenshotColors(png, { width: 20, height: 12 },
      Array.from({ length: 240 }, (_, i) => ({ x: i % 20 + 0.5, y: Math.floor(i / 20) + 0.5 })));
    assert.ok(new Set(colors.map(rgb => rgb.join())).size > 12, 'Empty scene ' + file);
    assert.ok(!previous?.equals(png), 'Stale frame ' + file);
    previous = png;
    screenshots.push({ file, width, height, screen: state.screen, page: state.page, edition: state.edition });
  }

  expect({ runtime, screen: 'ROOM', shellEnabled: false, busy: false });
  const catalog = (await client.tool('engine_commands')).structuredContent.data;
  const required = { ui_click: ['x', 'y'], ui_key: ['key'], press: ['id'], add_topic: ['title', 'question'],
    save_draft: ['title', 'body'], instruct: ['text'], quit: [] };
  for (const [name, fields] of Object.entries(required)) {
    const command = catalog.find(item => item.name === name);
    assert.ok(command?.inputSchema, 'Missing command ' + name);
    for (const field of fields) assert.ok(command.inputSchema.properties[field], name + '.' + field);
  }
  const reopened = { screen: 'DESK', kind: 'NOTES', status: 'READY', step: 1, papers: 1, versions: 2, edition: 2, page: 1 };
  if (tag === 'restart') {
    expect({ cards: 1, badge: 'X', papers: 1 });
    await key('ALT+3', { screen: 'LIBRARY' });
    await click('book_0', reopened);
    await key('RIGHT', { page: 2, edition: 2 });
    await capture('08-reloaded-page');
    await key('ALT+2', { screen: 'POOL', cards: 1 });
    await click('start', reopened);
    passed(runtime + ' restart restores the same card, checkpoint, paper and editions');
    return;
  }

  expect({ cards: 0, papers: 0, status: 'NONE' });
  await capture('01-room');
  await click('face', { screen: 'ROOM' });
  await capture('02-greeting');
  await click('pool', { screen: 'POOL', trash: false });
  const { x, y, nativeOnly } = control('add');
  assert.equal(nativeOnly, true);
  for (const [command, args] of [['press', { id: 'add' }], ['ui_click', { x, y }], ['ui_key', { key: 'CTRL+V' }]]) {
    await assert.rejects(client.command(command, args), /Research room action unavailable/);
    state = await client.state();
    expect({ screen: 'POOL', cards: 0, busy: false, shellEnabled: false });
  }
  passed(runtime + ' MCP discovery, face interaction and rejection of desktop-only input');

  await act('add_topic', { title: '三角形座位表', question: '第 n 排有 n 个座位，前 n 排共有多少座位？' },
    { screen: 'POOL', cards: 1, badge: 'X' });
  await capture('03-pool');
  await click('trash', { trash: false, cards: 0 });
  await press('trash_view', { trash: true, cards: 1 });
  await click('restore', { trash: true, cards: 0 });
  await key('TAB', { trash: false, cards: 1, badge: 'X' });
  await click('start', { screen: 'DESK', status: 'READY', kind: 'NOTES', step: 1, versions: 0, papers: 1 });
  await act('instruct', { text: instruction }, { step: 1 });
  await click('pause', { status: 'PAUSED' });
  await click('resume', { status: 'READY' });
  passed(runtime + ' card recovery, local paper, instruction, pause and resume');

  await act('save_draft', { title, body: first }, { versions: 1, edition: 1, page: 1, pages: 1 });
  await act('save_draft', { title, body: second }, reopened);
  assert.ok(state.pages >= 2);
  const pages = state.pages;
  await click('older', { versions: 2, edition: 1, pages: 1 });
  await assert.rejects(client.command('save_draft', { title, body: 'Stale edit' }), /Research room action unavailable/);
  state = await client.state();
  expect({ versions: 2, edition: 1 });
  await click('newer', { edition: 2, page: 1, pages });
  await capture('04-draft');
  await click('reader', { screen: 'READER', readOffset: 0 });
  await key('DOWN', {});
  assert.ok(state.readOffset > 0);
  await capture('04a-reader');
  await key('RIGHT', { screen: 'READER', page: 2, readOffset: 0 });
  await click('previous', { screen: 'READER', page: 1 });
  await key('ESCAPE', { screen: 'DESK', page: 1 });
  passed(runtime + ' enlarged PDF, scrolling, page reset and return to desk');
  await click('next', { page: 2 });
  await capture('05-next-page');
  await click('previous', { page: 1 });
  await click('library', { screen: 'LIBRARY', papers: 1 });
  await capture('06-library');
  await click('book_0', reopened);
  await click('settings', { screen: 'SETTINGS' });
  await capture('07-settings');
  for (const id of ['identity', 'login', 'usage', 'collection', 'releases']) {
    assert.ok(control(id).nativeOnly);
    await assert.rejects(client.command('press', { id }), /Research room action unavailable/);
  }
  passed(runtime + ' two editions, page turning, shelf and settings');

  const events = (await client.tool('engine_events')).structuredContent.data;
  assert.deepEqual(events.filter(event => event.command === 'save_draft').map(event => event.arguments.body),
    [first, second]);
  for (const name of ['ui_click', 'ui_key', 'press', 'add_topic', 'instruct']) {
    assert.ok(events.some(event => event.command === name && event.result.ok), 'Missing event ' + name);
  }
  assert.ok(!events.some(event => event.arguments.id === 'add' || event.arguments.key === 'CTRL+V'));
  await writeFile(resolve(artifacts, 'events.json'), JSON.stringify(events, null, 2));
  passed(runtime + ' successful commands recorded by the MCP bridge');
}

async function checkArchive() {
  const shelf = resolve(home, 'researches');
  const papers = (await readdir(shelf)).filter(name => name.startsWith('paper-'));
  assert.equal(papers.length, 1);
  const paper = resolve(shelf, papers[0]);
  const saved = JSON.parse(await readFile(resolve(paper, 'research/workflow/state.json'), 'utf8'));
  const pool = JSON.parse(await readFile(resolve(profile, 'topics/pool.json'), 'utf8'));
  assert.equal(pool.cards.length, 1);
  assert.equal(pool.cards[0].id, saved.origin.id);
  assert.equal(pool.cards[0].paperId, saved.id);
  passed(runtime + ' linked card and paper under separate Chinese, space and æ paths');
  assert.deepEqual(saved.run.history.map(event => event.action), ['INSTRUCT', 'PAUSE', 'RESUME']);
  assert.equal(saved.run.history[0].instruction.text, instruction);
  for (const [version, body] of [['v001', first], ['v002', second]]) {
    const archive = resolve(paper, 'editions', version);
    assert.ok((await readFile(resolve(archive, 'main.tex'), 'utf8')).includes(body));
    assert.equal((await readFile(resolve(archive, 'main.pdf'))).toString('ascii', 0, 5), '%PDF-');
  }
  const history = await readFile(resolve(paper, '.git/logs/HEAD'), 'utf8');
  assert.equal(history.match(/Archive draft /g)?.length, 2);
  passed(runtime + ' one local Git history with saved instructions and two archived source/PDF pairs');
}

await runEngine('studio');
await runEngine('restart');
await checkArchive();
await writeFile(resolve(artifacts, 'report.json'), JSON.stringify({ runtime, checks, screenshots, transitions }, null, 2));
