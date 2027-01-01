// Verify the packaged launcher rather than starting the checkout's Java command.
import assert from 'node:assert/strict';
import { execFileSync, spawn } from 'node:child_process';
import { once } from 'node:events';
import { mkdir, mkdtemp, readFile, readdir, realpath } from 'node:fs/promises';
import { basename, join, resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { withEngineLog } from '../../../scripts/laevateinn-engine-log.mjs';
import { EngineMcpClient, waitForEngineReady } from '../../../scripts/mcp-client.mjs';
import { sampleScreenshotColors } from '../../../scripts/screenshot-pixels.mjs';
import { checkDependencyInventory, verifiedCodex, verifySourceHan, withVerifiedRelease } from './verify-inventory.mjs';
import { verifyPaperCommand } from './verify-paper-command.mjs';

assert.equal(process.platform, 'win32');
assert.ok(process.argv[2], 'Supply the freshly packaged Windows directory.');
const source = await realpath(process.argv[2]);
const temp = await realpath(resolve(process.env.TEMP));
const workspace = await realpath(new URL('../../../', import.meta.url));
assert.match(source, /^[a-z]:\\/i, 'Supply a local Windows release directory.');
assert.ok(/^[a-z]:\\cyan_potion\\./i.test(temp) || temp.toLowerCase().startsWith(workspace.toLowerCase() + '\\'),
  'Set TEMP to a directory under the workspace or <drive>:/cyan_potion.');
const run = await mkdtemp(join(temp, 'packaged-'));
console.log('Artifacts ' + run);
const headless = process.argv.includes('--headless');
const game = join(run, headless ? 'Laevateinn' : '研究室 Lævateinn');
const profile = join(run, '玩家 Læ');
const tmp = join(run, 'tmp');
const user = join(run, 'user');
const fonts = join(run, 'fonts');
for (const name of [profile, tmp, user, fonts]) await mkdir(name);

const encoded = text => Buffer.from(text, 'utf8').toString('base64');
const env = { ...process.env, TEMP: tmp, TMP: tmp, TMPDIR: tmp, USERPROFILE: user, HOME: user,
  CODEX_HOME: join(user, '.codex'), LAEVATEINN_START: join(game, 'Laevateinn.cmd'),
  JAVA_TOOL_OPTIONS: ['java.io.tmpdir=' + tmp, 'user.home=' + user, 'pdfbox.fontcache=' + fonts]
    .map(setting => '"-D' + setting + '"').join(' ') };
for (const name of ['JAVA_HOME', 'JDK_JAVA_OPTIONS', '_JAVA_OPTIONS', 'CLASSPATH', 'OPENAI_API_KEY', 'CODEX_API_KEY']) delete env[name];
const cancellation = new AbortController();
const cancel = () => cancellation.abort();
const signals = ['SIGINT', 'SIGBREAK', 'SIGTERM'];
let running = false;
for (const signal of signals) process.on(signal, cancel);
try {
  await withVerifiedRelease(source, game, verify, {
    keepCopy: process.argv.includes('--keep-copy'), inUse: () => running, signal: cancellation.signal,
  });
} finally {
  for (const signal of signals) process.off(signal, cancel);
}

async function verify(inventory) {
  checkDependencyInventory(await readFile(join(game, 'licenses/dependencies.tsv'), 'utf8'), inventory);
  await verifySourceHan(game);
  // Check the actual launcher argument file before starting the JVM. Reject overrides and app arguments.
  const jvmArgs = (await readFile(join(game, 'app', 'classpath.args'), 'utf8')).split(/\r?\n/).map(line => line.trim());
  const systemProxies = '-Djava.net.useSystemProxies=true';
  assert.deepEqual(jvmArgs.filter(arg => /^-Djava\.net\.useSystemProxies(?:=|$)/.test(arg)), [systemProxies]);
  assert.ok(jvmArgs.indexOf(systemProxies) < jvmArgs.indexOf('-cp'), 'Expected system proxies in the packaged JVM options');
  const binary = await verifiedCodex(game);
  // Windows environment lookups ignore case. A spread copy can have only SYSTEMROOT.
  const systemRoot = process.env.SystemRoot;
  assert.ok(systemRoot, 'The Windows environment must provide SystemRoot.');
  running = true;
  let line;
  try {
    line = execFileSync(binary, ['--version'], {
      env: { SystemRoot: systemRoot, PATH: join(systemRoot, 'System32'),
        TEMP: tmp, TMP: tmp, TMPDIR: tmp, CODEX_HOME: user, USERPROFILE: user, HOME: user },
      // A cold start from a fresh copy can be much slower than a second launch.
      cwd: run, encoding: 'utf8', timeout: 90000, windowsHide: true,
    }).trim();
    running = false;
  } catch (error) {
    running = Boolean(error.pid) && error.status == null;
    throw error;
  }
  assert.match(line, /\b0\.180\.0$/);
  console.log('Bundled', line);
  await launch('first', firstVisit);
  await launch('restart', restart);
}

async function launch(tag, visit) {
  cancellation.signal.throwIfAborted();
  const session = join(run, tag + '-session.json');
  const args = ['--profile-base64', encoded(profile), '--session-base64', encoded(session)];
  if (headless) args.push('--headless');
  const engine = spawn(process.env.ComSpec, ['/d', '/v:off', '/s', '/c',
    '""%LAEVATEINN_START%" ' + args.join(' ') + '"'], {
    cwd: run, env, windowsHide: true, windowsVerbatimArguments: true, stdio: ['ignore', 'pipe', 'pipe'],
  });
  running = Boolean(engine.pid);
  const closed = once(engine, 'close').catch(error => {
    console.error(error);
    return null;
  });
  return withEngineLog(engine, join(run, tag + '-engine.log'), 100_000, async tail => {
    const client = new EngineMcpClient(session);
    try {
      // Native tests use a non-ANSI path. The launcher can copy and verify over
      // 7,000 runtime files before the JVM starts and remove them after it exits.
      const { state } = await waitForEngineReady(client, engine, session, {
        timeoutMs: headless ? 60000 : 180000, retryMs: 180,
      });
      cancellation.signal.throwIfAborted();
      assert.equal(state.runtime, headless ? 'headless' : 'native');
      assert.equal(state.screen, 'ROOM');
      assert.equal(state.shellEnabled, false);
      assert.equal(state.shortcuts.F3, 'library');
      await visit(client, state);
    } finally {
      if (engine.exitCode === null) await client.command('quit').catch(() => {});
      client.close();
      const exit = await Promise.race([closed, delay(headless ? 15000 : 45000, null, { ref: false })]);
      // The synchronous cmd → PowerShell → Java launcher must have closed, including its pipes.
      if (Number.isInteger(exit?.[0]) && !exit[1]) running = false;
      if (!exit || exit[0]) console.error(tail().slice(-2000));
      assert.equal(exit?.[0], 0, 'Packaged process did not exit cleanly');
      assert.ok(!(await readdir(tmp)).some(name => name.startsWith('laevateinn-')), 'Unexpected runtime copies');
    }
  });
}

function checkResearchDesk(state, edition = 1) {
  assert.equal(state.screen, 'DESK');
  assert.equal(state.deskConversation, true);
  assert.equal(state.deskPdf, false);
  assert.equal(state.cardSkin, 'folded');
  assert.equal(state.papers, 1);
  assert.equal(state.pages, edition);
  assert.equal(state.edition, edition);
  assert.equal(state.versions, edition);
  assert.equal(state.step, 1);
  assert.equal(state.status, 'READY');
  assert.equal(state.autoResearch, false);
  for (const id of ['desk_input', 'auto_start']) {
    assert.equal(state.controls.find(control => control.id === id)?.nativeOnly, true, id);
  }
  for (const id of ['reader', 'paper_tools', 'desk_graph', 'desk_step_0', 'desk_step_7']) {
    assert.equal(state.controls.find(control => control.id === id)?.nativeOnly, false, id);
  }
}

async function checkDeskPdf(client, edition, capture) {
  await press(client, 'reader');
  const reader = await client.state();
  assert.equal(reader.screen, 'READER');
  assert.equal(reader.deskConversation, false);
  assert.equal(reader.deskPdf, true);
  assert.equal(reader.edition, edition);
  assert.equal(reader.page, edition);
  assert.equal(reader.pages, edition);
  assert.equal(reader.autoResearch, false);
  if (edition === 0) {
    await checkRemovedControls(client, reader, ['reader_whole', 'desk_cite', 'edit', 'compile_article']);
  } else {
    await rejectDesktopAction(client, reader, 'desk_cite');
    await press(client, 'reader_whole');
    const whole = await client.state();
    assert.equal(whole.readOffset, 0);
    assert.ok(whole.readZoom > 0 && whole.readZoom <= 100);
    assert.ok(!whole.controls.some(control => control.id === 'scroll_down'));
  }
  await client.screenshot(join(run, capture + '.png'));
  await press(client, 'reader_close');
  checkResearchDesk(await client.state(), edition);
}

async function checkNewConversation(client) {
  const desk = await client.state();
  checkResearchDesk(desk, 0);
  await rejectDesktopAction(client, desk, 'auto_start');
  await rejectDesktopAction(client, desk, 'desk_input');
  await checkRemovedControls(client, desk, ['edit', 'compile_article', 'note']);
  await click(client, 'desk_step_0');
  const topic = await client.state();
  assert.equal(topic.deskStep, 0);
  assert.equal(topic.step, 1);
  await client.screenshot(join(run, 'desk-topic.png'));
  await press(client, 'desk_graph');
  assert.ok(!(await client.state()).controls.some(control => control.id.startsWith('desk_step_')));
  await press(client, 'desk_graph');
  assert.equal((await client.state()).deskStep, 0);
  assert.equal((await client.command('ui_key', { key: 'END' })).ok, true);
  assert.equal((await client.state()).deskStep, -1);
  await checkDeskPdf(client, 0, 'pdf-empty');
}

async function press(client, id) {
  assert.equal((await client.command('press', { id })).ok, true, id);
}

async function click(client, id) {
  const targets = (await client.state()).controls.filter(c => c.id === id);
  assert.deepEqual(targets.map(c => c.nativeOnly), [false], id);
  const { x, y } = targets[0];
  assert.equal((await client.command('ui_click', { x, y })).ok, true, id);
}

async function rejectDesktopAction(client, state, id) {
  const button = state.controls.find(c => c.id === id);
  assert.equal(button?.nativeOnly, true, id);
  const denied = /Research room action unavailable/;
  await assert.rejects(client.command('press', { id }), denied, id);
  await assert.rejects(client.command('ui_click', { x: button.x, y: button.y }), denied, id);
  const after = await client.state();
  assert.equal(after.screen, state.screen, id);
  assert.equal(after.quitting, false, id);
  assert.equal(after.busy, false, id);
  assert.equal(after.cards, state.cards, id);
  assert.equal(after.papers, state.papers, id);
}

async function checkRemovedControls(client, state, ids) {
  for (const id of ids) {
    assert.ok(!state.controls.some(c => c.id === id), id);
    await assert.rejects(client.command('press', { id }), /Research room action unavailable/, id);
  }
  assert.equal((await client.state()).screen, state.screen);
}

async function checkCalendar(client) {
  await press(client, 'more');
  const menu = await client.state();
  assert.equal(menu.screen, 'MORE');
  for (const id of ['post', 'calendar', 'moment', 'resources', 'guide']) {
    assert.deepEqual(menu.controls.filter(c => c.id === id).map(c => c.nativeOnly), [false], id);
  }
  await checkRemovedControls(client, menu, [
    'daily', 'prologue', 'accounts', 'usage', 'lecture', 'lecture_0', 'lecture_1', 'lecture_2', 'lecture_3', 'rest',
  ]);
  await rejectDesktopAction(client, menu, 'room_options');
  await rejectDesktopAction(client, menu, 'calendar_edit');
  await client.screenshot(join(run, 'more.png'));

  await press(client, 'calendar');
  const calendar = await client.state();
  assert.equal(calendar.screen, 'REPORT');
  assert.equal(calendar.calendarView, 'day');
  assert.equal(calendar.controls.filter(c => c.id.startsWith('calendar_cell_')).length, 42);
  await rejectDesktopAction(client, calendar, 'calendar_add');
  const grid = await readFile(await client.screenshot(join(run, 'calendar.png')));

  // Work from the displayed Monday, independent of the host clock and daylight saving time.
  const last = new Date(calendar.calendarFirst + 'T00:00:00Z');
  assert.equal(last.getUTCDay(), 1);
  last.setUTCDate(last.getUTCDate() + 41);
  const selected = last.toISOString().slice(0, 10);
  await click(client, 'calendar_cell_41');
  assert.equal((await client.state()).calendarDate, selected);
  await press(client, 'calendar_all');
  assert.equal((await client.state()).calendarView, 'all');
  await press(client, 'calendar_summary');
  assert.equal((await client.state()).calendarView, 'summary');
  const summary = await readFile(await client.screenshot(join(run, 'calendar-summary.png')));
  assert.ok(!grid.equals(summary), 'Calendar summary retained the grid');
  await press(client, 'calendar_back');
  const restored = await client.state();
  assert.equal(restored.calendarView, 'all');
  assert.equal(restored.calendarDate, selected);
  await press(client, 'calendar_today');
  assert.equal((await client.state()).calendarView, 'day');
  await press(client, 'report_close');
  assert.equal((await client.state()).screen, 'MORE');
}

async function checkSettings(client) {
  await press(client, 'settings');
  const settings = await client.state();
  assert.equal(settings.screen, 'SETTINGS');
  assert.equal(settings.controls.find(c => c.id === 'network')?.nativeOnly, false);
  const before = await readFile(await client.screenshot(join(run, 'settings.png')));

  await press(client, 'network');
  const network = await client.state();
  assert.equal(network.screen, 'NETWORK');
  assert.equal(network.busy, false);
  // Inspect the controls only. Even a rejected click must not open the editor or start a probe.
  for (const id of ['network_system', 'network_direct', 'network_manual', 'network_test']) {
    assert.deepEqual(network.controls.filter(c => c.id === id).map(c => c.nativeOnly), [true], id);
  }
  assert.equal(network.controls.find(c => c.id === 'network_back')?.nativeOnly, false);
  const view = await readFile(await client.screenshot(join(run, 'network.png')));
  assert.ok(!before.equals(view), 'Network settings retained the previous frame');
  await press(client, 'network_back');
  const restored = await client.state();
  assert.equal(restored.screen, 'SETTINGS');
  assert.equal(restored.busy, false);

  await checkRemovedControls(client, restored, [
    'legacy_preview', 'rule_library', 'rule_back', 'rule_choose', 'rule_preview', 'rule_status', 'rule_revoke', 'rule_bundled',
    'literature_watch', 'watch_back', 'watch_settings', 'watch_history', 'watch_check',
  ]);

  await press(client, 'accounts');
  const accounts = await client.state();
  assert.equal(accounts.screen, 'ACCOUNTS');
  await rejectDesktopAction(client, accounts, 'account_add');
  await press(client, 'settings');
  assert.equal((await client.state()).screen, 'SETTINGS');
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

async function checkSkinGallery(client, cards, preview, view = 'a', capture) {
  const state = await client.state();
  assert.equal(state.screen, 'CARD_SKINS');
  assert.equal(state.cardSkin, 'campus', 'Preview changed the applied skin');
  assert.equal(state.skinPreview, preview);
  assert.equal(state.cards, cards);
  assert.equal(state.badge, cards ? 'X' : undefined);
  const samples = ['a', 'b', 'c', 'd', 'f', 'x', 'back'];
  assert.equal(state.skinView, view);
  const picks = state.controls.filter(c => c.id.startsWith('skin_pick_'));
  assert.deepEqual(picks.map(c => c.id.slice('skin_pick_'.length)).sort(),
    ['campus', 'chalk', 'crystal', 'folded', 'glass', 'ink', 'orbit', 'paper', 'plan', 'print']);
  assert.equal(new Set(picks.map(c => c.x + ',' + c.y)).size, 10, 'Overlapping skin selection targets');
  for (const c of picks) {
    assert.equal(c.nativeOnly, false, c.id);
    assert.ok(c.x >= 0 && c.x < 1440 && c.y >= 0 && c.y < 900, c.id);
  }
  const views = state.controls.filter(c => c.id.startsWith('skin_view_'));
  assert.deepEqual(views.map(c => c.id).sort(), samples.map(key => 'skin_view_' + key).sort());
  assert.equal(new Set(views.map(c => c.x + ',' + c.y)).size, samples.length, 'Overlapping preview targets');
  for (const id of ['skin_apply', 'skin_cancel', ...views.map(c => c.id)]) {
    assert.equal(state.controls.find(c => c.id === id)?.nativeOnly, false, id);
  }
  if (!capture) return;

  // Sample each tile's interior. A changed title or selected button cannot stand in for the artwork.
  const png = await readFile(await client.screenshot(join(run, 'card-skins-' + capture + '.png')));
  const points = picks.flatMap(({ x, y }) => Array.from({ length: 81 }, (_, i) => ({
    x: x + (i % 9 - 4) * 21, y: y + (Math.floor(i / 9) - 4) * 25,
  })));
  const shades = sampleScreenshotColors(png, { width: 1440, height: 900 }, points)
    .map(([r, g, b]) => r + g + b);
  const tiles = picks.map(({ id }, index) => {
    const tile = shades.slice(index * 81, (index + 1) * 81);
    assert.ok(Math.max(...tile) - Math.min(...tile) > 150, 'Blank preview: ' + id + ' / ' + view);
    return tile.join(',');
  });
  assert.equal(new Set(tiles).size, 10, 'Repeated card artwork in ' + capture);
  return tiles;
}

async function checkDeck(client, count, tab = 'ALL') {
  const state = await client.state();
  assert.equal(state.screen, 'POOL');
  assert.equal(state.deckOpen, true);
  assert.equal(state.drawPoolOpen, false);
  assert.equal(state.deckTab, tab);
  assert.equal(state.deckCount, count);
  assert.equal(state.deckPage, 1);
  assert.equal(state.deckFiltered, false);
  assert.equal(state.controls.filter(c => c.id.startsWith('deck_row_')).length, count);
  assert.ok(!state.controls.some(c => c.id === 'weights' || /^draw_\d+$/.test(c.id)));
  return state;
}

async function checkDrawPage(client) {
  await checkDeck(client, 0);
  await press(client, 'deck_draw');
  const draw = await client.state();
  assert.equal(draw.screen, 'POOL');
  assert.equal(draw.drawPoolOpen, true);
  assert.equal(draw.drawPool, 'MIXED');
  assert.equal(draw.deckOpen, false);
  await checkRemovedControls(client, draw, ['weights']);
  for (const id of ['draw_1', 'draw_10', 'draw_30', 'draw_100']) {
    await rejectDesktopAction(client, draw, id);
  }
  await client.screenshot(join(run, 'draw-pool.png'));
  await press(client, 'draw_pool_back');
  const deck = await checkDeck(client, 0);
  assert.equal(deck.drawing, false);
  assert.equal(deck.revealing, false);
}

async function checkSkinCancellation(client) {
  await press(client, 'card_skins');
  await checkSkinGallery(client, 0, 'campus', 'a', 'all');
  await press(client, 'skin_pick_orbit');
  await checkSkinGallery(client, 0, 'orbit');
  await press(client, 'skin_cancel');
  const pool = await checkDeck(client, 0);
  assert.equal(pool.cardSkin, 'campus');
  assert.equal(pool.cards, 0);
  assert.equal(pool.controls.find(c => c.id === 'deck_tab_f')?.nativeOnly, false);
  assert.equal(pool.skinPreview, undefined);
  assert.equal(pool.skinView, undefined);
  await assert.rejects(readFile(join(profile, 'studio', 'card-skin.txt')), { code: 'ENOENT' });
}

async function applyFoldedSkin(client) {
  await press(client, 'card_skins');
  await checkSkinGallery(client, 1, 'campus');
  await press(client, 'skin_pick_folded');
  await checkSkinGallery(client, 1, 'folded');
  await press(client, 'skin_view_x');
  const face = await checkSkinGallery(client, 1, 'folded', 'x', 'folded-x');
  await click(client, 'skin_view_f');
  const discard = await checkSkinGallery(client, 1, 'folded', 'f', 'folded-f');
  await press(client, 'skin_view_back');
  const back = await checkSkinGallery(client, 1, 'folded', 'back', 'folded-back');
  assert.equal(new Set([...face, ...discard, ...back]).size, 30, 'Repeated artwork across X, F and back previews');
  await press(client, 'skin_apply');
  assert.equal(await readFile(join(profile, 'studio', 'card-skin.txt'), 'utf8'), 'folded');
}

async function checkEmptyDiscards(client) {
  await checkDeck(client, 1);
  await click(client, 'deck_tab_f');
  const empty = await checkDeck(client, 0, 'F');
  assert.equal(empty.trash, false);
  assert.equal(empty.cardSkin, 'folded');
  assert.equal(empty.cards, 1);
  assert.equal(empty.badge, 'X');
  for (const id of ['discard_rescue', 'start', 'card_detail']) {
    assert.ok(!empty.controls.some(c => c.id === id), id + ' available for an empty discard list');
  }
  await client.screenshot(join(run, 'discard-empty.png'));
  await click(client, 'deck_tab_pool');
  await checkDeck(client, 1, 'POOL');
  await press(client, 'deck_row_0');
  // checkManualCard verifies the original card and skin immediately after returning.
}

async function checkManualCard(client, tag, papers) {
  async function check(screen) {
    const state = await client.state();
    assert.equal(state.screen, screen);
    assert.equal(state.deckOpen, false);
    assert.equal(state.drawPoolOpen, false);
    assert.equal(state.discards, false);
    assert.equal(state.trash, false);
    assert.equal(state.badge, 'X');
    assert.equal(state.cardSkin, 'folded');
    assert.equal(state.skinPreview, undefined);
    assert.equal(state.skinView, undefined);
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
  await rejectDesktopAction(client, origin, 'target_rate');
  await openReport(client, 'step_rules');
  await client.screenshot(join(run, 'rules.png'));
  await press(client, 'report_close');
  assert.equal((await client.state()).screen, 'RESEARCH');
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
  assert.equal(state.cardSkin, 'campus');
  await client.screenshot(join(run, 'room.png'));
  await rejectDesktopAction(client, state, 'exit_game');
  await checkCalendar(client);
  await checkSettings(client);
  await press(client, 'more');
  assert.equal((await client.state()).screen, 'MORE');
  await press(client, 'resources');
  assert.equal((await client.state()).screen, 'RESOURCES');
  await press(client, 'resource_refresh');
  assert.equal((await client.state()).screen, 'RESOURCES');
  await client.screenshot(join(run, 'resources.png'));
  await press(client, 'pool');
  await checkDrawPage(client);
  await checkSkinCancellation(client);
  assert.equal((await client.command('add_topic', { title: '棋盘上的三行', question: '每行四格，共有几格？' })).ok, true);
  assert.equal((await client.state()).deckOpen, false);
  await press(client, 'deck_open');
  await applyFoldedSkin(client);
  await checkEmptyDiscards(client);
  await checkManualCard(client, 'first', 0);
  await verifyPaperCommand(client, 'press', { id: 'start' });
  await checkNewConversation(client);
  await verifyPaperCommand(client, 'save_draft', {
    title: 'Three rows', body: 'Three rows of four cells contain twelve cells.',
  });
  checkResearchDesk(await client.state());
  await client.screenshot(join(run, 'desk.png'));
  await checkDeskPdf(client, 1, 'pdf-whole');
  await press(client, 'paper_tools');
  const tools = await client.state();
  assert.equal(tools.screen, 'PAPER_TOOLS');
  await rejectDesktopAction(client, tools, 'folder');
  await press(client, 'desk');
  checkResearchDesk(await client.state());
  const pages = await checkTimeline(client);
  const events = [
    'press more', 'press calendar', 'ui_click', // last day in the grid
    'press calendar_all', 'press calendar_summary', 'press calendar_back', 'press calendar_today', 'press report_close',
    'press settings', 'press network', 'press network_back', 'press accounts', 'press settings',
    'press more', 'press resources', 'press resource_refresh', 'press pool',
    'press deck_draw', 'press draw_pool_back',
    'press card_skins', 'press skin_pick_orbit', 'press skin_cancel', 'add_topic', 'press deck_open',
    'press card_skins', 'press skin_pick_folded', 'press skin_view_x', 'ui_click', // F preview
    'press skin_view_back', 'press skin_apply', 'ui_click', 'ui_click', 'press deck_row_0', // F list to admitted card
    'press card_detail', 'press card_close', 'press start', 'ui_click', 'press desk_graph', 'press desk_graph',
    'key END', 'press reader', 'press reader_close', 'save_draft',
    'press reader', 'press reader_whole', 'press reader_close', 'press paper_tools', 'press desk',
    'press research_record', 'press step_rules', 'press report_close', 'press timeline',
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
  assert.equal(state.cardSkin, 'folded');
  assert.equal(state.skinPreview, undefined);
  assert.equal(state.skinView, undefined);
  assert.equal(state.papers, 1);
  assert.equal((await client.command('ui_key', { key: 'F3' })).ok, true);
  assert.equal((await client.state()).screen, 'LIBRARY');
  await client.screenshot(join(run, 'library.png'));
  await press(client, 'book_0');
  checkResearchDesk(await client.state());
  await client.screenshot(join(run, 'reopened.png'));
  await checkDeskPdf(client, 1, 'reopened-pdf');
  assert.equal((await client.command('ui_key', { key: 'ALT+2' })).ok, true);
  await checkDeck(client, 1);
  await press(client, 'deck_row_0');
  await checkManualCard(client, 'restart', 1);
  await press(client, 'start');
  checkResearchDesk(await client.state());
  const events = ['key F3', 'press book_0', 'press reader', 'press reader_whole', 'press reader_close',
    'key ALT+2', 'press deck_row_0', 'press card_detail', 'press card_close', 'press start'];
  await checkEvents(client, events);
  console.log(basename(source), headless ? 'headless' : 'native', 'restart MCP events:', events.length);
}
