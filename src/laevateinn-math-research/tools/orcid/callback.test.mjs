// Run with node --test tools/orcid/callback.test.mjs. No browser or listening port required.
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { runInNewContext } from 'node:vm';

const html = readFileSync(new URL('./callback.html', import.meta.url), 'utf8').replaceAll('\r\n', '\n');
const script = html.match(/<script>([\s\S]*?)<\/script>/)[1];
const style = html.match(/<style>([\s\S]*?)<\/style>/)[1];
const endpoint = 'http://127.0.0.1:49328/orcid/complete';
const callback = 'https://bridge.invalid/orcid/callback.html';
const success = '#state=example_A-b&id_token=part.one.two';

// Run the actual inline script with synthetic URL values and no host network or storage APIs.
async function visit(suffix, { status = 200, blocked, framed, insecure, locked } = {}) {
  const base = insecure ? callback.replace('https:', 'http:') : callback;
  const location = new URL(base + suffix);
  const window = {};
  window.top = framed ? {} : window;
  const events = [];
  const requests = [];
  const page = {};
  const history = {
    replaceState(state, title, url) {
      events.push(['clear', state, title, url]);
      if (locked) throw new Error('Unavailable history');
      location.href = url;
    }
  };
  await runInNewContext(script, {
    window, location, history, URLSearchParams,
    document: { documentElement: { dataset: page } },
    console: new Proxy({}, { get: () => () => events.push('console') }),
    async fetch(url, options) {
      events.push(['post', location.href, page.result]);
      requests.push({ url, ...options, headers: { ...options.headers } });
      if (blocked) throw new Error('Untrusted network detail');
      return { status };
    }
  });
  assert.deepEqual(events, [
    ['clear', null, '', base],
    ...(requests.length ? [['post', base, 'waiting']] : [])
  ]);
  assert.equal(Object.keys(page).join(), 'result');
  assert.ok(html.includes('id="' + page.result + '"'));
  return { result: page.result, requests };
}

function post(body) {
  return {
    url: endpoint, method: 'POST', mode: 'cors', targetAddressSpace: 'loopback',
    credentials: 'omit', redirect: 'error', cache: 'no-store', referrerPolicy: 'no-referrer',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' }, body
  };
}

test('the CSP allows only the two pinned inline blocks and the one local destination', () => {
  const digest = source => createHash('sha256').update(source).digest('base64');
  const policy = html.match(/http-equiv="Content-Security-Policy" content="([^"]+)"/)[1];
  assert.ok(html.indexOf(policy) < html.indexOf('<script>'));
  assert.deepEqual(policy.split('; '), [
    "default-src 'none'", "base-uri 'none'", "form-action 'none'", 'connect-src ' + endpoint,
    "script-src 'sha256-" + digest(script) + "'", "style-src 'sha256-" + digest(style) + "'"
  ]);
  assert.match(html, /<meta name="referrer" content="no-referrer">/);
  assert.doesNotMatch(html, /\b(?:src|href|action|on\w+)=|innerHTML|document\.write|localStorage|sessionStorage|\.cookie/i);
});

test('clears browser history before sending only the two selected fields', async () => {
  const extras = '&access_token=discard&name=%3Csvg%20onload%3Dalert(1)%3E&orcid=ignored&port=9999';
  assert.deepEqual(await visit('?return_to=https://ignored.invalid/' + success + extras), {
    result: 'received', requests: [post(success.slice(1))]
  });
});

test('denial never relays provider descriptions, names or extra parameters', async () => {
  for (const suffix of [
    '#state=sample&error=access_denied&error_description=untrusted',
    '?state=sample&error=access_denied',
    '?error=access_denied#state=sample'
  ]) {
    assert.deepEqual(await visit(suffix), {
      result: 'denied', requests: [post('state=sample&error=access_denied')]
    });
  }
});

test('ambiguous or incomplete results are erased without a request', async () => {
  for (const suffix of [
    '', '#state=sample&access_token=discard', '#id_token=part.one.two',
    '#state=&id_token=part.one.two', '#state=sample&id_token=', '#state=sample&id_token=malformed',
    '?state=sample&id_token=part.one.two', '?state=sample#id_token=part.one.two',
    '?state=sample' + success, '?id_token=part.one.two' + success,
    success + '&state=example_A-b', success + '&id%5Ftoken=part.one.two',
    success + '&error=access_denied', '?error=access_denied' + success,
    '?error=access_denied#state=sample&error=access_denied',
    '#state=sample&error=unexpected', '#error=access_denied', '#state=sample%26other&error=access_denied'
  ]) {
    assert.deepEqual(await visit(suffix), { result: 'invalid', requests: [] });
  }
  for (const options of [{ framed: true }, { insecure: true }, { locked: true }]) {
    assert.deepEqual(await visit(success, options), { result: 'invalid', requests: [] });
  }
});

test('only HTTP 200 reports delivery and no transport failure retries the POST', async () => {
  for (const status of [201, 204, 302, 400, 403, 500]) {
    assert.deepEqual(await visit(success, { status }), {
      result: 'rejected', requests: [post(success.slice(1))]
    });
  }
  assert.deepEqual(await visit(success, { blocked: true }), {
    result: 'offline', requests: [post(success.slice(1))]
  });
  assert.equal((await visit('#state=sample&error=access_denied', { status: 403 })).result, 'rejected');
});
