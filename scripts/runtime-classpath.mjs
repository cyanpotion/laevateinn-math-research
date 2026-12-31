import { execFileSync, spawn } from 'node:child_process';
import { existsSync, mkdtempSync, readFileSync, realpathSync, rmdirSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { basename, delimiter, dirname, extname, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

export const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
export const engineRoot = resolve(root, 'engine/cyan_potion');

export function runtimeModuleTarget(module) {
  const engineModule = resolve(engineRoot, 'src', module);
  const source = existsSync(resolve(engineModule, 'pom.xml')) ? engineModule : resolve(root, 'src', module);
  return resolve(source, 'target');
}

export function runtimeJavaCommand() {
  const binary = process.platform === 'win32' ? 'java.exe' : 'java';
  const projectJava = resolve(root, '.jdk', 'temurin-25', 'bin', binary);
  if (existsSync(projectJava)) return projectJava;
  const javaHome = process.env.JAVA_HOME;
  if (!javaHome) return 'java';
  return resolve(root, javaHome, 'bin', binary);
}

export function runtimeWindowJvmOptions(headless = false) {
  return process.platform === 'darwin' && !headless ? ['-XstartOnFirstThread', '-Djava.awt.headless=true'] : [];
}

function windowsJavaClassPathBytes(classPath) {
  const powershell = process.env.SystemRoot
    ? resolve(process.env.SystemRoot, 'System32/WindowsPowerShell/v1.0/powershell.exe')
    : 'powershell.exe';
  // The Windows Java launcher reads argument files in the system code page.
  const encode = `
    $ErrorActionPreference = 'Stop'
    $inputStream = [IO.StreamReader]::new([Console]::OpenStandardInput(), [Text.Encoding]::UTF8)
    $encoding = [Text.Encoding]::Default.Clone()
    $encoding.EncoderFallback = [Text.EncoderFallback]::ExceptionFallback
    $bytes = $encoding.GetBytes($inputStream.ReadToEnd())
    [Console]::OpenStandardOutput().Write($bytes, 0, $bytes.Length)
  `;
  const bytes = execFileSync(powershell, ['-NoProfile', '-NonInteractive', '-Command', encode], {
    input: classPath, windowsHide: true,
  });
  // Escape bytes so a multibyte character ending in 0x5c is preserved too.
  const quoted = '"' + bytes.toString('latin1').replaceAll('\\', '\\\\').replaceAll('"', '\\"') + '"';
  return Buffer.from(quoted, 'latin1');
}

export function spawnRuntimeJava(args, options) {
  const java = runtimeJavaCommand();
  const classPathIndex = args.indexOf('-cp') + 1;
  // Allow space for executable quoting and argument escaping within the Win32 limit.
  if (process.platform !== 'win32' || !classPathIndex || classPathIndex >= args.length ||
      java.length + args.join(' ').length < 30000) {
    return spawn(java, args, options);
  }

  const classPathBytes = windowsJavaClassPathBytes(args[classPathIndex]);
  const directory = mkdtempSync(resolve(tmpdir(), 'cyan-runtime-java-'));
  const argumentFile = resolve(directory, 'classpath.args');
  function cleanup() {
    try {
      rmSync(argumentFile, { force: true });
      rmdirSync(directory);
    } catch (error) {
      process.emitWarning(error);
    }
  }
  try {
    writeFileSync(argumentFile, classPathBytes);
    const launchArgs = [...args];
    launchArgs[classPathIndex] = '@' + argumentFile;
    const child = spawn(java, launchArgs, options);
    child.once('close', cleanup);
    return child;
  } catch (error) {
    cleanup();
    throw error;
  }
}

function directoryKey(directory, directoryKeys) {
  const cached = directoryKeys.get(directory);
  if (cached !== undefined) return cached;
  let path;
  try {
    path = realpathSync(directory);
  } catch (error) {
    if (error.code !== 'ENOENT' && error.code !== 'ENOTDIR') throw error;
    path = directory;
  }
  const key = process.platform === 'win32' ? path.toLowerCase() : path;
  directoryKeys.set(directory, key);
  return key;
}

function readOptionalClasspath(path) {
  try {
    return readFileSync(path, 'utf8').trim();
  } catch (error) {
    if (error.code === 'ENOENT' || error.code === 'ENOTDIR') return undefined;
    throw error;
  }
}

function externalRuntimeInputs(classpath, directoryKeys) {
  const sourceRoots = [root, engineRoot].map(repo => directoryKey(resolve(repo, 'src'), directoryKeys));
  const inputs = [];
  for (const entry of classpath.split(delimiter)) {
    if (!entry) continue;
    const artifact = resolve(root, entry);
    if (basename(artifact) === 'classes' || extname(artifact).toLowerCase() === '.jar') {
      const target = directoryKey(dirname(artifact), directoryKeys);
      if (basename(target) === 'target' && sourceRoots.includes(dirname(dirname(target)))) continue;
    }
    inputs.push(process.platform === 'win32' ? artifact.toLowerCase() : artifact);
  }
  return inputs.join(delimiter);
}

function classpathMatches(recorded, current, directoryKeys) {
  return recorded === current ||
    externalRuntimeInputs(recorded, directoryKeys) === externalRuntimeInputs(current, directoryKeys);
}

function verifyRuntimeInputs(module, localModules, dependencies, directoryKeys) {
  if (localModules.length === 0) return;
  const target = runtimeModuleTarget(module);
  const records = resolve(target, 'runtime-classpath-inputs');
  const recorded = readOptionalClasspath(resolve(records, relative(root, target), 'runtime-classpath.txt'));
  if (recorded === undefined || !classpathMatches(recorded, dependencies, directoryKeys)) return;

  for (const name of localModules) {
    const localTarget = runtimeModuleTarget(name);
    const expected = readOptionalClasspath(resolve(records, relative(root, localTarget), 'runtime-classpath-input.txt'));
    if (expected === undefined) continue;
    const current = readOptionalClasspath(resolve(localTarget, 'runtime-classpath-input.txt'));
    if (current !== undefined && !classpathMatches(expected, current, directoryKeys)) {
      throw new Error(`Runtime dependencies for ${name} changed after ${module} was built. Rebuild ${module} with its dependencies.`);
    }
  }
}

export function runtimeClassPath(module, ...localModules) {
  const manifest = resolve(runtimeModuleTarget(module), 'runtime-classpath.txt');
  let dependencies;
  try {
    dependencies = readFileSync(manifest, 'utf8').trim();
  } catch (error) {
    if (error.code !== 'ENOENT') throw error;
    throw new Error(`Missing ${manifest}. Run the game's build script first.`, { cause: error });
  }
  const targets = [module, ...localModules].map(runtimeModuleTarget);
  const entries = targets.map(target => resolve(target, 'classes'));
  for (const classes of entries) {
    if (!statSync(classes, { throwIfNoEntry: false })?.isDirectory()) {
      throw new Error(`Missing ${classes}. Run the game's build script first.`);
    }
  }
  const directoryKeys = new Map();
  verifyRuntimeInputs(module, localModules, dependencies, directoryKeys);
  const localTargets = new Set(targets.map(target => directoryKey(target, directoryKeys)));
  const localClasses = new Set(entries.map(classes => directoryKey(classes, directoryKeys)));
  for (const entry of dependencies.split(delimiter)) {
    if (!entry) continue;
    const dependency = resolve(root, entry);
    if (extname(dependency).toLowerCase() === '.jar') {
      if (localTargets.has(directoryKey(dirname(dependency), directoryKeys))) continue;
    } else if (localClasses.has(directoryKey(dependency, directoryKeys))) {
      continue;
    }
    if (!existsSync(dependency)) throw new Error(`Missing runtime dependency ${dependency}. Rebuild the game first.`);
    entries.push(dependency);
  }
  return entries.join(delimiter);
}
