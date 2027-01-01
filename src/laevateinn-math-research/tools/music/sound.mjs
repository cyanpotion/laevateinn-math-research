/**
 * Adapter for a Sound-enabled host. A call submits exactly one selected segment.
 * The host owns receipts, status checks and private WAV + continuation downloads.
 * No authentication tokens, private continuation data or network endpoints live here.
 */
export function plan(score) {
  const rows = [];
  for (const [piece, { segments }] of Object.entries(score)) {
    let previous;
    for (const [id, { seconds, caption }] of Object.entries(segments ?? {})) {
      if (!Number.isFinite(seconds) || seconds <= 0 || seconds + (previous?.seconds ?? 0) > 180) {
        throw new RangeError(`Check the duration of ${id} and its preceding segment`);
      }
      if (!caption?.description || rows.some(row => row.id === id)) throw new Error(`Invalid segment ${id}`);
      const tool = previous ? "mcp__codex_apps__sound_extend_audio" : "mcp__codex_apps__sound_generate_audio";
      rows.push({ piece, id, previous: previous?.id, tool, input: { seconds, caption } });
      previous = { id, seconds };
    }
  }
  return rows;
}

export function submitSegment(tools, score, id, continuations = {}) {
  const row = plan(score).find(entry => entry.id === id);
  if (!row) throw new RangeError(`Unknown segment ${id}`);
  const args = { ...row.input };
  if (row.previous) {
    const file = continuations[row.previous];
    if (!file || !/^(?:[A-Za-z]:[\\/]|\/).+\.dat$/.test(file)) {
      throw new Error(`Expected private continuation path for ${row.previous}`);
    }
    args.source_state = file;
  }
  if (typeof tools[row.tool] !== 'function') throw new Error('Sound is unavailable in this host');
  return tools[row.tool](args);
}
