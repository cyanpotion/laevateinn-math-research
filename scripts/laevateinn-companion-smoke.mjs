// Run after build-laevateinn.ps1. Only --native opens a window. Both modes use a fresh local profile.
import assert from 'node:assert/strict';
import { once } from 'node:events';
import { mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { parseArgs } from 'node:util';
import { EngineMcpClient, root, waitForEngineReady } from './mcp-client.mjs';
import { runtimeClassPath, spawnRuntimeJava } from './runtime-classpath.mjs';
import { sampleScreenshotColors } from './screenshot-pixels.mjs';

const { values } = parseArgs({
  options: { headless: { type: 'boolean' }, native: { type: 'boolean' }, 'artifacts-dir': { type: 'string' } },
});
assert.ok(!(values.headless && values.native), 'Choose either --headless or --native');
const runtime = values.native ? 'native' : 'headless';
const target = resolve(values['artifacts-dir'] ?? 'F:/cyan_potion/tmp/laevateinn-companion-smoke');
assert.ok(/^F:\\/i.test(target) && (/^F:\\cyan_potion\\.+/i.test(target)
  || target.toLowerCase().startsWith(root.toLowerCase() + '\\')), 'Use F:\\cyan_potion or the F: workspace');
const classPath = runtimeClassPath('laevateinn-math-research', 'engine-mcp', 'base');
await mkdir(target, { recursive: true });
const run = await mkdtemp(resolve(target, 'companion-'));
console.log('Artifacts ' + run);
const home = resolve(run, 'game'), profile = resolve(run, 'profile');
const temp = resolve(run, 'tmp'), user = resolve(run, 'user'), fonts = resolve(run, 'fontcache');
for (const dir of [home, profile, temp, user, fonts]) await mkdir(dir);
const jvm = ['-Djava.io.tmpdir=' + temp, '-Duser.home=' + user, '-Dpdfbox.fontcache=' + fonts];
if (!values.native) jvm.push('-Djava.awt.headless=true');
Object.assign(process.env, {
  TEMP: temp, TMP: temp, TMPDIR: temp, USERPROFILE: user, HOME: user, CODEX_HOME: resolve(user, '.codex'),
  JAVA_TOOL_OPTIONS: jvm.map(option => '"' + option + '"').join(' '),
});
for (const key of ['JDK_JAVA_OPTIONS', '_JAVA_OPTIONS', 'OPENAI_API_KEY', 'CODEX_API_KEY']) delete process.env[key];

const notebook = resolve(profile, 'story/notebook.json');
const output = (name, data) => writeFile(resolve(run, name), JSON.stringify(data, null, 2));
const report = {
  runtime, platform: process.platform, node: process.version, started: new Date().toISOString(),
  passed: false,
  checks: [], frames: [], runs: [],
  untested: [values.native ? 'audio' : 'native window and audio', '18:00 audible bells', 'date-specific birthday scenes', '100-paper ending'],
};
function pass(name) {
  report.checks.push(name);
  console.log('PASS ' + name);
}

// Compare adjacent local dates at the same wall-clock hour using only the two game JVMs.
// Avoid midnight if the first launch falls just before noon UTC. Native smoke keeps the host clock.
const startOffset = new Date().getUTCHours() === 11 ? -10 : -12;
function localDate(offset) {
  if (offset === undefined) return new Date().toDateString();
  return new Date(Date.now() + offset * 3_600_000).toISOString().slice(0, 10);
}

async function launch(tag, exercise, offset) {
  const session = resolve(run, tag + '-session.json');
  const encoded = path => Buffer.from(path, 'utf8').toString('base64');
  const args = ['-cp', classPath, 'com.xenoamess.cyan_potion.laevateinn.window.MathematicalDays',
    '--session-base64', encoded(session), '--home-base64', encoded(home), '--profile-base64', encoded(profile)];
  if (!values.native) args.push('--headless');
  if (offset !== undefined) args.unshift('-Duser.timezone=GMT' + (offset > 0 ? '+' : '') + offset + ':00');
  const engine = spawnRuntimeJava(args, { cwd: root, windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'] });
  const closed = new Promise(done => engine.once('close', done));
  let client, clientClosed, log = '';
  for (const stream of [engine.stdout, engine.stderr]) {
    stream.setEncoding('utf8');
    stream.on('data', chunk => { log = (log + chunk).slice(-120_000); });
  }
  try {
    await once(engine, 'spawn');
    client = new EngineMcpClient(session);
    clientClosed = new Promise(done => client.process.once('close', done));
    const { state } = await waitForEngineReady(client, engine, session, { timeoutMs: 45_000, retryMs: 180 });
    const catalog = (await client.tool('engine_commands')).structuredContent.data;
    for (const name of ['press', 'ui_click', 'ui_key', 'quit']) {
      assert.ok(catalog.some(item => item.name === name && item.inputSchema), name);
    }
    const actions = [];
    report.runs.push({ tag, actions, utcOffsetHours: offset, localDate: localDate(offset) });
    await exercise(room(client, state, tag, actions), offset);
    const history = await client.tool('engine_events');
    const events = history.structuredContent.data;
    await output(tag + '-events.json', events);
    assert.equal(events.length, actions.length, 'MCP history missing actions');
    events.forEach((event, i) => {
      assert.equal(event.sequence, i + 1);
      assert.equal(event.command, actions[i].command);
      assert.deepEqual(event.arguments, actions[i].args);
      assert.equal(event.result.ok, true);
    });
    await client.command('quit');
    assert.equal(await Promise.race([closed, delay(12_000, 'timeout', { ref: false })]), 0);
  } finally {
    client?.close();
    if (engine.exitCode === null && engine.signalCode === null) engine.kill();
    await Promise.all([closed, clientClosed]);
    await rm(session, { force: true });
    await writeFile(resolve(run, tag + '-engine.log'), log);
  }
}

function room(client, state, tag, actions) {
  function verify(screen) {
    assert.equal(state.runtime, runtime);
    assert.equal(state.screen, screen);
    assert.equal(state.busy, false);
    assert.equal(state.shellEnabled, false);
    assert.equal(state.cards, 0);
    assert.equal(state.papers, 0);
    assert.equal(state.status, 'NONE');
  }
  verify('ROOM');
  const control = id => state.controls.find(button => button.id === id);
  async function act(command, args, screen, controlId) {
    const before = state.revision;
    assert.equal((await client.command(command, args)).ok, true);
    state = await client.state();
    assert.ok(state.revision > before, command);
    verify(screen);
    actions.push({ command, args, controlId, screen, revision: state.revision, story: state.story, season: state.season });
  }
  return {
    get state() { return state; },
    visible: id => !!control(id),
    async press(id, screen, click = false) {
      const button = control(id);
      assert.ok(button && !button.nativeOnly, 'Unavailable ' + id + ' on ' + state.screen);
      if (click) await act('ui_click', { x: button.x, y: button.y }, screen, id);
      else await act('press', { id }, screen);
    },
    key: (key, screen) => act('ui_key', { key }, screen),
    async refresh() { state = await client.state(); verify('ROOM'); },
    async capture(name) {
      const file = tag + '-' + name + '.png';
      const png = await readFile(await client.screenshot(resolve(run, file)));
      const width = png.readUInt32BE(16), height = png.readUInt32BE(20);
      if (values.native) {
        // The desktop framebuffer scales the 1440×900 canvas to the window.
        assert.ok(width >= 800 && height >= 500, 'Unexpected screenshot size');
      } else {
        assert.equal(width, 1440);
        assert.equal(height, 900);
      }
      report.frames.push({ file, width, height, screen: state.screen, revision: state.revision,
        season: state.season, seasonPreview: state.seasonPreview });
      return png;
    },
  };
}

// Sample only the report text. Changing clocks, portrait reactions and page controls are outside it.
const textPoints = Array.from({ length: 180 * 44 }, (_, i) => ({ x: 80 + i % 180 * 4, y: 183 + Math.floor(i / 180) * 4 }));
function bookmarkText(png) {
  const colors = sampleScreenshotColors(png, { width: 1440, height: 900 }, textPoints);
  assert.ok(colors.some(([red]) => red < 125), 'No visible bookmark text');
  return Buffer.from(colors.flat());
}

async function touchBreak(game) {
  const start = performance.now();
  for (let i = 0; i < 3; i++) await game.press('clip', 'ROOM');
  const fourthTap = performance.now();
  await game.press('clip', 'ROOM');
  const paused = performance.now();
  assert.ok(!game.visible('clip'), 'Four quick taps did not pause the clip in ' + Math.round(paused - start) + ' ms');
  for (const id of ['face', 'greenbook', 'bookmark']) assert.ok(game.visible(id), id);
  await game.capture('local-break');
  await game.press('greenbook', 'ROOM', true);
  assert.equal(game.state.expression, 'LAUGHING');
  // The command interval bounds the actual fourth tap. Do not advance the game clock.
  if (performance.now() < fourthTap + 7_000) await delay(fourthTap + 7_000 - performance.now());
  await game.refresh();
  if (performance.now() < fourthTap + 8_000) assert.ok(!game.visible('clip'), 'Break ended early');
  while (!game.visible('clip') && performance.now() < paused + 12_000) {
    await delay(120);
    await game.refresh();
  }
  assert.ok(game.visible('clip'), 'Clip did not return');
  report.touchRecoveryMs = Math.round(performance.now() - paused);
  await game.press('clip', 'ROOM', true);
  await game.capture('touch-returned');
  pass('The clip pauses separately, leaves the notebook usable and returns on the running clock');
}

// Sample the tree through one pane, away from the clock, hover hints and dialogue.
const panePoints = Array.from({ length: 12 * 12 }, (_, i) => ({ x: 1320 + i % 12 * 4, y: 302 + Math.floor(i / 12) * 4 }));
async function restingSeasons(game) {
  const seasons = ['SPRING', 'SUMMER', 'AUTUMN', 'WINTER'];
  // An hour change can alter the lighting or even the local season. Repeat once on the new clock.
  for (let attempt = 1; attempt <= 2; attempt++) {
    const hour = new Date().getHours();
    const start = seasons.indexOf(game.state.season);
    assert.ok(start >= 0);
    const views = [];
    for (let shift = 0; shift <= seasons.length; shift++) {
      const restored = shift === seasons.length;
      if (restored) {
        await game.press('daily', 'DAILY');
        await game.key('ESCAPE', 'ROOM');
      } else if (shift > 0) await game.press('tower', 'ROOM', true);
      for (const id of ['clip', 'face', 'greenbook', 'bookmark']) assert.ok(!game.visible(id), id);
      const label = restored ? 'restored' : game.state.season.toLowerCase();
      const png = await game.capture('rest-window-' + attempt + '-' + label);
      const colors = sampleScreenshotColors(png, { width: 1440, height: 900 }, panePoints);
      views.push({ season: game.state.season, preview: game.state.seasonPreview, pane: Buffer.from(colors.flat()) });
    }
    if (hour !== new Date().getHours()) continue;
    for (const [i, view] of views.entries()) {
      assert.equal(view.season, seasons[(start + i) % seasons.length]);
      assert.equal(view.preview, i > 0 && i < seasons.length);
      if (i === seasons.length) assert.ok(view.pane.equals(views[0].pane), 'Window did not return to today');
      else assert.ok(!views.slice(0, i).some(other => view.pane.equals(other.pane)), 'Repeated window in ' + view.season);
    }
    pass('Touches stay off across four seasons during rest and the original view returns on re-entry');
    return;
  }
  assert.fail('Local hour did not stay stable for a season preview');
}

let rotation;
async function bookmarks(game, offset) {
  await game.press('daily', 'DAILY');
  await game.press('rest', 'DAILY');
  await game.key('ESCAPE', 'ROOM');
  await restingSeasons(game);
  await game.press('daily', 'DAILY');
  const pages = [];
  // Midnight changes the starting bookmark. Restart the comparison once, using the new local date.
  let day = localDate(offset);
  for (let turn = 1; pages.length < 11; turn++) {
    assert.ok(turn <= 22, 'Local date did not stay stable for a complete rotation');
    await game.press('moment', 'REPORT', true);
    pages.push(bookmarkText(await game.capture('bookmark-' + turn)));
    await game.key('ESCAPE', 'DAILY');
    const today = localDate(offset);
    if (day !== today) {
      day = today;
      pages.length = 0;
    }
  }
  for (let i = 0; i < 10; i++) {
    assert.ok(!pages.slice(0, i).some(page => page.equals(pages[i])), 'Repeated bookmark ' + (i + 1));
  }
  assert.ok(pages[0].equals(pages[10]), 'The eleventh bookmark must return to the first');
  rotation = { day, first: pages[0], second: pages[1] };
  await game.press('rest', 'DAILY');
  await game.key('ESCAPE', 'ROOM');
  assert.equal(game.state.seasonPreview, false);
  for (const id of ['clip', 'face', 'greenbook', 'bookmark']) assert.ok(game.visible(id), id);
  pass('Ten distinct bookmark stories cycle during rest and touches return when rest ends');
}

let reply;
async function firstReading(game, offset) {
  await touchBreak(game);
  await bookmarks(game, offset);
  await game.press('story', 'STORY');
  await game.press('story_chapter_1', 'STORY');
  await game.press('story_skip', 'STORY', true);
  assert.ok(!game.visible('story_chapter_3'));
  await game.press('story_chapter_2', 'STORY');
  for (let page = 0; !game.visible('story_choose_2'); page++) {
    assert.ok(page < 12 && game.visible('story_next'), 'Expected a choice in chapter two');
    await game.key('SPACE', 'STORY');
  }
  await game.press('story_choose_2', 'STORY', true);
  reply = game.state.story;
  assert.equal(reply.reply, true);
  assert.equal(reply.chapter, 2);
  await game.capture('saved-reply');
  await game.key('ESCAPE', 'STORY');
  await game.key('ESCAPE', 'ROOM');
  pass('Skipping the first chapter unlocks only the next chapter, with a resumable choice');
  if (!values.native) {
    await game.press('tower', 'ROOM', true);
    assert.equal(game.state.seasonPreview, true);
    await game.capture('leaving-preview');
  }
}

async function nextMorning(game, offset) {
  const day = localDate(offset);
  assert.equal(Date.parse(day) - Date.parse(rotation.day), 86_400_000, 'Expected consecutive local dates');
  const month = Number(day.slice(5, 7));
  const season = ['WINTER', 'SPRING', 'SUMMER', 'AUTUMN'][Math.floor(month % 12 / 3)];
  assert.equal(game.state.season, season, 'Season preview survived restart');
  await game.capture('today-window');
  await game.press('daily', 'DAILY');
  await game.press('moment', 'REPORT', true);
  const first = bookmarkText(await game.capture('today-bookmark'));
  assert.equal(localDate(offset), day);
  assert.ok(!first.equals(rotation.first), 'Yesterday’s first bookmark returned on the next date');
  // The birthday bookmark overrides the normal rotation and can adjust its two neighbors.
  if (!/-03-1[2-5]$/.test(rotation.day)) {
    assert.ok(first.equals(rotation.second), 'The new day did not start on the next bookmark');
  }
  await game.key('ESCAPE', 'DAILY');
  await game.key('ESCAPE', 'ROOM');
  pass('After a restart on the next local date the seasonal preview clears and the first bookmark changes');
}

async function replay(game, offset) {
  assert.equal(game.state.seasonPreview, false);
  if (!values.native) await nextMorning(game, offset);
  await game.press('story', 'STORY');
  const before = await readFile(notebook);
  const { read, bookmark } = JSON.parse(before);
  assert.deepEqual(read.map(({ chapter, skipped }) => [chapter, skipped]), [['clean', true]]);
  assert.deepEqual(bookmark, { page: reply.line - 1, choice: 1 });
  await game.press('story_chapter_1', 'STORY');
  assert.equal(game.state.story.line, 1);
  await game.key('ENTER', 'STORY');
  await game.press('story_skip', 'STORY');
  assert.ok((await readFile(notebook)).equals(before), 'A replay changed the saved bookmark');
  await game.press('story_chapter_2', 'STORY');
  assert.deepEqual(game.state.story, reply);
  const restored = await game.capture('restored-reply');
  assert.ok(restored.equals(await readFile(resolve(run, 'first-saved-reply.png'))), 'Restored reply differs');
  await game.key('ENTER', 'STORY');
  assert.equal(game.state.story.reply, false);
  assert.equal(game.state.story.line, reply.line + 1);
  await game.key('ESCAPE', 'STORY');
  assert.ok(!game.visible('story_chapter_3'));
  pass('A clean process restart restores the reply after replaying and skipping the earlier chapter');
}

try {
  await launch('first', firstReading, values.native ? undefined : startOffset);
  await launch('restart', replay, values.native ? undefined : startOffset + 24);
  report.passed = true;
} finally {
  await output('report.json', report);
}
