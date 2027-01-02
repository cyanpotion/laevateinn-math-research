import assert from 'node:assert/strict';

export function readGameVersion(settings) {
  const matches = [...settings.matchAll(/^\s*gameVersion=(\d+\.\d+\.\d+)\s*$/gm)];
  assert.equal(matches.length, 1, 'Expected one game version in packaged settings');
  return matches[0][1];
}

export function checkUpgradePair(before, after) {
  // Resource-only and packaging releases can legitimately have identical app JARs.
  assert.notEqual(before.manifest, after.manifest, 'Expected distinct verified distributions');
  const older = before.version.split('.').map(Number);
  const newer = after.version.split('.').map(Number);
  const first = older.findIndex((value, i) => value !== newer[i]);
  assert.ok(first >= 0 && older[first] < newer[first], 'Expected increasing public game versions');
}
