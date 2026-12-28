import assert from 'node:assert/strict';
import { mkdtemp, readFile, readdir, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { PassThrough } from 'node:stream';
import test from 'node:test';
import { withEngineLog } from './laevateinn-engine-log.mjs';

async function fixture(t) {
  const dir = await mkdtemp(join(tmpdir(), 'engine-log-'));
  t.after(() => rm(dir, { recursive: true, force: true }));
  const engine = { stdout: new PassThrough(), stderr: new PassThrough() };
  return { dir, file: join(dir, 'first-engine.log'), engine };
}

test('a normal exit keeps the return value and creates no engine log', async t => {
  const { engine, dir, file } = await fixture(t);
  const value = await withEngineLog(engine, file, 8, async () => {
    engine.stdout.end('ready');
    return 42;
  }, {});
  assert.equal(value, 42);
  assert.deepEqual(await readdir(dir), []);
});

test('a shutdown failure keeps only the bounded diagnostic tail', async t => {
  const { engine, file } = await fixture(t);
  const failure = new Error('exit assertion');
  await assert.rejects(withEngineLog(engine, file, 6, async tail => {
    engine.stdout.write('startup OK');
    engine.stderr.write('退出异常');
    assert.equal(tail(), 'OK退出异常');
    throw failure;
  }, {}), error => error === failure);
  assert.equal(await readFile(file, 'utf8'), 'OK退出异常');
});

test('a retained log is never overwritten and cannot mask the original error', async t => {
  const { engine, file } = await fixture(t);
  await writeFile(file, 'earlier run');
  const warning = t.mock.method(console, 'warn', () => {});
  const failure = new Error('MCP failed');
  await assert.rejects(withEngineLog(engine, file, 16, async () => { throw failure; }, {}),
    error => error === failure);
  assert.equal(warning.mock.calls[0].arguments.at(-1), 'EEXIST');
  assert.equal(await readFile(file, 'utf8'), 'earlier run');
});

test('a diagnostic run can explicitly retain successful output', async t => {
  const { engine, file } = await fixture(t);
  await withEngineLog(engine, file, 10, async () => {
    engine.stdout.write('ready');
  }, { LAEVATEINN_KEEP_LOGS: '1' });
  assert.equal(await readFile(file, 'utf8'), 'ready');
});
