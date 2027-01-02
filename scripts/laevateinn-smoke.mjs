import assert from 'node:assert/strict';
import { once } from 'node:events';
import { cp, mkdir, readdir, readFile, rm, writeFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { parseArgs } from 'node:util';
import { gzipSync } from 'node:zlib';
import { createSmokeRun, smokeTarget } from './laevateinn-smoke-paths.mjs';
import { withEngineLog } from './laevateinn-engine-log.mjs';
import { EngineMcpClient, root, waitForEngineReady } from './mcp-client.mjs';
import { runtimeClassPath, spawnRuntimeJava } from './runtime-classpath.mjs';
import { sampleScreenshotColors } from './screenshot-pixels.mjs';

const { values: { headless = false, language = 'en', 'artifacts-dir': output, 'execution-only': executionOnly = false } } = parseArgs({
  options: { headless: { type: 'boolean' }, language: { type: 'string' }, 'artifacts-dir': { type: 'string' }, 'execution-only': { type: 'boolean' } },
});
assert.ok(['en', 'zh-CN'].includes(language), 'Choose --language en or --language zh-CN');
const runtime = headless ? 'headless' : 'native';
const target = smokeTarget('laevateinn-smoke', output);
const moduleName = 'laevateinn-math-research';
const classPath = runtimeClassPath(moduleName, 'engine-mcp', 'base', 'i18n');
const { directory: artifacts, jvm } = await createSmokeRun(target, 'laevateinn-' + runtime + '-');
const home = resolve(artifacts, '研究室 Lævateinn');
const profile = resolve(artifacts, '玩家档案 Lævateinn');
const apps = resolve(artifacts, 'apps');
for (const dir of [home, profile, apps]) await mkdir(dir);
await cp(resolve(root, 'src', moduleName, 'math_research_public'), resolve(home, 'math_research_public'), { recursive: true });

// Keep automatic library discovery away from the player's installed itch.io books and client.
jvm.push('-Dlaevateinn.reading.apps=' + apps);
if (!executionOnly) {
  const shelf = resolve(apps, 'synthetic');
  const receipt = resolve(shelf, '.itch', 'receipt.json.gz');
  await mkdir(resolve(shelf, '.itch'), { recursive: true });
  const files = [];
  for (let volume = 1; volume <= 7; volume++) {
    for (const [suffix, text] of [['en', 'A short sentence.\n'.repeat(120)], ['zh-CN', '一段文字。\n'.repeat(60)]]) {
      const file = 'Synthetic-private-' + volume + '-' + suffix + '.txt';
      files.push(file);
      await writeFile(resolve(shelf, file), text);
    }
  }
  await writeFile(receipt, gzipSync(JSON.stringify({
    game: { id: 1, classification: 'book', user: { username: 'synthetic-reader' } },
    upload: { id: 2, type: 'book' }, files,
  })));
}

const checks = [];
const screenshots = [];
const transitions = [];
const passed = message => { checks.push(message); console.log('PASS ' + message); };
const sample = language === 'en'
  ? { title: 'Seats in a triangle', question: 'Row n has n seats. How many seats are in the first n rows?' }
  : { title: '三角形座位表', question: '第 n 排有 n 个座位，前 n 排共有多少座位？' };
const instruction = language === 'en' ? 'Check the first four rows, then verify the formula.' : '先检查前四行的计数，再核对通式。';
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
  return withEngineLog(engine, resolve(artifacts, tag + '-engine.log'), 200_000, async () => {
    let client, clientClosed;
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
    }
  });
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
    for (let retry = 0; (state.busy || state.bookshelf?.busy) && retry < 200; retry++) {
      await delay(25);
      state = await client.state();
    }
    assert.ok(state.revision > before, 'Unchanged revision after ' + action);
    assert.ok(!state.bookshelf?.busy, 'Bookshelf is still busy after ' + action);
    expect({ shellEnabled: false, busy: false, ...expected });
    const { screen, cards, trash, papers, kind, step, status, versions, edition, page, pages } = state;
    const { deskConversation, deskPdf, deskStep, autoResearch } = state;
    const { chatTurns, chatContext, chatSessions, chatHistory, chatAutoSearch, chatSearching } = state;
    const { badge, cardSkin, skinPreview, skinView } = state;
    const { deckOpen, deckTab, deckCount, deckFiltered, drawPoolOpen, drawPool } = state;
    const { bookshelf } = state;
    if (bookshelf?.active) assert.doesNotMatch(JSON.stringify(state), /Synthetic[- ]private|synthetic-reader/i);
    transitions.push({ tag, command, action, screen, cards, trash, papers, kind, step, status, versions, edition, page, pages, bookshelf,
      deskConversation, deskPdf, deskStep, autoResearch,
      deckOpen, deckTab, deckCount, deckFiltered, drawPoolOpen, drawPool,
      chatTurns, chatContext, chatSessions, chatHistory, chatAutoSearch, chatSearching, badge, cardSkin, skinPreview, skinView });
  }
  function click(id, expected) {
    const { x, y, nativeOnly } = control(id);
    assert.equal(nativeOnly, false, id + ' requires local input');
    return act('ui_click', { x, y }, expected, id);
  }
  const key = (key, expected) => act('ui_key', { key }, expected);
  const press = (id, expected) => act('press', { id }, expected);
  const visible = id => state.controls.some(item => item.id === id);
  async function rejectDesktopActions(...ids) {
    const { screen, cards, papers, versions, edition } = state;
    for (const id of ids) {
      assert.equal(control(id).nativeOnly, true, id);
      await assert.rejects(client.command('press', { id }), /Research room action unavailable/);
      state = await client.state();
      expect({ screen, cards, papers, versions, edition, busy: false, shellEnabled: false });
    }
  }
  async function rejectDesktopPressAndClick(...ids) {
    const { screen, cards, papers, edition, versions, page, status } = state;
    const unchanged = { screen, cards, papers, edition, versions, page, status,
      quitting: false, busy: false, shellEnabled: false };
    await rejectDesktopActions(...ids);
    expect(unchanged);
    for (const id of ids) {
      const { x, y } = control(id);
      await assert.rejects(client.command('ui_click', { x, y }), /Research room action unavailable/);
      state = await client.state();
      expect(unchanged);
    }
  }
  const hiddenExecution = ['execution_back', 'account_test_responses', 'account_test_codex',
    ...['chat', 'draw', 'research', 'test', 'all'].flatMap(row => ['execution_' + row + '_direct', 'execution_' + row + '_codex'])];
  async function checkExecutionSettings() {
    expect({ screen: 'SETTINGS', drawing: false, autoResearch: false });
    await rejectDesktopPressAndClick('verify_codex', 'capabilities', 'execution_settings');
    for (const id of hiddenExecution) {
      assert.ok(!visible(id), 'Unexpected channel selector ' + id);
      await assert.rejects(client.command('press', { id }), /Research room action unavailable/);
    }
    state = await client.state();
    expect({ screen: 'SETTINGS', busy: false, drawing: false, autoResearch: false });
    assert.equal(control('verify_codex').nativeOnly, true);
    for (const file of ['modes.tsv', 'debug-modes.tsv']) {
      await assert.rejects(readFile(resolve(profile, 'execution', file)), { code: 'ENOENT' });
    }
    passed(runtime + ' tool and channel settings require desktop input and preserve the default channel');
  }
  const watchDesktop = ['watch_settings', 'watch_history', 'watch_check'];
  const hiddenRules = ['rule_library', 'rule_back', 'rule_choose', 'rule_preview', 'rule_status', 'rule_revoke', 'rule_bundled'];
  async function checkLiteratureWatch(origin) {
    expect({ screen: origin });
    await click('literature_watch', { screen: 'LITERATURE_WATCH' });
    await capture('literature-watch-' + origin.toLowerCase());
    await rejectDesktopPressAndClick(...watchDesktop);
    await press('watch_back', { screen: origin });
    passed(runtime + ' literature watch returns to ' + origin + ' with private actions restricted to desktop');
  }
  let previous;
  async function capture(name, masked = false) {
    const file = name + '.png';
    const png = await readFile(await client.screenshot(resolve(artifacts, file)));
    const width = png.readUInt32BE(16), height = png.readUInt32BE(20);
    assert.ok(width >= 800 && height >= 500, 'Unexpected screenshot size');
    const colors = sampleScreenshotColors(png, { width: 20, height: 12 },
      Array.from({ length: 240 }, (_, i) => ({ x: i % 20 + 0.5, y: Math.floor(i / 20) + 0.5 })));
    if (masked) {
      for (const rgb of colors) assert.deepEqual(rgb, [21, 63, 56], 'Expected privacy mask in ' + file);
    } else {
      assert.ok(new Set(colors.map(rgb => rgb.join())).size > 12, 'Empty scene ' + file);
      assert.ok(!previous?.equals(png), 'Stale frame ' + file);
    }
    previous = png;
    screenshots.push({ file, width, height, screen: state.screen, page: state.page, edition: state.edition, masked });
    return png;
  }
  async function captureResearchRecord(name) {
    expect({ screen: 'RESEARCH', kind: 'NOTES', status: 'READY', autoResearch: false, drawing: false });
    const png = await capture(name);
    // Sample the channel row below the edition and above the title, separated from neighboring controls.
    const points = Array.from({ length: 142 * 20 }, (_, i) =>
      ({ x: 256.5 + i % 142, y: 149.5 + Math.floor(i / 142) }));
    const colors = sampleScreenshotColors(png, { width: 1440, height: 900 }, points);
    for (const [start, end] of [[0, 67], [88, 142]]) {
      const ink = colors.filter(([r, g, b], i) => i % 142 >= start && i % 142 < end && r < 160 && g < 175 && b < 150);
      assert.ok(ink.length > 12, 'Missing paper channel label or value on ' + name);
    }
  }

  async function checkBookshelf() {
    const paper = { screen: 'LIBRARY', papers: state.papers, versions: state.versions, edition: state.edition, page: state.page };
    function shelf(fields) {
      expect(paper);
      for (const [field, value] of Object.entries({ active: true, ...fields })) {
        assert.equal(state.bookshelf[field], value, 'bookshelf.' + field);
      }
    }
    const firstPages = language === 'en' ? 5 : 3;
    const secondPages = language === 'en' ? 3 : 5;
    await click('bookshelf_open', paper);
    shelf({ tab: 'NOTES', count: 0, reading: false });
    if (tag === 'studio') {
      await capture('06a-bookshelf');
      await rejectDesktopPressAndClick('bookshelf_import', 'bookshelf_folder', 'bookshelf_search',
        'bookshelf_refresh', 'bookshelf_store', ...['bookshelf_connect', 'bookshelf_remember'].filter(visible));
      await key('TAB', paper);
      shelf({ tab: 'ITCH', count: 7, listPages: 2 });
      await click('bookshelf_local', paper);
      await click('bookshelf_next', paper);
      shelf({ tab: 'LOCAL', listPage: 2, editions: 2 });
      assert.ok(!visible('bookshelf_row_1'));
      await click('bookshelf_prev', paper);
      await click('bookshelf_row_1', paper);
      await press('bookshelf_favorite', paper);
      await click('bookshelf_favorites', paper);
      shelf({ count: 1, favorite: true });
      await click('bookshelf_open_0', paper);
      shelf({ reading: true, page: 1, pages: firstPages });
      const mask = await capture('06b-bookshelf-private', true);
      await key('RIGHT', paper);
      await key('DOWN', paper);
      shelf({ page: 2, offset: 40 });
      await click('bookshelf_zoom_in', paper);
      shelf({ zoom: 90 });
      await click('bookshelf_whole', paper);
      shelf({ offset: 0 });
      assert.ok(!visible('bookshelf_down'));
      await click('bookshelf_fit', paper);
      shelf({ zoom: 100 });
      await press('bookshelf_edition_next', paper);
      shelf({ page: 1, pages: secondPages });
      await key('END', paper);
      shelf({ page: secondPages });
      await key('ESCAPE', paper);
      const listMask = await capture('06c-bookshelf-private', true);
      assert.ok(mask.equals(listMask), 'Private book list must use the same privacy mask');
      passed(runtime + ' private reading, list paging, favorites, two editions and masked screenshots');
    } else {
      await press('bookshelf_recent', paper);
      shelf({ favorite: true, count: 1, editions: 2 });
      await press('bookshelf_read', paper);
      shelf({ reading: true, page: secondPages, pages: secondPages });
      await press('bookshelf_edition_prev', paper);
      shelf({ page: 2, pages: firstPages });
      await click('bookshelf_close', paper);
      passed(runtime + ' favorite and independent reading positions restored after restart');
    }
    await click('bookshelf_papers', paper);
    shelf({ active: false });
    control('book_0');
  }

  expect({ runtime, screen: 'ROOM', shellEnabled: false, busy: false });
  const catalog = (await client.tool('engine_commands')).structuredContent.data;
  const required = { ui_click: ['x', 'y'], ui_key: ['key'], press: ['id'], add_topic: ['title', 'question'],
    filter_topics: ['conditions'], save_draft: ['title', 'body'], instruct: ['text'], quit: [] };
  for (const [name, fields] of Object.entries(required)) {
    const command = catalog.find(item => item.name === name);
    assert.ok(command?.inputSchema, 'Missing command ' + name);
    for (const field of fields) assert.ok(command.inputSchema.properties[field], name + '.' + field);
    if (name === 'press' || name === 'ui_key') {
      assert.ok(command.description.includes('state.deskConversation'), 'Missing research desk guidance for ' + name);
      assert.ok(command.description.includes('CHAT'), 'Missing offline chat guidance for ' + name);
      assert.ok(command.description.includes('CARD_SKINS'), 'Missing skin gallery guidance for ' + name);
      assert.deepEqual(Object.keys(command.inputSchema.properties), fields);
      assert.equal(command.inputSchema.additionalProperties, false);
    }
    if (name === 'press') {
      for (const term of ['desk_step_0', 'desk_version_', 'reader_whole', 'desk_send', 'queue_start']) {
        assert.ok(command.description.includes(term), 'Missing desk control ' + term);
      }
      for (const id of ['bookshelf_open', 'bookshelf_read', 'literature_watch', 'watch_back',
        'capabilities', 'execution_settings', 'chat_threads', 'realtime']) {
        assert.ok(command.description.includes(id), 'Missing MCP guidance for ' + id);
      }
      assert.ok(command.inputSchema.properties.id.description.includes('bookshelf_open'));
      assert.doesNotMatch(command.description, /\brule_\w+/i, 'Hidden rule library advertised by MCP');
    }
  }
  const conversation = { screen: 'DESK', deskConversation: true, deskPdf: false, autoResearch: false };
  const pdf = { screen: 'READER', deskConversation: false, deskPdf: true, autoResearch: false };
  async function checkManuscriptTools() {
    await click('paper_tools', { screen: 'PAPER_TOOLS' });
    await click('manuscript', { screen: 'DESK', deskConversation: false, deskPdf: false });
    await rejectDesktopPressAndClick('codex', 'discuss', 'edit', 'compile_article', 'target_rate');
    await click('manuscript_back', conversation);
  }
  const reopened = { ...conversation, kind: 'NOTES', status: 'READY', step: 1, papers: 1, versions: 2, edition: 2, page: 1 };
  const deck = { screen: 'POOL', deckOpen: true, drawPoolOpen: false, deckTab: 'ALL', deckPage: 1 };
  const single = { screen: 'POOL', deckOpen: false, drawPoolOpen: false, badge: 'X', cards: 1, selected: 0 };
  if (tag === 'studio') {
    await click('settings', { screen: 'SETTINGS' });
    if (state.language === 'en') await press('language', { language: 'zh-CN' });
    expect({ language: 'zh-CN' });
    await capture('language-zh-CN');
    await click('language', { language: 'en', screen: 'SETTINGS' });
    await capture('language-en');
    await press('language', { language: 'zh-CN' });
    if (language === 'en') await press('language', { language: 'en' });
    await click('room', { screen: 'ROOM', language });
    await assert.rejects(client.command('press', { id: 'language' }), /Research room action unavailable/);
    passed(runtime + ' live language changes from Settings');
  } else if (tag === 'restart') {
    expect({ language });
    passed(runtime + ' language persisted across restart');
  }
  // Narrow offline acceptance path. A handwritten topic never requests a draw or a model response.
  if (executionOnly) {
    const desk = { ...reopened, versions: 1, edition: 1, drawing: false, autoResearch: false };
    if (tag === 'studio') {
      await click('pool', { ...deck, deckCount: 0, cards: 0, papers: 0 });
      await act('add_topic', { title, question: 'How many seats are there in the first n rows?' },
        single);
      await click('start', { screen: 'DESK', status: 'READY', kind: 'NOTES', versions: 0, papers: 1 });
      await act('save_draft', { title, body: first }, desk);
      await click('settings', { screen: 'SETTINGS' });
      await capture('execution-settings');
      await checkExecutionSettings();
      await click('desk', desk);
    } else {
      await click('library', { screen: 'LIBRARY', papers: 1 });
      await click('book_0', desk);
    }
    await capture(tag + '-desk');
    expect(conversation);
    await rejectDesktopPressAndClick('desk_input', 'auto_start');
    await checkManuscriptTools();
    await click('reader', { ...pdf, page: 1 });
    await rejectDesktopPressAndClick('desk_cite');
    await key('ESCAPE', desk);
    await click('research_record', { ...desk, screen: 'RESEARCH', deskConversation: false });
    await captureResearchRecord(tag + '-research-record');
    await rejectDesktopPressAndClick('auto_start');
    await key('ESCAPE', desk);
    const events = (await client.tool('engine_events')).structuredContent.data;
    assert.deepEqual(events.map(e => e.command), transitions.filter(t => t.tag === tag).map(t => t.command));
    await writeFile(resolve(artifacts, tag + '-events.json'), JSON.stringify(events, null, 2));
    passed(runtime + ' ' + tag + ' shows the paper channel and rejects remote research authorization');
    return;
  }
  if (tag === 'restart') {
    expect({ cards: 1, badge: 'X', papers: 1, cardSkin: 'ink' });
    await key('ALT+3', { screen: 'LIBRARY' });
    await checkBookshelf();
    await click('book_0', reopened);
    await click('reader', { ...pdf, page: 1 });
    await key('RIGHT', { page: 2, edition: 2 });
    await capture('08-reloaded-page');
    await click('reader_close', { ...conversation, page: 2 });
    await key('ALT+2', { ...deck, deckCount: 1, cards: 1, badge: 'X', cardSkin: 'ink' });
    await click('deck_tab_pool', { ...deck, deckTab: 'POOL', deckCount: 1 });
    await click('deck_row_0', { ...single, papers: 1, cardSkin: 'ink' });
    await capture('08a-reloaded-card');
    await press('deck_open', { deckOpen: true, deckCount: 1 });
    await press('card_skins', { screen: 'CARD_SKINS', cardSkin: 'ink', skinPreview: 'ink', skinView: 'a' });
    await click('skin_cancel', { screen: 'POOL', deckOpen: true, cards: 1, badge: 'X', papers: 1, cardSkin: 'ink' });
    await click('queue_open', { poolQueueOpen: true, poolQueueSize: 1, poolQueueActive: false });
    await capture('09-queue-reopened');
    await click('queue_paper_0', reopened);
    passed(runtime + ' restart restores the same skin, card, checkpoint, paper and editions');
    return;
  }

  expect({ cards: 0, papers: 0, status: 'NONE' });
  await capture('01-room');
  const emptyRoom = { screen: 'ROOM', cards: 0, papers: 0, status: 'NONE', autoResearch: false, quitting: false };
  await rejectDesktopPressAndClick('exit_game');
  expect(emptyRoom);
  passed(runtime + ' desktop-only exit leaves the room open');
  const chat = { ...emptyRoom, screen: 'CHAT', chatTurns: 0, chatContext: 0, chatHistory: false,
    chatAutoSearch: true, chatSearching: false, chatTemporary: false, chatQueued: 0, chatRunning: 0, chatCurrentRunning: false };
  const initialChat = { ...chat, chatSessions: 0 };
  assert.equal(control('chat').nativeOnly, false);
  await press('chat', initialChat);
  await capture('01-chat');
  await click('chat_input', initialChat);
  await key('DOWN', initialChat);
  await key('UP', initialChat);
  await rejectDesktopActions('chat_login');
  await rejectDesktopPressAndClick('chat_search', 'chat_temporary', 'chat_threads', 'realtime');
  for (const key of ['ENTER', 'CTRL+V']) {
    await assert.rejects(client.command('ui_key', { key }), /Research room action unavailable/);
  }
  for (const id of ['chat_send', 'chat_copy_0']) {
    if (visible(id)) assert.equal(control(id).nativeOnly, true, id);
    await assert.rejects(client.command('press', { id }), /Research room action unavailable/);
  }
  state = await client.state();
  expect({ ...initialChat, busy: false, shellEnabled: false });
  await press('chat_new', initialChat);
  await press('chat_history', { ...initialChat, chatHistory: true });
  assert.deepEqual(Object.keys(state).filter(name => name.startsWith('chat')).sort(),
    ['chatAutoSearch', 'chatContext', 'chatCurrentRunning', 'chatHistory', 'chatQueued', 'chatRunning', 'chatSearching', 'chatSessions', 'chatTemporary', 'chatTurns']);
  await capture('01-chat-history');
  assert.equal(visible('chat_delete'), false);
  await assert.rejects(client.command('press', { id: 'chat_delete' }), /Research room action unavailable/);
  await key('ESCAPE', initialChat);
  await key('ESCAPE', emptyRoom);
  await press('chat', initialChat);
  await press('chat_close', emptyRoom);
  passed(runtime + ' offline chat, no empty history entries, desktop-only login and local storage preference');

  const season = state.season;
  const seasons = ['SPRING', 'SUMMER', 'AUTUMN', 'WINTER'];
  const start = seasons.indexOf(season);
  assert.ok(start >= 0 && !state.seasonPreview);
  for (let shift = 1; shift <= seasons.length; shift++) {
    const next = seasons[(start + shift) % seasons.length];
    await click('tower', { screen: 'ROOM', season: next, seasonPreview: shift < seasons.length,
      papers: 0, cards: 0, status: 'NONE' });
    await capture('01-window-' + next.toLowerCase());
  }
  await click('tower', { screen: 'ROOM', seasonPreview: true });
  passed(runtime + ' clock tower cycles all four seasons and restores the original window');
  const story = { screen: 'STORY', cards: 0, papers: 0 };
  await click('story', story);
  assert.equal(state.story.view, 'INDEX');
  assert.equal(visible('story_chapter_2'), false);
  await capture('01-story-index');
  await click('story_chapter_1', story);
  await key('SPACE', story);
  await key('ENTER', story);
  await click('story_next', story);
  await capture('01-story-choice');
  await click('story_choose_1', story);
  assert.equal(state.story.reply, true);
  await key('ESCAPE', story);
  await click('story_chapter_1', story);
  assert.equal(state.story.reply, true);
  await key('ESCAPE', story);
  await key('ESCAPE', { screen: 'ROOM', cards: 0, papers: 0 });
  expect({ screen: 'ROOM', season, seasonPreview: false });
  passed(runtime + ' story unlock, choice and bookmark without research side effects');

  await click('career', { screen: 'CAREER' });
  await click('career_refresh', { screen: 'CAREER' });
  await capture('00-achievements');
  await click('room', { screen: 'ROOM' });
  await click('more', { screen: 'MORE' });
  await capture('01a-more');
  await click('guide', { screen: 'GUIDE' });
  await capture('01b-guide');
  await rejectDesktopActions('keymap');
  assert.equal(state.shortcuts.F2, 'pool');
  assert.equal(state.shortcuts['ALT+2'], 'pool');
  await key('F2', { ...deck, deckCount: 0, deckFiltered: false });
  await click('deck_tab_f', { ...deck, deckTab: 'F', deckCount: 0 });
  assert.ok(!visible('deck_row_0'), 'Empty discard group has a selectable row');
  await click('deck_tab_all', { ...deck, deckCount: 0 });
  const draws = ['draw_1', 'draw_10', 'draw_30', 'draw_100'];
  assert.ok(!draws.some(visible) && !visible('weights'), 'Draw controls outside the draw page');
  await capture('01b-deck');
  await click('deck_draw', { screen: 'POOL', drawPoolOpen: true, drawPool: 'MIXED', deckOpen: false });
  await capture('01b-draw');
  await key('RIGHT', { drawPoolOpen: true, drawPool: 'ALGEBRA', drawing: false });
  await key('LEFT', { drawPoolOpen: true, drawPool: 'MIXED', drawing: false });
  await rejectDesktopPressAndClick(...draws);
  assert.ok(!visible('weights'), 'Retired draw weights control');
  await assert.rejects(client.command('press', { id: 'weights' }), /Research room action unavailable/);
  state = await client.state();
  expect({ screen: 'POOL', drawPoolOpen: true, drawPool: 'MIXED', drawing: false, revealing: false, cards: 0, busy: false });
  await click('draw_pool_back', { ...deck, cards: 0, revealing: false });
  await click('reveal_replay', { ...deck, cards: 0, revealing: false });
  passed(runtime + ' 1, 10, 30 and 100 draws require desktop consent and leave no offline reveal');
  const skins = ['campus', 'orbit', 'paper', 'print', 'ink', 'glass', 'folded', 'plan', 'crystal', 'chalk'];
  const views = ['a', 'b', 'c', 'd', 'f', 'x', 'back'];
  const gallery = { screen: 'CARD_SKINS', cardSkin: 'campus', cards: 0, papers: 0, status: 'NONE' };
  await click('card_skins', { ...gallery, skinPreview: 'campus', skinView: 'a' });
  assert.deepEqual(state.controls.filter(c => !c.nativeOnly).map(c => c.id).sort(),
    [...skins.map(name => 'skin_pick_' + name), ...views.map(name => 'skin_view_' + name), 'skin_apply', 'skin_cancel'].sort());
  for (const skinPreview of skins) {
    await click('skin_pick_' + skinPreview, { ...gallery, skinPreview, skinView: 'a' });
  }
  await capture('01b-skin-faces');
  for (const skinView of views) {
    await press('skin_view_' + skinView, { ...gallery, skinPreview: 'chalk', skinView });
    if (skinView === 'f') await capture('01b-skin-f');
  }
  await capture('01b-skin-backs');
  await key('ESCAPE', { ...deck, cardSkin: 'campus', cards: 0, papers: 0 });
  assert.ok(!('skinPreview' in state) && !('skinView' in state));
  await press('card_skins', { ...gallery, skinPreview: 'campus', skinView: 'a' });
  await key('LEFT', { ...gallery, skinPreview: 'chalk' });
  await key('UP', { ...gallery, skinPreview: 'ink' });
  await key('TAB', { ...gallery, skinPreview: 'ink', skinView: 'b' });
  await key('ENTER', { ...deck, cardSkin: 'ink', cards: 0, papers: 0 });
  passed(runtime + ' ten card skins, seven sample views, cancellation and keyboard selection without creating cards');
  await key('F1', { screen: 'ROOM' });
  await click('more', { screen: 'MORE' });
  await click('resources', { screen: 'RESOURCES' });
  await click('resource_refresh', { screen: 'RESOURCES' });
  await rejectDesktopActions('budget_history', 'budget_settings', 'schedule');
  await capture('01c-resources');
  await click('room', { screen: 'ROOM' });
  await click('settings', { screen: 'SETTINGS' });
  await click('accounts', { screen: 'ACCOUNTS' });
  await capture('01d-accounts');
  await rejectDesktopPressAndClick('account_add');
  await click('room', { screen: 'ROOM' });
  passed(runtime + ' guide, resource refresh and desktop-only account controls');

  await click('more', { screen: 'MORE' });
  const daily = { screen: 'MORE', cards: 0, papers: 0, status: 'NONE' };
  expect(daily);
  for (const id of ['daily', 'prologue', 'accounts', 'usage']) {
    assert.ok(!visible(id), 'Removed from MORE: ' + id);
  }
  await capture('01h-daily');
  await rejectDesktopActions('room_options', 'voice_options', 'calendar_edit');
  await click('post', { screen: 'POST' });
  await capture('01i-post');
  await key('ESCAPE', daily);
  for (const id of ['calendar', 'moment']) {
    await click(id, { screen: 'REPORT' });
    await capture('01j-' + id);
    if (id === 'moment') {
      for (const action of ['moment_left', 'moment_again', 'moment_right', 'moment_next']) {
        await click(action, { screen: 'REPORT', papers: 0, status: 'NONE' });
        if (action === 'moment_left') await capture('01j-bookmark-reply');
      }
      assert.ok(visible('moment_left') && visible('moment_right'));
    }
    await key('ESCAPE', daily);
  }
  passed(runtime + ' mailbox, calendar, bookmark story and desktop-only room settings');

  for (const id of ['lecture', 'lecture_0', 'lecture_1', 'lecture_2', 'lecture_3', 'rest']) {
    assert.ok(!visible(id), 'Retired window control ' + id);
  }
  await key('ESCAPE', { screen: 'ROOM', cards: 0, papers: 0, status: 'NONE' });
  passed(runtime + ' daily controls and return to the empty room');

  for (const id of ['clip', 'bookmark', 'greenbook']) {
    await click(id, { screen: 'ROOM', cards: 0, papers: 0 });
    if (id === 'greenbook') assert.equal(state.expression, 'LAUGHING');
    await capture('02-' + id);
  }
  await click('face', { screen: 'ROOM' });
  assert.equal(state.expression, 'PUZZLED');
  await capture('02-greeting');
  await click('pool', { ...deck, trash: false, deckCount: 0 });
  await rejectDesktopActions('chat');
  const { x, y, nativeOnly } = control('add');
  assert.equal(nativeOnly, true);
  for (const [command, args] of [['press', { id: 'add' }], ['ui_click', { x, y }], ['ui_key', { key: 'CTRL+V' }]]) {
    await assert.rejects(client.command(command, args), /Research room action unavailable/);
    state = await client.state();
    expect({ ...deck, cards: 0, busy: false, shellEnabled: false });
  }
  passed(runtime + ' MCP discovery, four room interactions and rejection of desktop-only input');

  const handwritten = { ...single, cardSkin: 'ink' };
  await act('add_topic', sample,
    { ...handwritten, trash: false });
  await capture('03-pool');
  await click('deck_open', { ...deck, deckCount: 1, deckFiltered: false });
  await act('filter_topics', { conditions: '评级=A' },
    { ...deck, deckCount: 0, deckFiltered: true, cards: 1, poolFiltered: false });
  assert.ok(!visible('deck_row_0'));
  await click('deck_clear', { ...deck, deckCount: 1, deckFiltered: false });
  await click('deck_row_0', { ...handwritten, trash: false });
  await act('filter_topics', { conditions: '评级=A' },
    { screen: 'POOL', cards: 0, poolTotal: 1, poolFiltered: true });
  await capture('03b-filter-empty');
  await act('filter_topics', { conditions: '关键词=' + (language === 'en' ? 'seats' : '座位') + '\n来源=手录\n复评=否' },
    { screen: 'POOL', cards: 1, poolTotal: 1, poolFiltered: true, badge: 'X' });
  await capture('03c-filter');
  await click('clear_topic_filter', { screen: 'POOL', cards: 1, poolFiltered: false, selected: 0 });
  passed(runtime + ' filter by grade, source, review and keyword without changing local cards');
  await click('card_detail', { ...handwritten, screen: 'CARD' });
  await capture('03a-card');
  await click('card_close', { screen: 'POOL', cards: 1, selected: 0 });
  await click('queue_add', { poolQueueSize: 1, poolQueueActive: false, papers: 0 });
  await click('trash', { trash: false, cards: 0, badge: undefined, cardSkin: 'ink', poolQueueSize: 0 });
  await press('deck_open', { ...deck, deckCount: 1 });
  await click('deck_tab_trash', { ...deck, deckTab: 'TRASH', deckCount: 1 });
  await click('deck_row_0', { ...handwritten, trash: true });
  assert.ok(!draws.some(visible), 'Draw controls in trash');
  await capture('03d-trash');
  await click('restore', { trash: true, cards: 0, badge: undefined, cardSkin: 'ink' });
  await key('TAB', { ...handwritten, trash: false, poolQueueSize: 0 });
  await capture('03d-restored-card');
  passed(runtime + ' handwritten X card keeps the applied skin in trash and after restoration');
  await click('queue_open', { poolQueueOpen: true, poolQueueSize: 0 });
  await click('queue_add_all', { poolQueueOpen: true, poolQueueSize: 1, poolQueueActive: false, papers: 0 });
  await capture('03d-queue');
  for (const id of ['queue_edit', 'queue_start']) {
    await assert.rejects(client.command('press', { id }), /Research room action unavailable/);
  }
  await key('ESCAPE', { screen: 'POOL', poolQueueOpen: false, poolQueueSize: 1, papers: 0 });
  passed(runtime + ' local queue excludes discarded cards and blocks remote batch start');
  await click('start', { ...conversation, status: 'READY', kind: 'NOTES', step: 1, deskStep: -1, versions: 0, papers: 1 });
  await rejectDesktopPressAndClick('desk_input', 'auto_start');
  for (const id of ['edit', 'compile_article', 'discuss', 'codex', 'note']) assert.ok(!visible(id), id);
  await click('desk_step_0', { deskStep: 0, step: 1 });
  await capture('03e-topic-evidence');
  await click('desk_graph', { deskStep: 0 });
  assert.ok(!visible('desk_step_0'));
  await click('desk_graph', { deskStep: 0 });
  await key('END', { deskStep: -1, step: 1 });
  await click('reader', { ...pdf, edition: 0, pages: 0, page: 0 });
  await capture('03f-no-pdf');
  await click('reader_close', conversation);
  passed(runtime + ' remote start opens a local paper, node browsing leaves the research step unchanged and the PDF starts empty');
  await act('instruct', { text: instruction }, { step: 1 });
  assert.ok(!JSON.stringify(state).includes(instruction), 'Research text exposed by status');
  await click('research_record', { screen: 'RESEARCH' });
  await click('pause', { status: 'PAUSED' });
  await click('desk', { ...conversation, status: 'PAUSED' });
  await rejectDesktopPressAndClick('desk_resume');
  await click('research_record', { screen: 'RESEARCH' });
  await click('resume', { status: 'READY' });
  await click('desk', { ...conversation, status: 'READY' });
  passed(runtime + ' card recovery, local paper, instruction, pause and resume');

  await act('save_draft', { title, body: first }, { versions: 1, edition: 1, page: 1, pages: 1 });
  await act('save_draft', { title, body: second }, reopened);
  assert.ok(state.pages >= 2);
  const pages = state.pages;
  await click('paper_tools', { screen: 'PAPER_TOOLS' });
  await click('diff', { screen: 'DIFF', versions: 2, edition: 2 });
  await capture('03b-diff');
  if (visible('diff_next')) {
    await click('diff_next', { screen: 'DIFF' });
    await click('diff_prev', { screen: 'DIFF' });
  }
  await click('diff_close', reopened);
  passed(runtime + ' full topic card and read-only comparison of adjacent drafts');
  await click('reader', { ...pdf, edition: 2 });
  await click('older', { ...pdf, versions: 2, edition: 1, pages: 1 });
  await click('reader_close', { ...conversation, edition: 1 });
  assert.equal(visible('note'), false);
  await assert.rejects(client.command('save_draft', { title, body: 'Stale edit' }), /Research room action unavailable/);
  await assert.rejects(client.command('instruct', { text: 'Stale instruction' }), /Research room action unavailable/);
  state = await client.state();
  expect({ versions: 2, edition: 1 });
  await click('reader', { ...pdf, edition: 1 });
  await click('newer', { ...pdf, edition: 2, page: 1, pages });
  await capture('04-draft');
  await rejectDesktopPressAndClick('desk_cite');
  await click('reader_close', reopened);
  await checkManuscriptTools();
  await click('paper_tools', { screen: 'PAPER_TOOLS' });
  await capture('04b-tools');
  await checkLiteratureWatch('PAPER_TOOLS');
  await rejectDesktopActions('folder', 'tools_scan', 'export_zip', 'rebuild_zip', 'verify_zip');
  for (const id of ['preflight', 'citations', 'check_library']) {
    await click(id, { screen: 'REPORT' });
    await capture('04c-' + id);
    await click('report_close', { screen: 'PAPER_TOOLS' });
  }
  await click('desk', reopened);
  passed(runtime + ' achievements and read-only paper checks');

  await click('research_record', { screen: 'RESEARCH', versions: 2, edition: 2 });
  await captureResearchRecord('04d-research-record');
  await rejectDesktopActions('auto_start');
  for (const id of ['timeline', 'step_rules', 'proof_status', 'submissions']) {
    await click(id, { screen: 'REPORT' });
    await capture('04e-' + id);
    await key('ESCAPE', { screen: 'RESEARCH', versions: 2, edition: 2 });
  }

  const assistantPages = [
    ['prior', 'claims', 'venues', 'auditdesk'],
    ['refdesk', 'leandesk', 'texdesk', 'lessonsdesk'],
    ['preprints', 'letters', 'ideas', 'meetings'],
    ['crosspaper', 'bibdesk', 'sources', 'revisiondesk'],
  ];
  function expectAssistantPage(page) {
    const visibleHelpers = state.controls.map(item => item.id).filter(id => id.startsWith('helper_'));
    assert.deepEqual(visibleHelpers.sort(), assistantPages[page].map(id => 'helper_' + id).sort(),
      'Unexpected helpers on page ' + (page + 1));
  }
  await click('assistants', { screen: 'ASSISTANTS' });
  await click('excerpt_index', { screen: 'REPORT' });
  await key('ESCAPE', { screen: 'ASSISTANTS', versions: 2, edition: 2 });
  for (const [page, helpers] of assistantPages.entries()) {
    if (page > 0) await click('help_next', { screen: 'ASSISTANTS' });
    expectAssistantPage(page);
    await capture('04f-assistants-' + (page + 1));
    for (const id of helpers) {
      await click('helper_' + id, { screen: 'REPORT' });
      if (id === 'bibdesk') {
        await capture('04f-bibliography');
        await rejectDesktopActions('zotero_search');
      }
      if (id === 'preprints') {
        await capture('04f-preprints');
        await rejectDesktopActions('zenodo_credentials', 'zenodo_publish', 'preprint_edit');
      }
      await key('ESCAPE', { screen: 'ASSISTANTS', versions: 2, edition: 2 });
      expectAssistantPage(page);
      await rejectDesktopActions('edit_' + id);
    }
  }
  for (let page = assistantPages.length - 2; page >= 0; page--) {
    await click('help_prev', { screen: 'ASSISTANTS' });
    expectAssistantPage(page);
  }
  await key('ESCAPE', { screen: 'RESEARCH', versions: 2, edition: 2 });
  passed(runtime + ' all 16 assistant reports, page restoration and desktop-only edits');

  await rejectDesktopActions('prepare_submission', 'record_submission', 'help_submit', 'preprint_open', 'target_rate');
  await key('ESCAPE', reopened);
  passed(runtime + ' research reports, desktop-only submission controls and return to the same draft');

  await click('reader', { ...pdf, readOffset: 0 });
  await click('reader_whole', { ...pdf, readOffset: 0 });
  assert.ok(state.readZoom < 100 && !visible('scroll_down'));
  await click('reader_fit', { ...pdf, readZoom: 100 });
  await key('DOWN', {});
  assert.ok(state.readOffset > 0);
  await capture('04a-reader');
  await key('RIGHT', { screen: 'READER', page: 2, readOffset: 0 });
  await key('ESCAPE', { ...conversation, page: 2 });
  await click('reader', { ...pdf, page: 2, readZoom: 100 });
  passed(runtime + ' whole page, fit width, scrolling and restored PDF position');
  await click('previous', { ...pdf, page: 1 });
  await click('next', { ...pdf, page: 2 });
  await capture('05-next-page');
  await click('previous', { page: 1 });
  await click('reader_close', reopened);
  await click('library', { screen: 'LIBRARY', papers: 1 });
  await capture('06-library');
  for (const id of ['check_library', 'legacy_import']) assert.ok(!visible(id), 'Retired shelf control ' + id);
  await rejectDesktopPressAndClick('import');
  await checkBookshelf();
  await click('book_0', reopened);
  await click('settings', { screen: 'SETTINGS' });
  await capture('07-settings');
  await checkExecutionSettings();
  for (const id of ['login', 'logout', 'releases', 'legacy_preview', ...hiddenRules]) {
    assert.ok(!visible(id), 'Obsolete shortcut on SETTINGS: ' + id);
    await assert.rejects(client.command('press', { id }), /Research room action unavailable/);
  }
  state = await client.state();
  expect({ screen: 'SETTINGS', busy: false, shellEnabled: false, papers: 1, versions: 2 });
  await rejectDesktopActions('proof_settings', 'identity', 'usage', 'collection', 'lean', 'verify_codex', 'schedule', 'copy_collection');
  await checkLiteratureWatch('SETTINGS');
  await click('accounts', { screen: 'ACCOUNTS', papers: 1, versions: 2 });
  await click('settings', { screen: 'SETTINGS', papers: 1, versions: 2 });
  passed(runtime + ' two editions, page turning, shelf and settings');

  const history = await client.tool('engine_events');
  const events = history.structuredContent.data;
  assert.equal(history._meta?.['com.xenoamess.cyan-potion/firstRetainedEvent'], undefined, 'MCP history was truncated');
  assert.equal(events.length, transitions.filter(item => item.tag === tag).length, 'Missing or unexpected MCP events');
  events.forEach((event, index) => assert.equal(event.sequence, index + 1, 'Gap in MCP history'));
  assert.deepEqual(events.filter(event => event.command === 'save_draft').map(event => event.arguments.body),
    [first, second]);
  for (const name of ['ui_click', 'ui_key', 'press', 'add_topic', 'instruct']) {
    assert.ok(events.some(event => event.command === name && event.result.ok), 'Missing event ' + name);
  }
  assert.ok(!events.some(event => event.arguments.id === 'add' || event.arguments.key === 'CTRL+V'));
  const rejected = [...watchDesktop, ...hiddenRules, 'exit_game', 'account_add', 'account_usage', 'login', 'logout',
    'usage', 'verify_codex', 'capabilities', 'execution_settings', 'chat_threads', 'realtime', 'weights', ...hiddenExecution];
  assert.ok(!events.some(event => rejected.includes(event.arguments.id)), 'Rejected desktop action recorded');
  await writeFile(resolve(artifacts, 'events.json'), JSON.stringify(events, null, 2));
  passed(runtime + ' successful commands recorded by the MCP bridge');
}

async function checkArchive(tag) {
  const shelf = resolve(home, 'researches');
  const papers = (await readdir(shelf)).filter(name => name.startsWith('paper-'));
  assert.equal(papers.length, 1);
  const paper = resolve(shelf, papers[0]);
  const saved = JSON.parse(await readFile(resolve(paper, 'research/workflow/state.json'), 'utf8'));
  const pool = JSON.parse(await readFile(resolve(profile, 'topics/pool.json'), 'utf8'));
  assert.equal(pool.cards.length, 1);
  assert.equal(pool.cards[0].id, saved.origin.id);
  assert.equal(pool.cards[0].paperId, saved.id);
  assert.equal(saved.harness, 'CODEX', 'New papers should keep the default Codex channel');
  passed(runtime + ' ' + tag + ' paper has the default Codex channel');
  passed(runtime + ' linked card and paper under separate Chinese, space and æ paths');
  if (executionOnly) return;
  assert.equal(pool.cards[0].title, sample.title);
  assert.equal(pool.cards[0].question, sample.question);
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
if (executionOnly) await checkArchive('studio');
await runEngine('restart');
await checkArchive('restart');
await writeFile(resolve(artifacts, 'report.json'), JSON.stringify({ runtime, language, checks, screenshots, transitions }, null, 2));
