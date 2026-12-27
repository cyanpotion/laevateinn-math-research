import assert from 'node:assert/strict';

const streamKey = 'com.xenoamess.cyan-potion/eventStreamId';
const nextKey = 'com.xenoamess.cyan-potion/nextRequestSequence';
const started = 'The game thread already started the request; check engine state or events before retrying';

// Initial Git setup and the first PDF commit can outlive the bridge's command deadline.
// Read the receipt on the game thread after the write. Never submit another write.
export async function verifyPaperCommand(client, name, args) {
  const { _meta } = await client.tool('engine_events');
  const streamId = _meta?.[streamKey];
  const sequence = _meta?.[nextKey];
  assert.ok(typeof streamId === 'string' && streamId && Number.isSafeInteger(sequence) && sequence > 0);
  let result;
  try {
    result = await client.command(name, args, { streamId, sequence });
  } catch (error) {
    if (error.message !== started) throw error;
    const history = await client.tool('engine_events');
    assert.equal(history._meta?.[streamKey], streamId, 'Game session changed while checking the write');
    const matches = history.structuredContent.data.filter(({ requestId }) =>
      requestId?.streamId === streamId && requestId.sequence === sequence);
    assert.equal(matches.length, 1, 'Expected one receipt for the timed-out write');
    assert.equal(matches[0].command, name);
    assert.deepEqual(matches[0].arguments, args);
    result = matches[0].result;
    console.warn('Checked late game receipt for', name, sequence);
  }
  assert.equal(result.ok, true, name);
}
