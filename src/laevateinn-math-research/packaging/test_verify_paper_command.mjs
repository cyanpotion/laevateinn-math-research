import assert from 'node:assert/strict';
import test from 'node:test';
import { verifyPaperCommand } from './verify-paper-command.mjs';

const started = 'The game thread already started the request; check engine state or events before retrying';
const requestId = { streamId: 'current', sequence: 2 };
const args = { id: 'start' };
const receipt = { command: 'press', arguments: args, requestId, result: { ok: true } };

function probe(events, message = started, stream = 'current') {
  let reads = 0;
  let writes = 0;
  const client = {
    async tool(tool) {
      assert.equal(tool, 'engine_events');
      return {
        _meta: {
          'com.xenoamess.cyan-potion/eventStreamId': ++reads === 1 ? 'current' : stream,
          'com.xenoamess.cyan-potion/nextRequestSequence': reads + 1,
        },
        structuredContent: { data: reads === 1 ? [] : events },
      };
    },
    async command(name, input, id) {
      writes++;
      assert.deepEqual([name, input, id], ['press', args, requestId]);
      if (message) throw new Error(message);
      return { ok: true };
    },
  };
  return { run: () => verifyPaperCommand(client, 'press', args), counts: () => [writes, reads] };
}

test('immediate success and unrelated errors do not trigger a receipt lookup', async () => {
  const direct = probe([], null);
  await direct.run();
  assert.deepEqual(direct.counts(), [1, 1]);
  const denied = probe([receipt], 'action unavailable');
  await assert.rejects(denied.run(), /action unavailable/);
  assert.deepEqual(denied.counts(), [1, 1]);
});

test('a late write is reconciled once without repeating the action', async () => {
  const late = probe([{ ...receipt, requestId: undefined }, receipt]);
  await late.run();
  assert.deepEqual(late.counts(), [1, 2]);
});

test('stale, missing, duplicate, conflicting or failed receipts cannot pass', async () => {
  for (const scenario of [
    probe([receipt], started, 'other'), probe([]), probe([receipt, receipt]),
    probe([{ ...receipt, requestId: { ...requestId, sequence: 1 } }]),
    probe([{ ...receipt, requestId: { ...requestId, streamId: 'old' } }]),
    probe([{ ...receipt, command: 'save_draft' }]),
    probe([{ ...receipt, arguments: { id: 'other' } }]),
    probe([{ ...receipt, result: { ok: false } }]),
  ]) {
    await assert.rejects(scenario.run(), assert.AssertionError);
    assert.deepEqual(scenario.counts(), [1, 2]);
  }
});
