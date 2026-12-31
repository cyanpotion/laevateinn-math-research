import assert from 'node:assert/strict';
import { inflateSync } from 'node:zlib';

const PNG_SIGNATURE = Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]);

function paeth(left, up, corner) {
  const estimate = left + up - corner;
  const a = Math.abs(estimate - left), b = Math.abs(estimate - up), c = Math.abs(estimate - corner);
  if (a <= b && a <= c) return left;
  return b <= c ? up : corner;
}

function screenshotInfo(png) {
  assert.deepEqual(png.subarray(0, 8), PNG_SIGNATURE);
  assert.equal(png[24], 8);
  assert.ok(png[25] === 2 || png[25] === 6);
  assert.equal(png[28], 0);
  const channels = png[25] === 2 ? 3 : 4;
  const width = png.readUInt32BE(16), height = png.readUInt32BE(20);
  assert.ok(width > 0 && height > 0);
  return { width, height, channels };
}

// The decoder reuses each row buffer. Consume it synchronously before advancing.
export function forEachScreenshotRow(png, visit) {
  const info = screenshotInfo(png);
  decodeRows(png, info, info.height - 1, visit);
}

function decodeRows(png, { height, width, channels }, lastRow, visit) {
  const stride = width * channels;
  const chunks = [];
  for (let start = 8; start < png.length;) {
    const length = png.readUInt32BE(start);
    if (png.toString('ascii', start + 4, start + 8) === 'IDAT') {
      chunks.push(png.subarray(start + 8, start + 8 + length));
    }
    start += length + 12;
  }
  const raw = inflateSync(Buffer.concat(chunks));
  assert.equal(raw.length, height * (stride + 1));
  let previous = Buffer.alloc(stride), row = Buffer.alloc(stride);
  for (let y = 0; y <= lastRow; y++) {
    const start = y * (stride + 1);
    const filter = raw[start];
    assert.ok(filter >= 0 && filter <= 4);
    if (filter === 0) {
      raw.copy(row, 0, start + 1, start + 1 + stride);
    } else {
      for (let x = 0; x < stride; x++) {
        const left = x < channels ? 0 : row[x - channels];
        const corner = x < channels ? 0 : previous[x - channels];
        let prediction = 0;
        if (filter === 1) prediction = left;
        if (filter === 2) prediction = previous[x];
        if (filter === 3) prediction = (left + previous[x]) >> 1;
        if (filter === 4) prediction = paeth(left, previous[x], corner);
        row[x] = raw[start + 1 + x] + prediction;
      }
    }
    visit(row, y, channels);
    [row, previous] = [previous, row];
  }
}

export function sampleScreenshotColors(png, viewport, points) {
  const info = screenshotInfo(png);
  const { width, height, channels } = info;
  const targets = new Map();
  let lastRow = -1;
  points.forEach(({ x, y }, index) => {
    const column = Math.floor(x * width / viewport.width);
    const row = Math.floor(y * height / viewport.height);
    assert.ok(column >= 0 && column < width && row >= 0 && row < height);
    const samples = targets.get(row) ?? [];
    samples.push({ column: column * channels, index });
    targets.set(row, samples);
    lastRow = Math.max(lastRow, row);
  });

  const colors = new Array(points.length);
  decodeRows(png, info, lastRow, (row, y) => {
    const samples = targets.get(y);
    if (samples) {
      for (const { column, index } of samples) {
        colors[index] = [...row.subarray(column, column + 3)];
      }
    }
  });
  return colors;
}
