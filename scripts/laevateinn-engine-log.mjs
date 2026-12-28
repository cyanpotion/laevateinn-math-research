import { writeFile } from 'node:fs/promises';

// Capture through shutdown, including a failed quit or a cleanup assertion.
export async function withEngineLog(engine, file, limit, run, env = process.env) {
  let tail = '';
  for (const stream of [engine.stdout, engine.stderr]) {
    stream.setEncoding('utf8');
    stream.on('data', chunk => { tail = (tail + chunk).slice(-limit); });
  }
  let result;
  try {
    result = await run(() => tail);
  } catch (error) {
    // A full volume must not mask the original test failure.
    await writeFile(file, tail, { flag: 'wx' }).catch(reason =>
      console.warn('Could not save failed engine log', file, reason.code));
    throw error;
  }
  if (env.LAEVATEINN_KEEP_LOGS === '1') await writeFile(file, tail, { flag: 'wx' });
  return result;
}
