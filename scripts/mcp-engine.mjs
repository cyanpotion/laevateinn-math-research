import { resolve } from 'node:path';
import { root, runtimeClassPath, spawnRuntimeJava } from './runtime-classpath.mjs';

function reportLaunchFailure(error, hint = '') {
  console.error(`Cannot start engine MCP: ${error.message}${hint}`);
  process.exitCode = 1;
}

try {
  const cp = runtimeClassPath('engine-mcp');
  const session = resolve(root, process.argv[2] || 'src/laevateinn-math-research/target/automation-session.json');
  const child = spawnRuntimeJava(['-cp', cp, 'com.xenoamess.cyan_potion.mcp.McpServer', session],
    { cwd: root, windowsHide: true, stdio: 'inherit' });
  child.on('error', error => {
    const hint = error.code === 'ENOENT' ? '. Check JAVA_HOME or put java on PATH.' : '';
    reportLaunchFailure(error, hint);
  });
  child.on('exit', code => { process.exitCode = code ?? 1; });
  for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => child.kill());
} catch (error) {
  reportLaunchFailure(error);
}
