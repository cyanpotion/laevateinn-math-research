import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { appendFile, copyFile, mkdir, mkdtemp, readFile, readdir, realpath, rm, symlink, unlink, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { delimiter, join } from 'node:path';
import test from 'node:test';
import { pathToFileURL } from 'node:url';

async function createFixture(t, { embeddedEngine = false } = {}) {
  const directory = await mkdtemp(join(tmpdir(), 'cyan classpath-'));
  t.after(() => rm(directory, { force: true, recursive: true }));

  const physical = join(directory, 'checkout');
  const alias = join(directory, 'checkout alias');
  const scripts = join(physical, 'scripts');
  const gameTarget = join(physical, 'src', 'game', 'target');
  const baseDirectory = embeddedEngine ? 'engine/cyan_potion/src/base' : 'src/base';
  const baseTarget = join(physical, baseDirectory, 'target');
  const localClasses = [join(gameTarget, 'classes'), join(baseTarget, 'classes')];
  for (const path of [scripts, ...localClasses]) await mkdir(path, { recursive: true });
  if (embeddedEngine) await writeFile(join(physical, baseDirectory, 'pom.xml'), '<project/>');
  await symlink(physical, alias, process.platform === 'win32' ? 'junction' : 'dir');
  for (const filename of ['runtime-classpath.mjs', 'runtime-classpath.ps1']) {
    await copyFile(new URL(filename, import.meta.url), join(scripts, filename));
  }
  const { runtimeClassPath } = await import(pathToFileURL(join(scripts, 'runtime-classpath.mjs')).href);
  return {
    directory, alias, localClasses, baseDirectory, baseTarget,
    manifest: join(gameTarget, 'runtime-classpath.txt'),
    node: () => runtimeClassPath('game', 'base'),
  };
}

function loadPowerShell(fixture) {
  const executable = process.platform === 'win32' ? 'powershell.exe' : 'pwsh';
  const script = "$ErrorActionPreference = 'Stop'; . $env:CYAN_CLASSPATH_TEST_HELPER; Get-RuntimeClassPath -Module game -LocalModules base";
  const result = spawnSync(executable, ['-NoProfile', '-NonInteractive', '-Command', script], {
    cwd: fixture.directory,
    encoding: 'utf8',
    env: { ...process.env, CYAN_CLASSPATH_TEST_HELPER: join(fixture.alias, 'scripts', 'runtime-classpath.ps1') },
  });
  if (result.error) throw result.error;
  return result;
}

async function assertClassPaths(fixture, extraDependencies = []) {
  const expected = await Promise.all([...fixture.localClasses, ...extraDependencies].map(path => realpath(path)));
  const powershell = loadPowerShell(fixture);
  assert.equal(powershell.status, 0, powershell.stderr);
  for (const result of [fixture.node(), powershell.stdout.trim()]) {
    assert.deepEqual(await Promise.all(result.split(delimiter).map(path => realpath(path))), expected);
  }
}

async function recordRuntimeInputs(fixture, game, base) {
  const gameTarget = join(fixture.alias, 'src', 'game', 'target');
  const records = join(gameTarget, 'runtime-classpath-inputs');
  for (const [name, file, contents] of [
    ['src/game', 'runtime-classpath.txt', game],
    [fixture.baseDirectory, 'runtime-classpath-input.txt', base],
  ]) {
    const target = join(records, name, 'target');
    await mkdir(target, { recursive: true });
    await writeFile(join(target, file), contents);
  }
}

test('both launchers detect changed shared dependencies and keep Maven mediation', async t => {
  const fixture = await createFixture(t, { embeddedEngine: true });
  // A target left over from a pre-migration checkout must not shadow the submodule.
  await mkdir(join(fixture.alias, 'src/base/target/classes'), { recursive: true });
  const paths = ['dependency-1.jar', 'dependency-2.jar', 'dependency-3.jar']
    .map(name => join(fixture.directory, name));
  await Promise.all(paths.map(path => writeFile(path, '')));
  const [baseVersion, gameVersion, changedBaseVersion] = paths;
  const baseManifest = join(fixture.baseTarget, 'runtime-classpath-input.txt');
  await writeFile(fixture.manifest, gameVersion);
  await writeFile(baseManifest, baseVersion);
  await recordRuntimeInputs(fixture, gameVersion, baseVersion);
  await assertClassPaths(fixture, [gameVersion]);

  await writeFile(baseManifest, changedBaseVersion);
  const diagnosis = /Runtime dependencies for base changed after game was built/;
  assert.throws(fixture.node, diagnosis);
  const powershell = loadPowerShell(fixture);
  assert.notEqual(powershell.status, 0);
  assert.match(powershell.stderr, diagnosis);

  await recordRuntimeInputs(fixture, gameVersion, changedBaseVersion);
  await assertClassPaths(fixture, [gameVersion]);
});

test('runtime input checks tolerate reactor packaging changes and independent manual classpaths', async t => {
  const fixture = await createFixture(t, { embeddedEngine: true });
  const helper = join(fixture.alias, 'engine/cyan_potion/src/helper/target');
  const helperClasses = join(helper, 'classes');
  await mkdir(helperClasses, { recursive: true });
  const external = join(fixture.directory, 'external.jar');
  const changed = join(fixture.directory, 'manual.jar');
  await writeFile(external, '');
  await writeFile(changed, '');
  const [, baseClasses] = fixture.localClasses;
  const gameRecorded = [join(fixture.baseTarget, 'base.jar'), external].join(delimiter);
  const baseRecorded = [join(helper, 'helper.jar'), external].join(delimiter);
  await recordRuntimeInputs(fixture, gameRecorded, baseRecorded);
  const baseManifest = join(fixture.baseTarget, 'runtime-classpath-input.txt');
  await writeFile(baseManifest, [helperClasses, external].join(delimiter));
  await writeFile(fixture.manifest, [baseClasses, external].join(delimiter));
  await assertClassPaths(fixture, [external]);

  await writeFile(baseManifest, '');
  await writeFile(fixture.manifest, changed);
  await assertClassPaths(fixture, [changed]);
});

test('omits reactor jars and class directories written using either path while retaining ordered external entries', async t => {
  const fixture = await createFixture(t);
  const jar = join(fixture.baseTarget, 'previous.jar');
  const jarAlias = join(fixture.alias, 'src', 'base', 'target', 'previous.jar');
  const vanished = join(fixture.alias, 'src', 'base', 'target', 'vanished.jar');
  const dependencies = join(fixture.directory, 'external deps');
  const classes = join(dependencies, 'classes');
  const externalJar = join(dependencies, 'external.jar');
  await mkdir(classes, { recursive: true });
  await writeFile(jar, '');
  await writeFile(externalJar, '');
  const [gameClasses, baseClasses] = fixture.localClasses;
  const baseClassesAlias = join(fixture.alias, 'src', 'base', 'target', 'classes');
  await writeFile(fixture.manifest, [jar, baseClasses, jarAlias, externalJar, vanished, gameClasses, classes,
    baseClassesAlias].join(delimiter));
  await assertClassPaths(fixture, [externalJar, classes]);
});

test('Node resolves a changed dependency directory alias on the next call', async t => {
  const fixture = await createFixture(t);
  const linkType = process.platform === 'win32' ? 'junction' : 'dir';
  const alias = join(fixture.directory, 'changing dependency directory');
  const external = join(fixture.directory, 'external dependency directory');
  await mkdir(external);
  const jars = ['dependency.jar', 'dependency-natives.jar'];
  for (const jar of jars) {
    await writeFile(join(fixture.baseTarget, jar), '');
    await writeFile(join(external, jar), '');
  }
  await writeFile(fixture.manifest, jars.map(jar => join(alias, jar)).join(delimiter));
  await symlink(fixture.baseTarget, alias, linkType);
  assert.equal(fixture.node().split(delimiter).length, fixture.localClasses.length);

  await unlink(alias);
  await symlink(external, alias, linkType);
  const entries = await Promise.all(fixture.node().split(delimiter).map(path => realpath(path)));
  const expected = [...fixture.localClasses, ...jars.map(jar => join(external, jar))];
  assert.deepEqual(entries, await Promise.all(expected.map(path => realpath(path))));
});

test('both launchers accept a zero-byte manifest for modules with no external dependencies', async t => {
  const fixture = await createFixture(t);
  await writeFile(fixture.manifest, '');
  await assertClassPaths(fixture);
});

test('both launchers report a missing external dependency', async t => {
  const fixture = await createFixture(t);
  const missing = join(fixture.directory, 'absent', 'external.jar');
  await writeFile(fixture.manifest, missing);
  assert.throws(fixture.node, /Missing runtime dependency .*external\.jar/);
  const powershell = loadPowerShell(fixture);
  assert.notEqual(powershell.status, 0);
  assert.match(powershell.stderr, /Missing runtime dependency .*external\.jar/s);
});

test('the MCP Node launcher diagnoses missing build artifacts and Java on stderr', async t => {
  const fixture = await createFixture(t);
  const launcher = join(fixture.alias, 'scripts', 'mcp-engine.mjs');
  await copyFile(new URL('mcp-engine.mjs', import.meta.url), launcher);
  const target = join(fixture.alias, 'src', 'engine-mcp', 'target');
  await mkdir(target, { recursive: true });

  const startupError = (env = process.env) => {
    const result = spawnSync(process.execPath, [launcher], {
      cwd: fixture.alias, env, encoding: 'utf8', timeout: 15000,
    });
    assert.ifError(result.error);
    assert.equal(result.status, 1, result.stderr);
    assert.equal(result.stdout, '');
    return result.stderr.trim();
  };
  assert.match(startupError(),
    /^Cannot start engine MCP: Missing [^\r\n]+runtime-classpath\.txt\. Run the game's build script first\.$/);
  await writeFile(join(target, 'runtime-classpath.txt'), '');
  assert.match(startupError(),
    /^Cannot start engine MCP: Missing [^\r\n]+classes\. Run the game's build script first\.$/);
  await mkdir(join(target, 'classes'));
  const nonexistentJdk = join(fixture.directory, 'missing-jdk');
  const javaError = startupError({ ...process.env, JAVA_HOME: nonexistentJdk });
  assert.ok(javaError.includes(nonexistentJdk), javaError);
  assert.match(javaError, /^Cannot start engine MCP: spawn [^\r\n]+ ENOENT\. Check JAVA_HOME or put java on PATH\.$/);
});

test('Node reserves the macOS first-thread JVM options for native game windows', () => {
  const helper = new URL('runtime-classpath.mjs', import.meta.url);
  for (const platform of ['darwin', 'linux', 'win32']) {
    const result = spawnSync(process.execPath, ['--input-type=module', '-e', `
      Object.defineProperty(process, 'platform', { value: ${JSON.stringify(platform)} });
      const { runtimeWindowJvmOptions } = await import(${JSON.stringify(helper.href)});
      console.log(JSON.stringify([runtimeWindowJvmOptions(), runtimeWindowJvmOptions(true)]));
    `], { encoding: 'utf8' });
    assert.ifError(result.error);
    assert.equal(result.status, 0, result.stderr);
    const nativeOptions = platform === 'darwin' ? ['-XstartOnFirstThread', '-Djava.awt.headless=true'] : [];
    assert.deepEqual(JSON.parse(result.stdout), [nativeOptions, []]);
  }
});

test('Node and PowerShell prefer checkout Java, then JAVA_HOME, then PATH', async t => {
  const fixture = await createFixture(t);
  const scripts = await realpath(join(fixture.alias, 'scripts'));
  const windows = process.platform === 'win32';
  const jdk = join(tmpdir(), 'JDK [fixture]');
  const binary = windows ? 'java.exe' : 'java';
  const nodeHelper = pathToFileURL(join(scripts, 'runtime-classpath.mjs'));
  const powershellHelper = join(scripts, 'runtime-classpath.ps1');
  const launchers = [
    [process.execPath, ['--input-type=module', '-e',
      `import { runtimeJavaCommand } from ${JSON.stringify(nodeHelper.href)}; console.log(runtimeJavaCommand());`]],
    [windows ? 'powershell.exe' : 'pwsh', ['-NoProfile', '-NonInteractive', '-Command',
      '. $env:CYAN_CLASSPATH_TEST_HELPER; Get-RuntimeJavaCommand']],
  ];
  function assertRuntimeJava(javaHome, expected) {
    for (const [executable, args] of launchers) {
      const result = spawnSync(executable, args, {
        encoding: 'utf8',
        env: { ...process.env, JAVA_HOME: javaHome, CYAN_CLASSPATH_TEST_HELPER: powershellHelper },
      });
      if (result.error) throw result.error;
      assert.equal(result.status, 0, result.stderr);
      assert.equal(result.stdout.trim(), expected);
    }
  }
  assertRuntimeJava('', 'java');
  assertRuntimeJava(jdk, join(jdk, 'bin', binary));

  const localBin = join(scripts, '..', '.jdk', 'temurin-25', 'bin');
  await mkdir(localBin, { recursive: true });
  const localJava = join(localBin, binary);
  await writeFile(localJava, '');
  assertRuntimeJava(jdk, localJava);
});

test('PowerShell Java invocation preserves arguments, redirected diagnostics, and native exit codes', async t => {
  const fixture = await createFixture(t);
  const helper = join(fixture.alias, 'scripts', 'runtime-classpath.ps1');
  const launcher = join(fixture.directory, 'invoke-runtime.ps1');
  const child = join(fixture.directory, 'native-process.mjs');
  const diagnostics = join(fixture.directory, 'diagnostics.log');
  const javaArguments = ['path with spaces\\', 'path with spaces\\\\', 'no-spaces\\', 'plain [path]'];
  await writeFile(launcher, [
    "$ErrorActionPreference = 'Stop'",
    '$PSNativeCommandUseErrorActionPreference = $true',
    '. $env:CYAN_RUNTIME_TEST_HELPER',
    'function Get-RuntimeJavaCommand { $env:CYAN_RUNTIME_TEST_EXECUTABLE }',
    '$javaArguments = @(' + javaArguments.map(argument => "'" + argument + "'").join(', ') + ')',
    'Invoke-RuntimeJava $env:CYAN_RUNTIME_TEST_CHILD $env:CYAN_RUNTIME_TEST_CODE @javaArguments 2> $env:CYAN_RUNTIME_TEST_LOG',
    'exit $LASTEXITCODE',
  ].join('\n'));
  await writeFile(child, [
    "console.log('native stdout');",
    'console.log(JSON.stringify(process.argv.slice(3)));',
    "console.error('native diagnostic');",
    'process.exitCode = Number(process.argv[2]);',
  ].join('\n'));

  const executable = process.platform === 'win32' ? 'powershell.exe' : 'pwsh';
  for (const code of [0, 29]) {
    const result = spawnSync(executable, ['-NoProfile', '-NonInteractive', '-File', launcher], {
      cwd: fixture.directory,
      encoding: 'utf8',
      timeout: 20_000,
      env: {
        ...process.env,
        CYAN_RUNTIME_TEST_HELPER: helper,
        CYAN_RUNTIME_TEST_EXECUTABLE: process.execPath,
        CYAN_RUNTIME_TEST_CHILD: child,
        CYAN_RUNTIME_TEST_CODE: String(code),
        CYAN_RUNTIME_TEST_LOG: diagnostics,
      },
    });
    assert.ifError(result.error);
    assert.equal(result.status, code, result.stderr);
    assert.deepEqual(result.stdout.trim().split(/\r?\n/), ['native stdout', JSON.stringify(javaArguments)]);
    assert.equal(result.stderr, '');
    assert.match((await readFile(diagnostics, 'utf8')).replaceAll('\0', ''), /native diagnostic/);
  }
});

test('Windows PowerShell and Node pass an oversized classpath intact to a real JVM', {
  skip: process.platform !== 'win32',
}, async t => {
  const fixture = await createFixture(t);
  const source = join(fixture.directory, 'ClasspathProbe.java');
  const classes = fixture.localClasses[0];
  const dependency = join(fixture.directory, 'external classes [#] with spaces') + '\\';
  const classPath = [classes, ...Array(500).fill(dependency)].join(delimiter);
  const temporary = join(fixture.directory, 'Java temporary [#]');
  const unrelatedDirectory = 'tmpdecafbad.tmp';
  assert.ok(classPath.length > 32767);
  await mkdir(dependency, { recursive: true });
  await mkdir(join(temporary, unrelatedDirectory), { recursive: true });
  await writeFile(fixture.manifest, classPath);
  await writeFile(source, `
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

public class ClasspathProbe {
  public static void main(String[] args) throws Exception {
    byte[] path = System.getProperty("java.class.path").getBytes(StandardCharsets.UTF_8);
    System.out.println(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(path)));
    System.out.println(args[1]);
    System.err.println("classpath probe diagnostic");
    System.exit(Integer.parseInt(args[0]));
  }
}`);
  const javac = process.env.JAVA_HOME ? join(process.env.JAVA_HOME, 'bin', 'javac.exe') : 'javac.exe';
  const compilation = spawnSync(javac, ['-d', classes, source], { encoding: 'utf8', timeout: 45_000 });
  assert.ifError(compilation.error);
  assert.equal(compilation.status, 0, compilation.stderr);

  const launcher = join(fixture.directory, 'invoke-long-classpath.ps1');
  await writeFile(launcher, [
    ". $env:CYAN_RUNTIME_TEST_HELPER",
    "$classpath = [IO.File]::ReadAllText($env:CYAN_RUNTIME_TEST_MANIFEST)",
    "$global:LASTEXITCODE = 0",
    "Invoke-RuntimeJava -cp $classpath ClasspathProbe $env:CYAN_RUNTIME_TEST_CODE 'settings with spaces\\' 2> $env:CYAN_RUNTIME_TEST_LOG",
    "exit $LASTEXITCODE",
  ].join('\n'));
  const diagnostics = join(fixture.directory, 'java.log');
  const digest = createHash('sha256').update(classPath).digest('hex');
  for (const code of [0, 29, 1]) {
    const result = spawnSync('powershell.exe', ['-NoProfile', '-NonInteractive', '-File', launcher], {
      encoding: 'utf8',
      timeout: 45_000,
      env: {
        ...process.env,
        ...(code === 1 && { JAVA_HOME: join(fixture.directory, 'missing JDK') }),
        TEMP: temporary,
        TMP: temporary,
        TMPDIR: temporary,
        CYAN_RUNTIME_TEST_HELPER: join(fixture.alias, 'scripts', 'runtime-classpath.ps1'),
        CYAN_RUNTIME_TEST_MANIFEST: fixture.manifest,
        CYAN_RUNTIME_TEST_CODE: String(code),
        CYAN_RUNTIME_TEST_LOG: diagnostics,
      },
    });
    assert.ifError(result.error);
    assert.equal(result.status, code, result.stderr);
    const temporaryEntries = await readdir(temporary, { withFileTypes: true });
    // GetTempFileName uses tmp<hex>.tmp on Windows PowerShell.
    const argumentFiles = temporaryEntries
      .filter(entry => entry.isFile() && /^tmp[0-9a-f]+\.tmp$/i.test(entry.name))
      .map(entry => entry.name);
    assert.deepEqual(argumentFiles, []);
    assert.ok(temporaryEntries.some(entry => entry.isDirectory() && entry.name === unrelatedDirectory));
    if (code === 1) {
      assert.equal(result.stdout, '');
    } else {
      assert.deepEqual(result.stdout.trim().split(/\r?\n/), [digest, 'settings with spaces\\']);
      assert.match((await readFile(diagnostics, 'utf8')).replaceAll('\0', ''), /classpath probe diagnostic/);
    }
  }

  const nodeLauncher = join(fixture.directory, 'invoke-long-classpath.mjs');
  const nodeHelper = pathToFileURL(join(fixture.alias, 'scripts', 'runtime-classpath.mjs')).href;
  await writeFile(nodeLauncher, `
    import { readFileSync } from 'node:fs';
    import { spawnRuntimeJava } from ${JSON.stringify(nodeHelper)};
    const classPath = readFileSync(process.env.CYAN_RUNTIME_TEST_MANIFEST, 'utf8');
    const args = ['-cp', classPath, 'ClasspathProbe', process.argv[2], 'settings with spaces\\\\'];
    const child = spawnRuntimeJava(args, { stdio: 'inherit', windowsHide: true });
    child.on('error', error => { console.error(error.code); process.exitCode = 1; });
    child.on('exit', code => { process.exitCode = code ?? 1; });
  `);
  for (const code of [0, 29, 1]) {
    const result = spawnSync(process.execPath, [nodeLauncher, String(code)], {
      encoding: 'utf8',
      timeout: 45_000,
      env: {
        ...process.env,
        ...(code === 1 && { JAVA_HOME: join(fixture.directory, 'missing JDK') }),
        TEMP: temporary,
        TMP: temporary,
        TMPDIR: temporary,
        CYAN_RUNTIME_TEST_MANIFEST: fixture.manifest,
      },
    });
    assert.ifError(result.error);
    assert.equal(result.status, code, result.stderr);
    const temporaryEntries = await readdir(temporary);
    assert.ok(temporaryEntries.includes(unrelatedDirectory));
    assert.deepEqual(temporaryEntries.filter(name => name.startsWith('cyan-runtime-java-')), []);
    if (code === 1) {
      assert.equal(result.stdout, '');
      assert.match(result.stderr, /ENOENT/);
    } else {
      assert.deepEqual(result.stdout.trim().split(/\r?\n/), [digest, 'settings with spaces\\']);
      assert.match(result.stderr, /classpath probe diagnostic/);
    }
  }
});
