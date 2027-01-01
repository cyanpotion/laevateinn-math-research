import assert from 'node:assert/strict';
import { randomInt } from 'node:crypto';
import { once } from 'node:events';
import { cp, lstat, mkdir, readdir, readFile, rm, writeFile } from 'node:fs/promises';
import { basename, dirname, resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { parseArgs } from 'node:util';
import { isMainThread, parentPort, Worker, workerData } from 'node:worker_threads';
import { createSmokeRun, setSmokeEnvironment, smokeTarget } from './laevateinn-smoke-paths.mjs';
import { withEngineLog } from './laevateinn-engine-log.mjs';
import { EngineMcpClient, root, waitForEngineReady } from './mcp-client.mjs';
import { runtimeClassPath, spawnRuntimeJava } from './runtime-classpath.mjs';

const moduleName = 'laevateinn-math-research';
const count = 7; // Six books fit on the first shelf.
const title = 'Counting triangular rows';
const readJson = async path => JSON.parse(await readFile(path, 'utf8'));
const saveJson = (path, value) => writeFile(path, JSON.stringify(value, null, 2));
const elapsed = start => Math.round(performance.now() - start);

function shuffle() {
  const slots = Array.from({ length: count }, (_, index) => index);
  for (let i = slots.length - 1; i > 0; i--) {
    const j = randomInt(i + 1);
    [slots[i], slots[j]] = [slots[j], slots[i]];
  }
  return slots;
}

async function prepareGame(home) {
  await mkdir(home, { recursive: true });
  await cp(resolve(root, 'src', moduleName, 'math_research_public'), resolve(home, 'math_research_public'), { recursive: true });
}

// Each worker launches the game and its MCP adapter together, before starting any other client.
async function launch(directory, tag, test, { home = resolve(directory, 'game'), saves = 0 } = {}) {
  const start = performance.now();
  const profile = resolve(directory, 'profile');
  await mkdir(profile, { recursive: true });
  const jvm = await setSmokeEnvironment(directory);
  // DesktopPaths requires both the game and the private profile below the session's parent.
  // Shared writers use separate descriptors at the shared run root, never in each other's profile.
  const session = resolve(dirname(home), basename(directory) + '-' + tag + '-session.json');
  const classPath = runtimeClassPath(moduleName, 'engine-mcp', 'base', 'i18n');
  const engine = spawnRuntimeJava([...jvm, '-cp', classPath, 'com.xenoamess.cyan_potion.laevateinn.window.MathematicalDays',
    '--headless', '--session', session, '--home', home, '--profile', profile],
    { cwd: root, windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'] });
  const closed = new Promise(done => engine.once('close', done));
  return withEngineLog(engine, resolve(directory, tag + '-engine.log'), 120_000, async () => {
    let client, clientClosed;
    try {
      await once(engine, 'spawn');
      client = new EngineMcpClient(session);
      clientClosed = new Promise(done => client.process.once('close', done));
      const { state } = await waitForEngineReady(client, engine, session, { timeoutMs: 45_000, retryMs: 180 });
      assert.equal(state.runtime, 'headless');
      assert.equal(state.screen, 'ROOM');
      const commands = (await client.tool('engine_commands')).structuredContent.data;
      for (const name of ['press', 'add_topic', 'instruct', 'save_draft', 'quit']) {
        assert.ok(commands.some(command => command.name === name && command.inputSchema), name);
      }
      const ready = Date.now();
      await test(client, state);
      const events = (await client.tool('engine_events')).structuredContent.data;
      await saveJson(resolve(directory, tag + '-events.json'), events);
      assert.equal(events.filter(event => event.command === 'save_draft').length, saves);
      assert.ok(events.every(event => event.result.ok && event.arguments.id !== 'folder'));
      const finished = Date.now();
      await client.command('quit');
      assert.equal(await Promise.race([closed, delay(12_000, 'timeout', { ref: false })]), 0);
      return { pid: engine.pid, ready, finished, elapsedMs: elapsed(start), events: events.length };
    } finally {
      client?.close();
      if (engine.exitCode === null && engine.signalCode === null) engine.kill();
      await Promise.all([closed, clientClosed]);
      await rm(session, { force: true });
    }
  });
}

async function room({ name, directory }) {
  const start = performance.now();
  const home = resolve(directory, 'game');
  const profile = resolve(directory, 'profile');
  await prepareGame(home);

  const orders = [shuffle(), shuffle(), shuffle()];
  const poolFile = resolve(profile, 'topics/pool.json');
  const cards = [];
  const summary = { name, orders, sameTitleRejected: 0, rejected: 0 };
  const question = n => '每排依次增加一个座位，从一开始，前 ' + n + ' 排共有多少个座位？';
  const note = n => name + ' 组，复核前 ' + n + ' 排。';
  const body = (n, edition) => {
    const text = 'Room ' + name + ', case ' + n + ', edition ' + edition + '. Sum = ' + n * (n + 1) / 2 + '.';
    return edition === 1 ? text : [text, ...Array.from({ length: 45 }, (_, i) =>
      'Adding ' + (i + 1) + ' more rows gives ' + (n + i + 1) * (n + i + 2) / 2 + ' seats.')].join('\n');
  };

  async function exercise(client, state, restart) {
    const expect = fields => {
      for (const [key, value] of Object.entries(fields)) assert.equal(state[key], value, name + ' ' + key);
    };
    const act = async (command, args, fields = {}) => {
      const result = await client.command(command, args);
      assert.ok(result.ok);
      state = await client.state();
      expect({ shellEnabled: false, busy: false, ...fields });
    };
    const press = (id, fields) => {
      assert.equal(state.controls.find(c => c.id === id)?.nativeOnly, false, 'Unavailable ' + id + ' on ' + state.screen);
      return act('press', { id }, fields);
    };
    const conversation = { screen: 'DESK', deskConversation: true, deskPdf: false, autoResearch: false };
    const pdf = { screen: 'READER', deskConversation: false, deskPdf: true, autoResearch: false };
    const reject = async (command, args) => {
      await assert.rejects(client.command(command, args), /Research room action unavailable/);
      const { cards, papers, screen, edition, versions, status } = state;
      state = await client.state();
      expect({ cards, papers, screen, edition, versions, status, busy: false, shellEnabled: false });
      summary.rejected++;
    };
    const visible = id => state.controls.some(control => control.id === id);
    expect({ cards: restart ? count : 0, papers: restart ? count : 0 });
    if (!restart) {
      for (let i = 0; i < count; i++) {
        await press('pool', { screen: 'POOL', deckOpen: true, deckCount: i, deckTab: 'ALL' });
        const topic = { title: '三角形座位表', question: question(i + 3) };
        // Exercise identical card titles first. Keep all manuscript titles identical even
        // on builds where the pool requires distinct display labels for distinct questions.
        const expected = { screen: 'POOL', deckOpen: false, cards: i + 1, selected: 0, badge: 'X' };
        try {
          await act('add_topic', topic, expected);
        } catch (error) {
          if (!i || !/Research room action unavailable/.test(error.message)) throw error;
          state = await client.state();
          expect({ cards: i, papers: i, screen: 'POOL', deckOpen: true, deckCount: i });
          summary.sameTitleRejected++;
          summary.rejected++;
          topic.title += ' 第' + (i + 3) + '排';
          await act('add_topic', topic, expected);
        }
        await reject('add_topic', topic);
        if (i + 1 === count) {
          // Page two contains the oldest linked card. Return to the newest card before opening the last paper.
          await press('deck_open', { deckOpen: true, deckCount: count, deckPage: 1, deckPages: 2 });
          await press('deck_next', { deckPage: 2 });
          await press('deck_row_0', { ...expected, selected: count - 1 });
          assert.ok(!visible('trash'), 'Linked card offered for deletion');
          await press('deck_open', { deckOpen: true, deckPage: 2 });
          await press('deck_prev', { deckPage: 1 });
          await press('deck_row_0', expected);
          assert.ok(visible('trash'), 'Newest card already linked');
        }
        await press('start', { ...conversation, papers: i + 1, versions: 0, step: 1 });
      }
      // The shelf orders directories by ID. Bind each slot to its original question, never by title.
      cards.push(...(await readJson(poolFile)).cards.sort((a, b) => a.paperId.localeCompare(b.paperId)));
      assert.equal(cards.length, count);
      await press('paper_tools', { screen: 'PAPER_TOOLS' });
      assert.ok(state.controls.some(control => control.id === 'folder' && control.nativeOnly));
      await reject('press', { id: 'folder' });
    }
    await press('library', { screen: 'LIBRARY', papers: count });
    assert.ok(visible('book_0') && !visible('book_6'));
    await client.screenshot(resolve(directory, restart ? 'reloaded-shelf.png' : 'shelf.png'));
    await reject('press', { id: 'book_6' });

    for (const pass of restart ? [2] : [0, 1]) {
      for (const slot of orders[pass]) {
        const n = Number(cards[slot].question.match(/\d+/)[0]);
        assert.equal(cards[slot].question, question(n));
        if (state.screen !== 'LIBRARY') await press('library');
        if (!visible('book_' + slot)) await press(slot < 6 ? 'previous' : 'next');
        const paused = n % 2 === 0;
        await press('book_' + slot, { ...conversation, versions: pass, edition: pass,
          status: restart && paused ? 'PAUSED' : 'READY' });
        if (pass === 0) await act('instruct', { text: note(n) });
        if (!restart) {
          await act('save_draft', { title, body: body(n, pass + 1) },
            { edition: pass + 1, versions: pass + 1, page: 1 });
          if (pass === 0) continue;
          if (paused) {
            await press('research_record', { screen: 'RESEARCH' });
            await press('pause', { status: 'PAUSED' });
            await press('desk', { ...conversation, status: 'PAUSED' });
          }
        }
        await press('reader', { ...pdf, edition: 2, page: 1 });
        await press('next', { page: 2, edition: 2 });
        await press('previous', { page: 1 });
        await press('older', { ...pdf, edition: 1, pages: 1 });
        await press('reader_close', { ...conversation, edition: 1 });
        await reject('save_draft', { title, body: 'Discard this stale edit' });
        await press('reader', { ...pdf, edition: 1 });
        if (restart) {
          await press('newer', { ...pdf, edition: 2 });
          if (paused) {
            await press('paper_tools', { screen: 'PAPER_TOOLS' });
            await press('research_record', { screen: 'RESEARCH' });
            await press('resume', { status: 'READY' });
            await press('desk', { ...pdf, edition: 2, status: 'READY' });
          }
        }
      }
    }
    expect({ papers: count, versions: 2, edition: restart ? 2 : 1 });
    await client.screenshot(resolve(directory, restart ? 'latest.png' : 'left-on-old-edition.png'));
  }

  summary.create = await launch(directory, 'create', (client, state) => exercise(client, state, false), { saves: count * 2 });
  summary.restart = await launch(directory, 'restart', (client, state) => exercise(client, state, true));
  summary.ids = cards.map(card => card.paperId);
  const shelf = resolve(home, 'researches');
  // A persistent, empty lock serializes openings across profiles, even after a restart.
  const opening = await lstat(resolve(shelf, '.opening.lock'));
  assert.ok(opening.isFile() && opening.size === 0, 'Expected an empty, regular collection lock');
  assert.deepEqual((await readdir(shelf)).sort(), ['.opening.lock', ...summary.ids.map(id => 'paper-' + id)]);
  const after = (await readJson(poolFile)).cards;
  for (let n = 3; n < 3 + count; n++) {
    const card = cards.find(item => item.question === question(n));
    assert.deepEqual(after.find(item => item.id === card.id), card);
    const paper = resolve(shelf, 'paper-' + card.paperId);
    const checkpoint = await readJson(resolve(paper, 'research/workflow/state.json'));
    assert.equal(checkpoint.origin.id, card.id);
    assert.equal(checkpoint.run.id, card.paperId);
    assert.deepEqual(checkpoint.run.history.map(event => event.action),
      n % 2 ? ['INSTRUCT'] : ['INSTRUCT', 'PAUSE', 'RESUME']);
    assert.equal(checkpoint.run.history[0].instruction.text, note(n));
    for (const edition of [1, 2]) {
      const archive = resolve(paper, 'editions/v00' + edition);
      const source = await readFile(resolve(archive, 'main.tex'), 'utf8');
      assert.ok(source.includes(title) && source.includes(body(n, edition)));
      const pdf = await readFile(resolve(archive, 'main.pdf'));
      assert.equal(pdf.toString('ascii', 0, 5), '%PDF-');
      if (edition === 2) assert.ok(pdf.equals(await readFile(resolve(paper, 'manuscript/main.pdf'))));
    }
  }
  summary.elapsedMs = elapsed(start);
  return summary;
}

// One new test installation, two private profiles and two overlapping JVMs editing the same paper.
async function sharedCollection(directory) {
  const home = resolve(directory, 'game');
  const aDir = resolve(directory, 'A'), bDir = resolve(directory, 'B');
  await prepareGame(home);
  const drafts = [
    'A: The first three rows have one, two and three seats.',
    'A: The first three rows have 1 + 2 + 3 = 6 seats.',
    'B: The first three rows have 6 seats. Adding the fourth gives 10.',
  ];
  const summary = {};
  async function verifyDesk(client, edition) {
    const state = await client.state();
    assert.equal(state.screen, 'DESK');
    assert.equal(state.deskConversation, true);
    assert.equal(state.autoResearch, false);
    assert.equal(state.kind, 'NOTES');
    assert.equal(state.papers, 1);
    assert.equal(state.edition, edition);
    assert.equal(state.versions, edition);
    assert.equal(state.busy, false);
    assert.equal(state.shellEnabled, false);
  }
  async function reopen(client, edition) {
    await client.command('press', { id: 'library' });
    assert.equal((await client.state()).screen, 'LIBRARY');
    await client.command('press', { id: 'book_0' });
    await verifyDesk(client, edition);
  }
  async function save(client, edition) {
    await client.command('save_draft', { title, body: drafts[edition - 1] });
    await verifyDesk(client, edition);
  }

  summary.a = await launch(aDir, 'writer', async (a, state) => {
    assert.equal(state.papers, 0);
    assert.equal(state.cards, 0);
    await a.command('press', { id: 'pool' });
    assert.equal((await a.state()).deckOpen, true);
    await a.command('add_topic', { title: '共享座位表', question: '前四排分别有一至四个座位，共有多少座位？' });
    assert.equal((await a.state()).deckOpen, false);
    await a.command('press', { id: 'start' });
    await save(a, 1);
    const pool = await readJson(resolve(aDir, 'profile/topics/pool.json'));
    summary.paperId = pool.cards[0].paperId;
    const paper = resolve(home, 'researches', 'paper-' + summary.paperId);
    const snapshot = () => Promise.all(['paper.json', 'manuscript/main.tex', 'manuscript/main.pdf', '.git/logs/HEAD']
      .map(path => readFile(resolve(paper, path))));

    summary.b = await launch(bDir, 'writer', async (b, other) => {
      assert.equal(other.cards, 0, 'The two editors must have separate profiles');
      assert.equal(other.papers, 1);
      await reopen(b, 1);
      await verifyDesk(a, 1);
      await save(a, 2);
      await verifyDesk(b, 1);
      const before = await snapshot();
      await assert.rejects(b.command('save_draft', { title, body: 'B: Discard this stale edit.' }),
        /Research room action unavailable/);
      assert.deepEqual(await snapshot(), before, 'The rejected save changed the paper or Git history');
      assert.deepEqual((await readdir(resolve(paper, 'editions'))).sort(), ['v001', 'v002']);
      await b.screenshot(resolve(bDir, 'stale-rejected.png'));
      await reopen(b, 2);
      await save(b, 3);
    }, { home, saves: 1 });
    await reopen(a, 3);
  }, { home, saves: 2 });

  assert.notEqual(summary.a.pid, summary.b.pid);
  summary.restart = await launch(aDir, 'restart', async (client, state) => {
    assert.equal(state.cards, 1);
    await reopen(client, 3);
    await client.screenshot(resolve(aDir, 'reloaded-v3.png'));
    const paper = resolve(home, 'researches', 'paper-' + summary.paperId);
    const manifest = await readJson(resolve(paper, 'paper.json'));
    assert.equal(manifest.paper_id, summary.paperId);
    assert.deepEqual(manifest.versions.map(version => version.number), [1, 2, 3]);
    for (const [i, body] of drafts.entries()) {
      const archive = resolve(paper, 'editions/v00' + (i + 1));
      const source = await readFile(resolve(archive, 'main.tex'), 'utf8');
      assert.ok(source.includes(body), 'Wrong source for shared edition ' + (i + 1));
      const pdf = await readFile(resolve(archive, 'main.pdf'));
      assert.equal(pdf.toString('ascii', 0, 5), '%PDF-');
      if (i === drafts.length - 1) {
        assert.equal(await readFile(resolve(paper, 'manuscript/main.tex'), 'utf8'), source);
        assert.ok(pdf.equals(await readFile(resolve(paper, 'manuscript/main.pdf'))));
      }
    }
  }, { home });
  return summary;
}

if (isMainThread) {
  const { values } = parseArgs({ options: { 'artifacts-dir': { type: 'string' } } });
  const target = smokeTarget('laevateinn-concurrent-smoke', values['artifacts-dir']);
  const { directory: artifacts } = await createSmokeRun(target, 'laevateinn-concurrent-');
  const start = performance.now();
  const results = await Promise.allSettled(['A', 'B'].map(async name => {
    const worker = new Worker(new URL(import.meta.url), { workerData: { name, directory: resolve(artifacts, name) } });
    const [report] = await once(worker, 'message');
    return report;
  }));
  const failures = results.filter(result => result.status === 'rejected');
  if (failures.length) throw new AggregateError(failures.map(result => result.reason), 'Room failure');
  const rooms = results.map(result => result.value);
  assert.equal(new Set(rooms.flatMap(item => item.ids)).size, count * rooms.length);
  const overlap = stage => Math.min(...rooms.map(room => room[stage].finished)) - Math.max(...rooms.map(room => room[stage].ready));
  const overlapMs = overlap('create');
  assert.ok(overlapMs > 0, 'The two live workloads must overlap');
  const shared = await sharedCollection(resolve(artifacts, 'shared'));
  const report = { runtime: 'headless', papersPerRoom: count, overlapMs, restartOverlapMs: overlap('restart'),
    elapsedMs: elapsed(start), rooms, shared };
  await saveJson(resolve(artifacts, 'report.json'), report);
  if (rooms.some(room => room.sameTitleRejected)) {
    console.warn('Pool rejected same-title cards with distinct questions. Added row numbers to those card labels.');
  }
  console.log('PASS', JSON.stringify(report));
} else {
  parentPort.postMessage(await room(workerData));
}
