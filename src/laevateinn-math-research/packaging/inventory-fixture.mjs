// Only the public notices have pinned bytes. Use path names for all synthetic release binaries.
import { createHash } from 'node:crypto';
import { readFile } from 'node:fs/promises';

const catalog = await readFile(new URL('supplemental-licenses/SOURCES.json', import.meta.url), 'utf8');
export const supplemental = JSON.parse(catalog);
const notices = new Map([['licenses/supplemental/SOURCES.json', catalog]]);
const gplText = 'licenses/GPL-3.0.txt';
notices.set(gplText, await readFile(new URL(gplText, import.meta.url), 'utf8'));
for (const [artifact, record] of Object.entries(supplemental)) {
  for (const name of Object.keys(record.files)) {
    const source = new URL(`supplemental-licenses/${artifact}/${name}`, import.meta.url);
    notices.set(`licenses/supplemental/${artifact}/${name}`, await readFile(source, 'utf8'));
  }
}
export const contents = name => notices.get(name) ?? name;
export const row = name => createHash('sha256').update(contents(name)).digest('hex') + '  ' + name;
