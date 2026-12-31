import { execFile, spawn } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { once } from 'node:events';
import { existsSync } from 'node:fs';
import { StringDecoder } from 'node:string_decoder';
import { basename, dirname, join, parse, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';
import { mkdir, open, realpath, rename, rm } from 'node:fs/promises';
import { setTimeout as delay } from 'node:timers/promises';
import { isDeepStrictEqual } from 'node:util';

import { root } from './runtime-classpath.mjs';

const jsonToolArguments = Symbol('Validated JSON tool arguments');
const commandOutcomeUnknown = 'Command outcome is unknown. Check engine_status or engine_events before retrying.';
const requestTimeoutMs = 20_000;
const screenshotTimeoutMs = 50_000;

async function publishScreenshot(destination, bytes) {
  await mkdir(dirname(destination), { recursive: true });
  // Keep an existing file symlink pointing at the same target when publishing.
  const output = await realpath(destination).catch(error => {
    if (error.code !== 'ENOENT') throw error;
    return destination;
  });
  const temporary = dirname(output) + sep + '.cyan-screenshot-' + randomUUID() + '.tmp';
  const file = await open(temporary, 'wx');
  try {
    try {
      await file.writeFile(bytes);
    } finally {
      await file.close();
    }
    for (let attempt = 0; ; attempt++) {
      try {
        await rename(temporary, output);
        break;
      } catch (error) {
        // Windows can briefly refuse replacement while a reader holds a handle.
        if (process.platform !== 'win32' || attempt >= 20 ||
            !['EACCES', 'EBUSY', 'EPERM'].includes(error.code)) throw error;
        await delay(15);
      }
    }
  } finally {
    await rm(temporary, { force: true });
  }
}

function toolArgumentsFromJson(json) {
  if (typeof json !== 'string') throw new TypeError('Tool arguments JSON must be a string');
  // Validate the entire value, then preserve its numeric tokens on the newline-delimited wire.
  JSON.parse(json);
  return { [jsonToolArguments]: json.replace(/[\r\n]/g, ' ') };
}

export { root };
export class EngineMcpClient {
  #initialization = null;

  constructor(session = 'src/laevateinn-math-research/target/automation-session.json') {
    this.process = spawn(process.execPath, [resolve(root, 'scripts/mcp-engine.mjs'), resolve(root, session)], { cwd: root, windowsHide: true, stdio: ['pipe', 'pipe', 'pipe'] });
    this.pending = new Map();
    this.sequence = 0;
    this.stderr = '';
    this.failure = null;

    const stderrDecoder = new StringDecoder('utf8');
    const appendStderr = text => { this.stderr = (this.stderr + text).slice(-12000); };
    this.process.stderr.on('data', data => appendStderr(stderrDecoder.write(data)));
    const fragments = [];
    this.process.stdout.on('data', chunk => {
      if (this.failure) {
        fragments.length = 0;
        return;
      }
      // Large replies can span many pipe reads. Decode UTF-8 once the newline arrives.
      let start = 0;
      for (let end = chunk.indexOf(0x0a); end !== -1; end = chunk.indexOf(0x0a, start)) {
        let line;
        if (fragments.length > 0) {
          fragments.push(chunk.subarray(start, end));
          line = Buffer.concat(fragments).toString('utf8');
          fragments.length = 0;
        } else {
          line = chunk.toString('utf8', start, end);
        }
        this.#receiveReply(line);
        if (this.failure) return;
        start = end + 1;
      }
      if (start < chunk.length) fragments.push(chunk.subarray(start));
    });
    this.process.stdout.on('end', () => {
      if (fragments.length > 0) this.fail(new Error('MCP stdout ended before the response newline'));
      fragments.length = 0;
    });
    this.process.stdout.on('error', error => {
      fragments.length = 0;
      this.fail(error);
    });
    this.process.stdin.on('error', error => this.fail(error));
    this.process.on('error', error => this.fail(error));
    // A complete reply can still be buffered when the subprocess emits exit.
    this.process.on('close', (code, signal) => {
      appendStderr(stderrDecoder.end());
      this.fail(new Error('MCP process exited (' + (code ?? signal) + '): ' + this.stderr));
    });
  }
  #receiveReply(line) {
    try {
      const message = JSON.parse(line);
      const call = this.pending.get(message.id);
      if (!call) return;
      const hasResult = Object.hasOwn(message, 'result');
      const hasError = Object.hasOwn(message, 'error');
      if (message.jsonrpc !== '2.0' || hasResult === hasError ||
          (hasError && (!Number.isInteger(message.error?.code) || typeof message.error?.message !== 'string'))) {
        this.fail(new Error(`Invalid MCP response for request ${message.id}`));
        return;
      }
      this.pending.delete(message.id);
      clearTimeout(call.timeout);
      hasError ? call.reject(new Error(JSON.stringify(message.error))) : call.resolve(message.result);
    } catch (error) {
      this.fail(new Error('Invalid MCP stdout: ' + line + ': ' + error.message, { cause: error }));
    }
  }
  fail(error) {
    if (this.failure) return;
    this.failure = error;
    for (const call of this.pending.values()) {
      clearTimeout(call.timeout);
      const rejection = call.gameCommand
        ? new Error(`${commandOutcomeUnknown} ${error.message}`, { cause: error })
        : error;
      call.reject(rejection);
    }
    this.pending.clear();
    if (!this.process.stdin.destroyed && !this.process.stdin.writableEnded) {
      this.process.stdin.end();
    }
  }
  write(line) {
    try {
      this.process.stdin.write(line, error => { if (error) this.fail(error); });
    } catch (error) {
      this.fail(error);
    }
  }
  async request(method, params = {}) {
    const toolName = method === 'tools/call' ? params?.name : undefined;
    return this.#request(method, id => JSON.stringify({ jsonrpc: '2.0', id, method, params }), toolName);
  }
  async #request(method, serialize, toolName) {
    if (this.failure) throw this.failure;
    const id = ++this.sequence;
    const line = serialize(id) + '\n';
    const gameCommand = toolName === 'engine_command';
    return new Promise((resolveCall, reject) => {
      const timeout = setTimeout(() => {
        this.pending.delete(id);
        const message = 'MCP request timed out: ' + method;
        const detail = gameCommand ? ` (engine_command). ${commandOutcomeUnknown}` : '';
        reject(new Error(message + detail));
      }, toolName === 'engine_screenshot' ? screenshotTimeoutMs : requestTimeoutMs);
      this.pending.set(id, { resolve: resolveCall, reject, timeout, gameCommand });
      this.write(line);
    });
  }
  async initialize() {
    this.#initialization ??= this.#initializeSession();
    await this.#initialization;
    return this.request('tools/list');
  }
  async #initializeSession() {
    const protocolVersion = '2025-11-25';
    try {
      const result = await this.request('initialize', { protocolVersion, capabilities: {}, clientInfo: { name: 'cyan-potion-test-client', version: '0.1.0' } });
      if (this.failure) throw this.failure;
      if (result?.protocolVersion !== protocolVersion) throw new Error('Unsupported MCP protocol');
    } catch (error) {
      this.fail(error);
      throw error;
    }
    this.write(JSON.stringify({ jsonrpc: '2.0', method: 'notifications/initialized' }) + '\n');
  }
  async tool(name, args = {}) {
    const argumentsJson = args?.[jsonToolArguments];
    const result = argumentsJson === undefined
      ? await this.request('tools/call', { name, arguments: args })
      : await this.#request('tools/call', id => `{"jsonrpc":"2.0","id":${id},"method":"tools/call","params":`
        + `{"name":${JSON.stringify(name)},"arguments":${argumentsJson}}}`, name);
    if (result.isError) throw new Error(result.content.map(content => content.text || '').join('\n'));
    return result;
  }
  async toolJson(name, argumentsJson) {
    if (typeof name !== 'string') throw new TypeError('Tool name must be a string');
    return this.tool(name, toolArgumentsFromJson(argumentsJson));
  }
  async state() { return (await this.tool('engine_status')).structuredContent.data; }
  async command(name, args = {}, requestId) {
    return (await this.tool('engine_command', { name, arguments: args, requestId })).structuredContent.data;
  }
  async screenshot(path, args = {}) {
    // Anchor the root now and let the filesystem resolve the remaining components.
    const pathRoot = parse(path).root;
    const baseDirectory = resolve(pathRoot);
    const separator = baseDirectory.endsWith(sep) ? '' : sep;
    const destination = baseDirectory + separator + path.slice(pathRoot.length);
    const result = await this.tool('engine_screenshot', args);
    const image = result.content.find(content => content.type === 'image');
    if (!image || image.mimeType !== 'image/png') throw new Error('Missing PNG screenshot');
    await publishScreenshot(destination, Buffer.from(image.data, 'base64'));
    return path;
  }
  async screenshotToDirectory(directory, args = {}) {
    return this.screenshot(resolve(directory, 'frame-' + randomUUID() + '.png'), args);
  }
  close() { this.fail(new Error('MCP client closed')); }
}

async function startupThreadDump(engine) {
  if (!engine.pid || engine.exitCode !== null || engine.signalCode !== null) return '';
  const launcher = basename(engine.spawnfile ?? '').toLowerCase();
  if (launcher !== 'java' && launcher !== 'java.exe') return '';
  const jcmd = join(dirname(engine.spawnfile), process.platform === 'win32' ? 'jcmd.exe' : 'jcmd');
  const timeout = 3000;
  return new Promise(resolveDump => {
    execFile(jcmd, [String(engine.pid), 'Thread.print', '-l'], {
      timeout, killSignal: 'SIGKILL', maxBuffer: 512 * 1024, windowsHide: true,
    }, (error, stdout) => {
      if (error?.killed) resolveDump(`\nGame JVM thread dump exceeded ${timeout} ms`);
      else if (error) resolveDump(`\nGame JVM thread dump unavailable (${error.code ?? error.signal ?? 'jcmd failed'})`);
      else resolveDump(`\nGame JVM thread dump (jcmd Thread.print)\n${stdout.trimEnd()}`);
    });
  });
}

export async function waitForEngineReady(client, engine, sessionPath, { timeoutMs, retryMs }) {
  const engineExit = (code, signal) => new Error(`Game exited (${code ?? signal})`);
  if (engine.exitCode !== null || engine.signalCode !== null) {
    throw engineExit(engine.exitCode, engine.signalCode);
  }

  const controller = new AbortController();
  const signal = controller.signal;
  let initialized = false;
  let lastError;
  const connect = async () => {
    const tools = await client.initialize();
    initialized = true;
    while (!signal.aborted) {
      try {
        const state = await client.state();
        if (state !== null && state !== undefined) return { tools, state };
      } catch (error) {
        if (client.failure) throw error;
        lastError = error;
      }
      if (!signal.aborted) await delay(retryMs, undefined, { signal });
    }
  };

  const timedOut = Symbol('engine startup timeout');
  let result;
  try {
    result = await Promise.race([
      once(engine, 'exit', { signal }).then(([code, exitSignal]) => { throw engineExit(code, exitSignal); }),
      delay(timeoutMs, timedOut, { signal }),
      connect(),
    ]);
  } finally {
    controller.abort();
  }
  if (result !== timedOut) return result;

  let phase = 'MCP initialization or tool discovery was still pending';
  if (initialized) {
    phase = existsSync(sessionPath)
      ? 'engine_status stayed unavailable after the session file appeared'
      : 'the session file was still missing';
  }
  const cause = lastError;
  const dump = await startupThreadDump(engine);
  throw new Error(`Game startup timed out after ${timeoutMs} ms: ${phase} (${sessionPath})${dump}`, { cause });
}

function exactToolDataJson(name, { content, structuredContent }) {
  const events = name === 'engine_events';
  if (!events && name !== 'engine_status' && name !== 'engine_command') return null;
  if (!Array.isArray(content) || !Object.hasOwn(structuredContent ?? {}, 'data')) return null;

  const data = structuredContent.data;
  if (events && !Array.isArray(data)) return null;
  const text = content.find(block => block?.type === 'text')?.text;
  if (typeof text !== 'string') return null;

  try {
    const parsed = JSON.parse(text);
    const matches = events ? Array.isArray(parsed) : isDeepStrictEqual(parsed, data);
    return matches ? text : null;
  } catch {
    return null;
  }
}

function formatCliResult(name, result) {
  // The bridge's text block preserves the original numeric tokens of its structured data.
  const exactData = exactToolDataJson(name, result);
  if (exactData === null) return JSON.stringify(result, null, 2);

  const { structuredContent, ...fields } = result;
  const attributes = { ...structuredContent };
  delete attributes.data;
  const serialized = JSON.stringify(attributes);
  const separator = serialized === '{}' ? '' : ',';
  const exactContent = `${serialized.slice(0, -1)}${separator}"data":${exactData}}`;
  return `${JSON.stringify(fields, null, 2).slice(0, -2)},\n  "structuredContent": ${exactContent}\n}`;
}

async function writeCliResult(name, output) {
  const stdout = process.stdout;
  try {
    await new Promise((resolveWrite, reject) => {
      stdout.once('error', reject);
      stdout.write(output + '\n', error => {
        if (error) {
          // The stream can emit its error event after calling back.
          reject(error);
          return;
        }
        stdout.off('error', reject);
        resolveWrite();
      });
    });
  } catch (error) {
    const completed = name === 'engine_command'
      ? 'Game command completed. Check engine_status or engine_events before retrying. '
      : '';
    throw new Error(`${completed}Cannot write MCP result to stdout: ${error.message}`, { cause: error });
  }
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try {
    const name = process.argv[2] || 'engine_status';
    const args = toolArgumentsFromJson(process.argv[3] || '{}');
    const client = new EngineMcpClient(process.env.CYAN_POTION_SESSION || undefined);
    let output;
    try {
      await client.initialize();
      output = name === 'engine_screenshot' && process.argv[4]
        ? await client.screenshot(process.argv[4], args)
        : formatCliResult(name, await client.tool(name, args));
    } finally {
      client.close();
    }
    await writeCliResult(name, output);
  } catch (error) {
    console.error(String(error));
    process.exitCode = 1;
  }
}
