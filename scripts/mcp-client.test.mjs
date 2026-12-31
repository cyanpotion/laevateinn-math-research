import assert from 'node:assert/strict';
import { spawn, spawnSync } from 'node:child_process';
import { once } from 'node:events';
import { copyFile, mkdir, mkdtemp, open, readFile, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { pathToFileURL } from 'node:url';

const timeout = { timeout: 10000 };
const cliTimeout = { timeout: 60_000 };
const cliProcessTimeout = 15_000;
const echo = [
  "import { createInterface } from 'node:readline';",
  "createInterface({ input: process.stdin }).on('line', line => {",
  "  const { id } = JSON.parse(line);",
  "  const reply = JSON.stringify({ jsonrpc: '2.0', id, result: { ok: true } }) + '\\n';",
].join('\n');

async function writeFixtureScripts(directory, launcher) {
  const scripts = join(directory, 'scripts');
  await mkdir(scripts);
  for (const name of ['mcp-client.mjs', 'runtime-classpath.mjs']) {
    await copyFile(new URL(name, import.meta.url), join(scripts, name));
  }
  await writeFile(join(scripts, 'mcp-engine.mjs'), launcher);
  return scripts;
}

async function startFixture(t, launcher) {
  const directory = await mkdtemp(join(tmpdir(), 'cyan-mcp-stdio-'));
  let client;
  let closed;
  t.after(async () => {
    if (client) {
      client.close();
      client.process.stdout.resume();
      if (client.process.exitCode === null && client.process.signalCode === null) client.process.kill();
      await closed;
    }
    await rm(directory, { recursive: true, force: true });
  });
  const scripts = await writeFixtureScripts(directory, launcher);
  const { EngineMcpClient } = await import(pathToFileURL(join(scripts, 'mcp-client.mjs')).href);
  client = new EngineMcpClient();
  closed = once(client.process, 'close');
  return { client, closed, directory };
}

test('saves relative screenshots under the directory at invocation', timeout, async t => {
  const png = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a9noAAAAASUVORK5CYII=';
  const launcher = `
    import { createInterface } from 'node:readline';
    createInterface({ input: process.stdin }).on('line', line => {
      const { id } = JSON.parse(line);
      const content = [{ type: 'image', mimeType: 'image/png', data: '${png}' }];
      console.log(JSON.stringify({ jsonrpc: '2.0', id, result: { content } }));
    });`;
  const { client, directory } = await startFixture(t, launcher);
  const original = process.cwd();
  const before = join(directory, 'before');
  const after = join(directory, 'after');
  await Promise.all([mkdir(before), mkdir(after)]);
  const name = join('nested', 'capture.png');
  try {
    process.chdir(before);
    const taking = client.screenshot(name);
    process.chdir(after);
    assert.equal(await taking, name);
    assert.deepEqual(await readFile(join(before, name)), Buffer.from(png, 'base64'));
    await assert.rejects(readFile(join(after, name)), { code: 'ENOENT' });
  } finally {
    process.chdir(original);
  }
});

// Windows can retry each of the twelve replacements while the readers hold the file open.
test('publishes a complete screenshot when readers share the destination', { timeout: 30_000 }, async t => {
  const oldImage = Buffer.alloc(256 * 1024, 1);
  const newImage = Buffer.alloc(256 * 1024, 2);
  const launcher = `
    import { createInterface } from 'node:readline';
    createInterface({ input: process.stdin }).on('line', line => {
      const { id } = JSON.parse(line);
      const content = [{ type: 'image', mimeType: 'image/png', data: '${newImage.toString('base64')}' }];
      console.log(JSON.stringify({ jsonrpc: '2.0', id, result: { content } }));
    });`;
  const { client, directory } = await startFixture(t, launcher);
  const destination = join(directory, 'capture.png');
  await writeFile(destination, oldImage);
  let writing = true;
  const readers = Promise.all([0, 1, 2].map(async () => {
    do {
      const current = await readFile(destination);
      assert.ok(current.equals(oldImage) || current.equals(newImage), 'Screenshot was partially published');
    } while (writing);
  }));
  try {
    for (let take = 0; take < 12; take++) {
      try {
        assert.equal(await client.screenshot(destination), destination);
      } catch (error) {
        if (process.platform !== 'win32' || !['EACCES', 'EBUSY', 'EPERM'].includes(error.code)) throw error;
      }
    }
    const existing = await open(destination, 'r');
    try {
      const first = await client.screenshotToDirectory(directory);
      const second = await client.screenshotToDirectory(directory);
      assert.notEqual(first, second);
      assert.deepEqual(await readFile(first), newImage);
      assert.deepEqual(await readFile(second), newImage);
    } finally {
      await existing.close();
    }
  } finally {
    writing = false;
    await readers;
  }
  assert.equal(await client.screenshot(destination), destination);
  assert.deepEqual(await readFile(destination), newImage);
});

test('delivers a buffered response before reporting process exit', timeout, async t => {
  const { client, closed } = await startFixture(t, echo + "\n  process.stdout.write(reply, () => process.exit(0));\n});");
  const exited = once(client.process, 'exit');
  client.process.stdout.pause();
  const result = client.request('tools/list').then(value => ({ value }), error => ({ error }));
  try {
    const [exitCode] = await exited;
    assert.equal(exitCode, 0);
  } finally {
    client.process.stdout.resume();
  }
  assert.deepEqual(await result, { value: { ok: true } });
  await closed;
  await assert.rejects(client.request('tools/list'), /MCP process exited \(0\)/);
  assert.equal(client.pending.size, 0);
});

test('requires a newline before accepting a reply when the adapter exits', timeout, async t => {
  const launcher = `
    import { createInterface } from 'node:readline';
    const replies = [];
    createInterface({ input: process.stdin }).on('line', line => {
      const { id, method } = JSON.parse(line);
      const data = { ok: true };
      const result = method === 'tools/call' ? { content: [], structuredContent: { data } } : data;
      replies.push(JSON.stringify({ jsonrpc: '2.0', id, result }));
      if (replies.length === 2) process.stdout.write(replies.join('\\n'), () => process.exit(7));
    });`;
  const { client, closed } = await startFixture(t, launcher);
  const first = client.request('tools/list');
  let terminal;
  const interrupted = assert.rejects(client.command('step', { frames: 1 }), error => {
    terminal = error.cause;
    assert.match(error.message, /Command outcome is unknown/);
    assert.match(terminal.message, /MCP stdout ended before the response newline/);
    return true;
  });
  assert.deepEqual(await first, { ok: true });
  await interrupted;
  await closed;
  await assert.rejects(client.request('tools/list'), error => error === terminal);
  assert.equal(client.pending.size, 0);
});

test('handles split UTF-8 and CRLF followed by another reply in the same chunk', timeout, async t => {
  const text = '棋道𠮷';
  const launcher = `
    import { createInterface } from 'node:readline';
    const text = ${JSON.stringify(text)};
    const reply = (id, result) => JSON.stringify({ jsonrpc: '2.0', id, result });
    const input = createInterface({ input: process.stdin });
    input.once('line', first => input.once('line', second => {
      const frame = Buffer.from(reply(JSON.parse(first).id, { text }) + '\\r');
      const split = frame.indexOf(Buffer.from('𠮷')) + 1;
      process.stdout.write(frame.subarray(0, split));
      input.once('line', () => {
        process.stdout.write(frame.subarray(split));
        input.once('line', () => process.stdout.write('\\n' + reply(JSON.parse(second).id, { ok: true }) + '\\n'));
      });
    }));`;
  const { client } = await startFixture(t, launcher);
  const firstChunk = once(client.process.stdout, 'data');
  const first = client.request('tools/list');
  const second = client.request('ping');
  const [prefix] = await firstChunk;
  assert.equal(prefix.at(-1), Buffer.from('𠮷')[0]);

  const secondChunk = once(client.process.stdout, 'data');
  client.write('write suffix\n');
  const [suffix] = await secondChunk;
  assert.equal(suffix.at(-1), 0x0d);
  assert.equal(client.pending.size, 2);

  client.write('write newline and next reply\n');
  assert.deepEqual(await Promise.all([first, second]), [{ text }, { ok: true }]);
});

test('explicit close releases pending calls and is idempotent', timeout, async t => {
  const { client } = await startFixture(t, 'process.stdin.resume();');
  const pending = assert.rejects(client.request('tools/list'), /MCP client closed/);
  client.close();
  client.close();
  assert.equal(client.pending.size, 0);
  await pending;
  await assert.rejects(client.request('tools/list'), /MCP client closed/);
});

test('preserves UTF-8 diagnostics across stderr pipe chunks', timeout, async t => {
  const diagnostic = '启动失败𠮷';
  const launcher = [
    "import { createInterface } from 'node:readline';",
    `const diagnostic = Buffer.from(${JSON.stringify(diagnostic)}, 'utf8');`,
    'const input = createInterface({ input: process.stdin });',
    "input.once('line', () => {",
    '  process.stderr.write(diagnostic.subarray(0, 1));',
    "  input.once('line', () => {",
    '    const lastChunk = Buffer.concat([diagnostic.subarray(1), Buffer.from([0xe2])]);',
    '    process.stderr.write(lastChunk, () => process.exit(7));',
    '  });',
    '});',
  ].join('\n');
  const { client, closed } = await startFixture(t, launcher);
  const firstChunk = once(client.process.stderr, 'data');
  let terminal;
  const pending = assert.rejects(client.request('tools/list'), error => {
    terminal = error;
    assert.equal(error.message, `MCP process exited (7): ${diagnostic}�`);
    return true;
  });
  const [chunk] = await firstChunk;
  assert.deepEqual(chunk, Buffer.from(diagnostic, 'utf8').subarray(0, 1));
  client.write('continue\n');
  await pending;
  await closed;
  await assert.rejects(client.request('tools/list'), error => error === terminal);
});

test('invalid stdout is retained for requests after the failure', timeout, async t => {
  const { client } = await startFixture(t, "process.stdin.once('data', () => console.log('invalid JSON'));");
  let terminal;
  await assert.rejects(client.request('tools/list'), error => {
    terminal = error;
    return /Invalid MCP stdout: invalid JSON/.test(error.message);
  });
  await assert.rejects(client.request('tools/list'), error => error === terminal);
  assert.equal(client.pending.size, 0);
});

test('stdin failure rejects every call and preserves the original cause', timeout, async t => {
  const { client } = await startFixture(t, 'process.stdin.resume();');
  const failure = new Error('fixture pipe failed');
  const first = assert.rejects(client.request('tools/list'), error => error === failure);
  const second = assert.rejects(client.request('tools/list'), error => error === failure);
  client.process.stdin.emit('error', failure);
  await Promise.all([first, second]);
  await assert.rejects(client.request('tools/list'), error => error === failure);
  assert.equal(client.pending.size, 0);
});

test('an exited adapter leaves pending game command outcomes unknown', timeout, async t => {
  const launcher = [
    "import { createInterface } from 'node:readline';",
    'let received = 0;',
    "createInterface({ input: process.stdin }).on('line', () => {",
    '  if (++received === 3) process.exit(7);',
    '});',
  ].join('\n');
  const { client } = await startFixture(t, launcher);
  const command = { name: 'step', arguments: { frames: 1 } };
  const [game, tool, status] = await Promise.allSettled([
    client.command(command.name, command.arguments),
    client.request('tools/call', { name: 'engine_command', arguments: command }),
    client.state(),
  ]);
  assert.equal(status.status, 'rejected');
  assert.match(status.reason.message, /^MCP process exited \(7\):/);
  assert.doesNotMatch(status.reason.message, /outcome is unknown/);
  for (const pending of [game, tool]) {
    assert.equal(pending.status, 'rejected');
    assert.match(pending.reason.message, /Command outcome is unknown\. Check engine_status or engine_events before retrying\./);
    assert.equal(pending.reason.cause, status.reason);
  }
  assert.equal(client.pending.size, 0);
  await assert.rejects(client.command(command.name, command.arguments), error => error === status.reason);
});

test('a timed-out game command advises checking its outcome before retrying', timeout, async t => {
  const launcher = [
    "import { createInterface } from 'node:readline';",
    "createInterface({ input: process.stdin }).on('line', line => {",
    '  const { id, method } = JSON.parse(line);',
    "  if (method === 'ping') console.log(JSON.stringify({ jsonrpc: '2.0', id, result: {} }));",
    '});',
  ].join('\n');
  const { client } = await startFixture(t, launcher);
  const schedule = globalThis.setTimeout;
  const timer = t.mock.method(globalThis, 'setTimeout', (callback, delay, ...args) =>
    schedule(callback, delay === 20000 ? 20 : delay, ...args));
  const commandTimeout = /MCP request timed out: tools\/call \(engine_command\)\. Command outcome is unknown\. Check engine_status or engine_events before retrying\./;

  await Promise.all([
    assert.rejects(client.command('end_turn'), commandTimeout),
    assert.rejects(client.request('tools/call', { name: 'engine_command', arguments: { name: 'end_turn', arguments: {} } }),
      commandTimeout),
    assert.rejects(client.state(), /^Error: MCP request timed out: tools\/call$/),
  ]);
  assert.equal(client.pending.size, 0);
  timer.mock.restore();
  assert.deepEqual(await client.request('ping'), {});
});

test('allocates extra response time to screenshots through both argument paths', timeout, async t => {
  const { client } = await startFixture(t, echo + '\n  process.stdout.write(reply);\n});');
  const timer = t.mock.method(globalThis, 'setTimeout');

  await client.tool('engine_status');
  await client.tool('engine_screenshot');
  await client.toolJson('engine_screenshot', '{}');

  assert.deepEqual(timer.mock.calls.map(call => call.arguments[1]), [20_000, 50_000, 50_000]);
});

test('invalid request arguments do not register a timeout or close the connection', timeout, async t => {
  const { client } = await startFixture(t, echo + '\n  process.stdout.write(reply);\n});');
  const args = {};
  args.self = args;
  await assert.rejects(client.request('tools/list', args), TypeError);
  assert.equal(client.pending.size, 0);
  assert.deepEqual(await client.request('tools/list'), { ok: true });
});

test('programmatic JSON tool arguments retain exact numeric tokens and frame one request', timeout, async t => {
  const { client } = await startFixture(t, `
    import { createInterface } from 'node:readline';
    createInterface({ input: process.stdin }).on('line', line => {
      const { id } = JSON.parse(line);
      const result = { content: [{ type: 'text', text: line }] };
      console.log(JSON.stringify({ jsonrpc: '2.0', id, result }));
    });`);
  await assert.rejects(client.toolJson('engine_command', '{} {}'), SyntaxError);
  await assert.rejects(client.toolJson('engine_command', {}), /Tool arguments JSON must be a string/);
  await assert.rejects(client.toolJson(undefined, '{}'), /Tool name must be a string/);
  assert.equal(client.sequence, 0);
  assert.equal(client.pending.size, 0);

  const json = '{\r\n"name":"move","arguments":{"unitId":9223372036854775806,\r\n'
    + '"coordinate":640.00000000000000000001,"text":"a\\nb"}\r\n}';
  const exact = (await client.toolJson('engine_command', json)).content[0].text;
  assert.match(exact, /"unitId":9223372036854775806,/);
  assert.match(exact, /"coordinate":640\.00000000000000000001,/);
  const request = JSON.parse(exact);
  assert.equal(request.params.name, 'engine_command');
  assert.equal(request.params.arguments.arguments.text, 'a\nb');
  assert.equal(client.sequence, 1);

  const ordinary = (await client.tool('engine_events', { after: 123 })).content[0].text;
  assert.deepEqual(JSON.parse(ordinary).params, { name: 'engine_events', arguments: { after: 123 } });
});

test('CLI uses the default session when its environment override is empty', cliTimeout, async t => {
  const directory = await mkdtemp(join(tmpdir(), 'cyan-mcp-default-session-'));
  t.after(() => rm(directory, { recursive: true, force: true }));
  const launcher = [
    "import { createInterface } from 'node:readline';",
    'const data = { session: process.argv[2] };',
    'const replies = {',
    "  initialize: { protocolVersion: '2025-11-25' },",
    "  'tools/list': { tools: [] },",
    "  'tools/call': { content: [{ type: 'text', text: JSON.stringify(data) }], structuredContent: { data } },",
    '};',
    "createInterface({ input: process.stdin }).on('line', line => {",
    '  const { id, method } = JSON.parse(line);',
    "  if (id !== undefined) console.log(JSON.stringify({ jsonrpc: '2.0', id, result: replies[method] }));",
    '});',
  ].join('\n');
  const scripts = await writeFixtureScripts(directory, launcher);
  const defaultSession = join(directory, 'src/laevateinn-math-research/target/automation-session.json');
  const customSession = 'target/chess session.json';
  for (const [override, expected] of [
    [undefined, defaultSession], ['', defaultSession], [customSession, join(directory, customSession)],
  ]) {
    const env = { ...process.env };
    delete env.CYAN_POTION_SESSION;
    if (override !== undefined) env.CYAN_POTION_SESSION = override;
    const result = spawnSync(process.execPath,
      [join(scripts, 'mcp-client.mjs'), 'engine_status'],
      { cwd: directory, encoding: 'utf8', timeout: cliProcessTimeout, env });
    assert.ifError(result.error);
    assert.equal(result.status, 0, result.stderr);
    assert.equal(JSON.parse(result.stdout).structuredContent.data.session, expected);
  }
});

test('the CLI preserves JSON numbers and frames multiline arguments as one request', cliTimeout, async t => {
  const directory = await mkdtemp(join(tmpdir(), 'cyan-mcp-cli-'));
  t.after(() => rm(directory, { recursive: true, force: true }));
  const launcher = [
    "import { createInterface } from 'node:readline';",
    "createInterface({ input: process.stdin }).on('line', line => {",
    '  const { id, method } = JSON.parse(line);',
    '  if (id === undefined) return;',
    '  const result = {',
    "    initialize: { protocolVersion: '2025-11-25' },",
    "    'tools/list': { tools: [] },",
    "    'tools/call': { content: [{ type: 'text', text: line }] },",
    '  }[method];',
    "  console.log(JSON.stringify({ jsonrpc: '2.0', id, result }));",
    '});',
  ].join('\n');
  const scripts = await writeFixtureScripts(directory, launcher);
  const runCli = argumentsJson => spawnSync(process.execPath,
    [join(scripts, 'mcp-client.mjs'), 'engine_events', argumentsJson],
    { cwd: directory, encoding: 'utf8', timeout: cliProcessTimeout });
  const result = runCli('{\r\n"after":9223372036854775807,\r\n"nested":[1.00000000000000000001],"text":"a\\nb"\r\n}');
  assert.ifError(result.error);
  assert.equal(result.status, 0, result.stderr);
  const request = JSON.parse(result.stdout).content[0].text;
  assert.match(request, /"after":9223372036854775807(?:,|})/);
  assert.match(request, /"nested":\[1\.00000000000000000001\]/);
  assert.equal(JSON.parse(request).params.arguments.text, 'a\nb');

  const invalid = runCli('{} {}');
  assert.ifError(invalid.error);
  assert.equal(invalid.status, 1, invalid.stderr);
  assert.match(invalid.stderr, /SyntaxError/);
});

test('the CLI reports syntax and tool diagnostics on stderr', cliTimeout, async t => {
  const directory = await mkdtemp(join(tmpdir(), 'cyan-mcp-cli-errors-'));
  t.after(() => rm(directory, { recursive: true, force: true }));
  const diagnostics = ['The frame count is invalid.', 'Use a positive frame count.'];
  const launcher = [
    "import { writeFileSync } from 'node:fs';",
    "import { createInterface } from 'node:readline';",
    "writeFileSync('adapter-started', 'yes');",
    "createInterface({ input: process.stdin }).on('line', line => {",
    '  const { id, method } = JSON.parse(line);',
    '  if (id === undefined) return;',
    '  const result = {',
    "    initialize: { protocolVersion: '2025-11-25' },",
    "    'tools/list': { tools: [] },",
    `    'tools/call': { isError: true, content: ${JSON.stringify(diagnostics.map(text => ({ type: 'text', text })))} },`,
    '  }[method];',
    "  console.log(JSON.stringify({ jsonrpc: '2.0', id, result }));",
    '});',
  ].join('\n');
  const scripts = await writeFixtureScripts(directory, launcher);
  const marker = join(directory, 'adapter-started');
  const runCli = args => spawnSync(process.execPath,
    [join(scripts, 'mcp-client.mjs'), 'engine_command', args],
    { cwd: directory, encoding: 'utf8', timeout: cliProcessTimeout });

  const syntax = runCli('{} {}');
  assert.ifError(syntax.error);
  assert.equal(syntax.status, 1);
  assert.equal(syntax.stdout, '');
  assert.match(syntax.stderr.trim(), /^SyntaxError: [^\r\n]+$/);
  await assert.rejects(readFile(marker), { code: 'ENOENT' });

  const rejected = runCli('{"name":"step","arguments":{"frames":0}}');
  assert.ifError(rejected.error);
  assert.equal(rejected.status, 1);
  assert.equal(rejected.stdout, '');
  assert.equal(rejected.stderr.trim().replaceAll('\r\n', '\n'), 'Error: ' + diagnostics.join('\n'));
  assert.equal(await readFile(marker, 'utf8'), 'yes');
});

test('the CLI reports output write failures after a successful tool call', cliTimeout, async t => {
  const directory = await mkdtemp(join(tmpdir(), 'cyan-mcp-closed-output-'));
  t.after(() => rm(directory, { recursive: true, force: true }));
  const launcher = `
    import { createInterface } from 'node:readline';
    const replies = {
      initialize: { protocolVersion: '2025-11-25' },
      'tools/list': { tools: [] },
      'tools/call': { content: [{ type: 'text', text: '{}' }], isError: false },
    };
    createInterface({ input: process.stdin }).on('line', line => {
      const { id, method } = JSON.parse(line);
      if (id !== undefined) console.log(JSON.stringify({ jsonrpc: '2.0', id, result: replies[method] }));
    });`;
  const scripts = await writeFixtureScripts(directory, launcher);
  for (const [name, diagnostic] of [
    ['engine_status', /^Error: Cannot write MCP result to stdout: [^\r\n]+$/],
    ['engine_command', /^Error: Game command completed\. Check engine_status or engine_events before retrying\. Cannot write MCP result to stdout: [^\r\n]+$/],
  ]) {
    const cli = spawn(process.execPath, [join(scripts, 'mcp-client.mjs'), name], {
      cwd: directory, stdio: ['ignore', 'pipe', 'pipe'], timeout: cliProcessTimeout,
    });
    const closed = once(cli, 'close');
    cli.stdout.destroy();
    cli.stderr.setEncoding('utf8');
    let stderr = '';
    for await (const chunk of cli.stderr) stderr += chunk;
    const [code, signal] = await closed;
    assert.equal(signal, null);
    assert.equal(code, 1, stderr);
    assert.match(stderr.trim(), diagnostic);
  }
});

test('event CLI output retains exact numbers in its structured data', cliTimeout, async t => {
  const directory = await mkdtemp(join(tmpdir(), 'cyan-mcp-event-output-'));
  t.after(() => rm(directory, { recursive: true, force: true }));
  const events = '[{"sequence":9007199254740993,"arguments":{"x":640.00000000000000000001}}]';
  const text = JSON.stringify([{ type: 'text', text: events }]);
  const eventResult = `{"content":${text},"structuredContent":{"data":${events},"page":"current"},`
    + '"isError":false,"_meta":{"com.xenoamess.cyan-potion/eventStreamId":"test"}}';
  const legacy = { content: [{ type: 'text', text: 'Legacy event summary' }], structuredContent: { data: [] } };
  const replies = {
    initialize: JSON.stringify({ protocolVersion: '2025-11-25' }),
    'tools/list': JSON.stringify({ tools: [] }),
    'tools/call': eventResult,
  };
  const launcher = [
    "import { createInterface } from 'node:readline';",
    `const replies = ${JSON.stringify(replies)};`,
    `const legacy = ${JSON.stringify(JSON.stringify(legacy))};`,
    "createInterface({ input: process.stdin }).on('line', line => {",
    '  const { id, method, params } = JSON.parse(line);',
    '  if (id === undefined) return;',
    "  const result = method === 'tools/call' && params.arguments.after === 1 ? legacy : replies[method];",
    '  console.log(`{"jsonrpc":"2.0","id":${id},"result":${result}}`);',
    '});',
  ].join('\n');
  const scripts = await writeFixtureScripts(directory, launcher);
  const run = argumentsJson => spawnSync(process.execPath,
    [join(scripts, 'mcp-client.mjs'), 'engine_events', argumentsJson],
    { cwd: directory, encoding: 'utf8', timeout: cliProcessTimeout });
  const exact = run('{}');
  assert.ifError(exact.error);
  assert.equal(exact.status, 0, exact.stderr);
  assert.deepEqual(JSON.parse(exact.stdout), JSON.parse(eventResult));
  const structured = exact.stdout.slice(exact.stdout.indexOf('"structuredContent"'));
  assert.match(structured, /"sequence":\s*9007199254740993(?=[,}\s])/);
  assert.match(structured, /"x":\s*640\.00000000000000000001(?=[,}\s])/);

  const fallback = run('{"after":1}');
  assert.ifError(fallback.error);
  assert.equal(fallback.status, 0, fallback.stderr);
  assert.deepEqual(JSON.parse(fallback.stdout), legacy);
});

test('state and command CLI output retain exact numeric tokens', cliTimeout, async t => {
  const directory = await mkdtemp(join(tmpdir(), 'cyan-mcp-state-output-'));
  t.after(() => rm(directory, { recursive: true, force: true }));
  const data = '{"game":{"units":[{"id":9223372036854775806}],"nextId":9223372036854775807}}';
  const response = json => '{"content":' + JSON.stringify([{ type: 'text', text: json }])
    + ',"structuredContent":{"data":' + json + ',"source":"game"},"isError":false,"_meta":{"trace":"test"}}';
  const legacy = {
    content: [{ type: 'text', text: '{"game":{"nextId":10}}' }],
    structuredContent: { data: { game: { nextId: 11 } } },
  };
  const replies = {
    initialize: JSON.stringify({ protocolVersion: '2025-11-25' }),
    'tools/list': JSON.stringify({ tools: [] }),
    engine_status: response(data),
    engine_command: response(data),
    legacy: JSON.stringify(legacy),
    noResult: response('null'),
  };
  const launcher = [
    "import { createInterface } from 'node:readline';",
    'const replies = ' + JSON.stringify(replies) + ';',
    "createInterface({ input: process.stdin }).on('line', line => {",
    '  const { id, method, params } = JSON.parse(line);',
    '  if (id === undefined) return;',
    "  const name = method === 'tools/call' ? params.arguments.name ?? params.name : method;",
    "  const envelope = JSON.stringify({ jsonrpc: '2.0', id });",
    "  console.log(envelope.slice(0, -1) + ',\"result\":' + replies[name] + '}');",
    '});',
  ].join('\n');
  const scripts = await writeFixtureScripts(directory, launcher);
  const run = (name, args) => {
    const result = spawnSync(process.execPath,
      [join(scripts, 'mcp-client.mjs'), name, JSON.stringify(args)],
      { cwd: directory, encoding: 'utf8', timeout: cliProcessTimeout });
    assert.ifError(result.error);
    assert.equal(result.status, 0, result.stderr);
    return result.stdout;
  };

  for (const [name, args] of [['engine_status', {}], ['engine_command', { arguments: {} }]]) {
    const output = run(name, args);
    assert.deepEqual(JSON.parse(output), JSON.parse(response(data)));
    const structured = output.slice(output.indexOf('"structuredContent"'));
    assert.match(structured, /"id":\s*9223372036854775806(?=[,}\s])/);
    assert.match(structured, /"nextId":\s*9223372036854775807(?=[,}\s])/);
  }
  assert.deepEqual(JSON.parse(run('engine_command', { name: 'legacy', arguments: {} })), legacy);
  assert.deepEqual(JSON.parse(run('engine_command', { name: 'noResult', arguments: {} })), JSON.parse(response('null')));
});

test('rejects malformed responses before settling their requests', timeout, async t => {
  const cases = [
    ['missing result or error', { jsonrpc: '2.0' }],
    ['both result and error', { jsonrpc: '2.0', result: {}, error: { code: -32602, message: 'Invalid params' } }],
    ['wrong protocol version', { jsonrpc: '1.0', result: {} }],
    ['malformed error object', { jsonrpc: '2.0', error: { code: '-32602', message: 'Invalid params' } }],
  ];
  for (const [name, response] of cases) {
    await t.test(name, async fixture => {
      const launcher = [
        "import { createInterface } from 'node:readline';",
        "createInterface({ input: process.stdin }).on('line', line => {",
        "  const { id } = JSON.parse(line);",
        `  console.log(JSON.stringify({ ...${JSON.stringify(response)}, id }));`,
        '});',
      ].join('\n');
      const { client } = await startFixture(fixture, launcher);
      const [first, second] = await Promise.allSettled([client.request('tools/list'), client.request('tools/list')]);
      assert.equal(first.status, 'rejected');
      assert.match(first.reason.message, /Invalid MCP response/);
      assert.equal(second.status, 'rejected');
      assert.equal(second.reason, first.reason);
      assert.equal(client.pending.size, 0);
      await assert.rejects(client.request('tools/list'), error => error === first.reason);
    });
  }
});

test('a proper JSON-RPC error leaves the connection available', timeout, async t => {
  const launcher = [
    "import { createInterface } from 'node:readline';",
    "createInterface({ input: process.stdin }).on('line', line => {",
    "  const { id, method } = JSON.parse(line);",
    "  const response = method === 'unknown' ? { error: { code: -32601, message: 'Method not found' } } : { result: { ok: true } };",
    "  console.log(JSON.stringify({ jsonrpc: '2.0', id, ...response }));",
    '});',
  ].join('\n');
  const { client } = await startFixture(t, launcher);
  await assert.rejects(client.request('unknown'), /Method not found/);
  assert.deepEqual(await client.request('tools/list'), { ok: true });
});

test('failed initialization closes stdio', timeout, async t => {
  const cases = [
    ['older protocol', {
      result: { protocolVersion: '2025-06-18', capabilities: {}, serverInfo: { name: 'fixture', version: '1' } },
    }, /Unsupported MCP protocol/],
    ['missing version', { result: null }, /Unsupported MCP protocol/],
    ['JSON-RPC error', { error: { code: -32602, message: 'Unsupported protocol version' } }, /Unsupported protocol version/],
  ];
  for (const [name, response, expectedError] of cases) {
    await t.test(name, async fixture => {
      const launcher = [
        "import { createInterface } from 'node:readline';",
        "createInterface({ input: process.stdin }).on('line', line => {",
        "  const { id, method } = JSON.parse(line);",
        "  if (method !== 'initialize') { process.exitCode = 1; return; }",
        `  console.log(JSON.stringify({ jsonrpc: '2.0', id, ...${JSON.stringify(response)} }));`,
        '});',
      ].join('\n');
      const { client, closed } = await startFixture(fixture, launcher);
      let negotiationError;
      await assert.rejects(client.initialize(), error => {
        negotiationError = error;
        return expectedError.test(error.message);
      });
      assert.equal(client.process.stdin.writableEnded, true);
      const [exitCode] = await closed;
      assert.equal(exitCode, 0, 'must close without sending notifications or requests');
      assert.equal(client.pending.size, 0);
      await assert.rejects(client.request('tools/list'), error => error === negotiationError);
      await assert.rejects(client.initialize(), error => error === negotiationError);
    });
  }
});

test('initialization shares the handshake and retries failed discovery', timeout, async t => {
  const launcher = [
    "import { createInterface } from 'node:readline';",
    'let initialized = false;',
    'let initializedNotifications = 0;',
    'let discoveryAttempts = 0;',
    "createInterface({ input: process.stdin }).on('line', line => {",
    "  const { id, method } = JSON.parse(line);",
    "  if (method === 'notifications/initialized') { initializedNotifications++; return; }",
    "  let response;",
    "  if (method === 'initialize' && !initialized) {",
    "    initialized = true;",
    "    response = { result: { protocolVersion: '2025-11-25', capabilities: { tools: {} }, serverInfo: { name: 'fixture', version: '1' } } };",
    "  } else if (method === 'initialize') {",
    "    response = { error: { code: -32600, message: 'Already initialized' } };",
    "  } else if (method === 'tools/list' && initialized && initializedNotifications === 1) {",
    "    response = ++discoveryAttempts === 1 ? { error: { code: -32603, message: 'Discovery failed' } } : { result: { tools: [], _meta: { discoveryAttempts } } };",
    "  } else {",
    "    response = { error: { code: -32002, message: 'Unexpected request before readiness' } };",
    "  }",
    "  console.log(JSON.stringify({ jsonrpc: '2.0', id, ...response }));",
    '});',
  ].join('\n');
  const { client } = await startFixture(t, launcher);
  const results = await Promise.allSettled([client.initialize(), client.initialize()]);
  const failure = results.find(result => result.status === 'rejected');
  const success = results.find(result => result.status === 'fulfilled');
  assert.match(failure?.reason.message ?? '', /Discovery failed/);
  assert.deepEqual(success?.value, { tools: [], _meta: { discoveryAttempts: 2 } });
  assert.equal(client.process.stdin.writableEnded, false);
  assert.deepEqual(await client.initialize(), { tools: [], _meta: { discoveryAttempts: 3 } });
  assert.deepEqual(await client.request('tools/list'), { tools: [], _meta: { discoveryAttempts: 4 } });
});
