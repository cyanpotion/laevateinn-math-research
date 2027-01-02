import assert from 'node:assert/strict';
import test from 'node:test';
import { checkUpgradePair, readGameVersion } from './upgrade-pair.mjs';

test('packaging-only upgrades may reuse a JAR but must change release and manifest', () => {
  const old = {version:'0.2.9', manifest:'a', jar:'same'};
  const next = {version:'0.2.10', manifest:'b', jar:'same'};
  assert.equal(readGameVersion('  gameVersion=0.2.10\r\n  language=auto'), next.version);
  assert.doesNotThrow(() => checkUpgradePair(old, next));
  assert.throws(() => checkUpgradePair(old, {...next, manifest:'a'}));
  assert.throws(() => checkUpgradePair(old, {...next, version:old.version, jar:'other'}));
  assert.throws(() => checkUpgradePair(next, old));
  assert.throws(() => readGameVersion('gameVersion=0.2.0\ngameVersion=0.2.1'));
  assert.throws(() => readGameVersion('engineVersion=0.2.1'));
});
