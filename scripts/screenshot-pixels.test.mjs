import assert from 'node:assert/strict';
import test from 'node:test';
import { forEachScreenshotRow, sampleScreenshotColors } from './screenshot-pixels.mjs';

const fixtures = {
  RGB: 'iVBORw0KGgoAAAANSUhEUgAAAAQAAAAECAIAAAAmkwkpAAAAE0lEQVR4XmP4z4AJ/oMhJoCKAQCQowT8Yv2PQQAAAABJRU5ErkJggg==',
  RGBA: 'iVBORw0KGgoAAAANSUhEUgAAAAQAAAAECAYAAACp8Z5+AAAAHElEQVR4XmP4z8AARNjAf4b/QDQTXRgG/sO1AQBEDgiSx6sDngAAAABJRU5ErkJggg==',
};

for (const [format, encoded] of Object.entries(fixtures)) {
  test(`decodes every ${format} row, including the last pixels`, () => {
    const png = Buffer.from(encoded, 'base64');
    const rows = [];
    forEachScreenshotRow(png, (row, y, channels) => {
      assert.equal(y, rows.length);
      assert.equal(channels, format.length);
      assert.equal(row.length, 4 * channels);
      rows.push(Buffer.from(row));
    });
    assert.equal(rows.length, 4);
    assert.deepEqual([...rows[3].subarray(format.length, format.length + 3)], [0, 0, 255]);
    assert.deepEqual([...rows[1].subarray(3 * format.length, 3 * format.length + 3)], [255, 0, 255]);
  });

  test(`samples scaled ${format} coordinates in request order`, () => {
    const png = Buffer.from(encoded, 'base64');
    const viewport = { width: 8, height: 8 };
    const points = [
      { x: 2, y: 6 },
      { x: 0, y: 0 },
      { x: 6, y: 2 },
      { x: 4, y: 2 },
    ];
    assert.deepEqual(sampleScreenshotColors(png, viewport, points), [
      [0, 0, 255],
      [255, 0, 0],
      [255, 0, 255],
      [0, 255, 0],
    ]);
  });
}

test('reconstructs filtered rows that depend on an unfiltered previous row', () => {
  const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAIAAAAFCAYAAABvsz2cAAAAOElEQVR4nAEtANL/AAMMWKBkAv8FAfoIWp9qW8drAgcCs/8rq/P0A8gAeUxXA7tSBDd7wXkFw0nvdhMRxmHAFssAAAAASUVORK5CYII=', 'base64');
  const points = [{ x: 1, y: 4 }, { x: 0, y: 0 }, { x: 1, y: 1 }, { x: 0, y: 2 }, { x: 1, y: 3 }];
  assert.deepEqual(sampleScreenshotColors(png, { width: 2, height: 5 }, points), [
    [7, 67, 77],
    [3, 12, 88],
    [100, 99, 33],
    [1, 10, 13],
    [2, 12, 4],
  ]);
});
