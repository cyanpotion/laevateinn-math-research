import assert from 'node:assert/strict';
import { mkdtemp, rm, stat } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, posix, win32 } from 'node:path';
import test from 'node:test';
import { setSmokeEnvironment, smokeTarget } from './laevateinn-smoke-paths.mjs';

const windows = { paths: win32, workspace: 'D:\\work\\checkout', hasZ: true };
const suite = 'laevateinn-smoke';

test('smoke runs use Z when present and a repository target outside the default game home otherwise', () => {
  for (const name of [suite, 'laevateinn-companion-smoke', 'laevateinn-concurrent-smoke']) {
    assert.equal(smokeTarget(name, undefined, windows), win32.join('Z:/cyan_potion/tmp', name));
    assert.equal(smokeTarget(name, undefined, { ...windows, hasZ: false }),
      win32.join(windows.workspace, 'target/tmp', name));
    assert.equal(smokeTarget(name, undefined, { paths: posix, workspace: '/work/checkout' }),
      posix.join('/work/checkout/target/tmp', name));
  }
});

test('explicit workspace and drive-local output subdirectories take precedence after normalization', () => {
  for (const output of ['F:/cyan_potion/existing', 'z:/CYAN_POTION/test run', 'D:/work/checkout/target/custom']) {
    assert.equal(smokeTarget(suite, output, windows), win32.resolve(output));
  }
  for (const output of ['Z:/', 'F:/cyan_potion', 'Z:/cyan_potion/../other', 'Z:/cyan_potion-other/run',
    windows.workspace, 'D:/work/checkout-alt/tmp', 'D:/work/checkout/../other',
    'D:/work/checkout/src/laevateinn-math-research', 'D:/work/checkout/src/laevateinn-math-research/target/tmp']) {
    assert.throws(() => smokeTarget(suite, output, windows), /artifacts subdirectory/);
  }
});

test('independent workers give their game and MCP JVMs isolated homes, fonts and temporary files', async t => {
  const run = await mkdtemp(join(tmpdir(), 'companion paths-'));
  t.after(() => rm(run, { recursive: true, force: true }));
  for (const name of ['A', 'B']) {
    const directory = join(run, name);
    const env = { Temp: 'old', HOME: 'old', _JAVA_OPTIONS: 'old', JAVA_HOME: 'selected', CODEX_API_KEY: 'unused' };
    const jvm = await setSmokeEnvironment(directory, name === 'A', env);
    for (const key of ['TEMP', 'TMP', 'TMPDIR']) assert.equal(env[key], join(directory, 'tmp'));
    assert.equal(env.HOME, join(directory, 'user-home'));
    assert.equal(env.USERPROFILE, env.HOME);
    assert.equal(env.CODEX_HOME, join(env.HOME, '.codex'));
    for (const dir of [env.HOME, env.TEMP, env.LOCALAPPDATA, env.APPDATA, env.XDG_CACHE_HOME, join(directory, 'fontcache')]) {
      assert.ok(dir.startsWith(directory) && (await stat(dir)).isDirectory());
    }
    assert.equal(env.JAVA_HOME, 'selected');
    for (const key of ['_JAVA_OPTIONS', 'Temp', 'CODEX_API_KEY']) assert.ok(!(key in env));
    assert.ok(jvm.includes('-Duser.home=' + env.HOME));
    assert.ok(jvm.includes('-Djava.io.tmpdir=' + env.TEMP));
    assert.ok(jvm.includes('-Dpdfbox.fontcache=' + join(directory, 'fontcache')));
    assert.equal(jvm.includes('-Djava.awt.headless=true'), name === 'A');
    assert.equal(env.JAVA_TOOL_OPTIONS, jvm.map(option => '"' + option + '"').join(' '));
  }
});
