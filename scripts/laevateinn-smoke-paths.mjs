import { existsSync } from 'node:fs';
import { mkdir, mkdtemp } from 'node:fs/promises';
import path from 'node:path';
import { root } from './runtime-classpath.mjs';

// An explicit --artifacts-dir keeps the entire run together, including existing runs on other drives.
export function smokeTarget(name, output, { paths = path, workspace = root, hasZ } = {}) {
  if (output === undefined) {
    const useZ = paths === path.win32 && (hasZ ?? existsSync('Z:/'));
    const base = useZ ? 'Z:/cyan_potion/tmp' : paths.join(workspace, 'target/tmp');
    output = paths.join(base, name);
  }
  const target = paths.resolve(output);
  const below = parent => {
    const relative = paths.relative(parent, target);
    return relative && !paths.isAbsolute(relative) && relative !== '..' && !relative.startsWith('..' + paths.sep);
  };
  // DesktopPaths disallows automation profiles anywhere below the source game's default home.
  const game = paths.join(workspace, 'src/laevateinn-math-research');
  if (!paths.relative(game, target) || below(game)) {
    throw new Error('Choose an artifacts subdirectory outside src/laevateinn-math-research.');
  }
  const inProjectDirectory = paths === path.win32 && /^[a-z]:\\cyan_potion\\.+/i.test(target);
  if (!below(workspace) && !inProjectDirectory) {
    throw new Error('Choose an artifacts subdirectory in the workspace or under <drive>:\\cyan_potion.');
  }
  return target;
}

export async function createSmokeRun(target, prefix, headless = false) {
  await mkdir(target, { recursive: true });
  const directory = await mkdtemp(path.join(target, prefix));
  console.log('Artifacts ' + directory);
  const jvm = await setSmokeEnvironment(directory, headless);
  return { directory, jvm };
}

// The game, MCP adapter, its JVM and the Windows classpath helper all inherit this environment.
export async function setSmokeEnvironment(directory, headless = false, env = process.env) {
  const temp = path.join(directory, 'tmp');
  const user = path.join(directory, 'user-home');
  const fonts = path.join(directory, 'fontcache');
  const roaming = path.join(user, 'AppData', 'Roaming');
  const local = path.join(user, 'AppData', 'Local');
  const cache = path.join(user, '.cache');
  for (const dir of [temp, fonts, roaming, local, cache]) await mkdir(dir, { recursive: true });
  const jvm = ['-Djava.io.tmpdir=' + temp, '-Duser.home=' + user, '-Dpdfbox.fontcache=' + fonts];
  if (headless) jvm.push('-Djava.awt.headless=true');
  const overrides = {
    TEMP: temp, TMP: temp, TMPDIR: temp, USERPROFILE: user, HOME: user, CODEX_HOME: path.join(user, '.codex'),
    APPDATA: roaming, LOCALAPPDATA: local, XDG_CACHE_HOME: cache,
    JAVA_TOOL_OPTIONS: jvm.map(option => '"' + option + '"').join(' '),
  };
  // Windows workers have case-sensitive copies of process.env. Remove differently cased duplicates.
  const replaced = new Set([...Object.keys(overrides), 'JDK_JAVA_OPTIONS', '_JAVA_OPTIONS', 'OPENAI_API_KEY', 'CODEX_API_KEY']);
  for (const key of Object.keys(env)) if (replaced.has(key.toUpperCase())) delete env[key];
  Object.assign(env, overrides);
  return jvm;
}
