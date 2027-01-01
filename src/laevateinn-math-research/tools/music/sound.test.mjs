import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import { plan, submitSegment } from "./sound.mjs";

const score = JSON.parse(readFileSync(new URL("./score.json", import.meta.url), "utf8"));
test("all recorded prompts are valid single submissions and link only within their piece", () => {
  const requests = plan(score);
  assert.equal(requests.length, 25);
  const calls = [];
  const tools = {
    mcp__codex_apps__sound_generate_audio: args => calls.push(["new", args]),
    mcp__codex_apps__sound_extend_audio: args => calls.push(["extend", args]),
  };
  const privateFiles = {};
  for (const row of requests) {
    const key = row.id;
    const part = key.at(-1);
    const parent = part === "a" ? undefined : key.slice(0, 2) + (part === "b" ? "a" : "b");
    assert.equal(row.previous, parent);
    if (parent) assert.throws(() => submitSegment(tools, score, key), /continuation/);
    submitSegment(tools, score, key, privateFiles);
    const [kind, request] = calls.at(-1);
    assert.equal(kind, parent ? "extend" : "new");
    assert.equal(request.source_state, parent && privateFiles[parent]);
    assert.equal(request.seconds, score[row.piece].segments[key].seconds);
    assert.ok(request.caption.description);
    privateFiles[key] = "/private/" + key + ".dat";
  }
  assert.equal(calls.length, requests.length);
  assert.throws(() => submitSegment(tools, score, "bad"), /Unknown segment/);
});
