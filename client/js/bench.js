'use strict';
/*
 * Performance evaluation from a real phone.
 *
 * For each test configuration (protocol x encryption):
 *   1. latency: send N messages one after another to my own direct chat and time
 *      send -> my copy comes back from the server (includes encrypt + decrypt when on);
 *   2. throughput: send N messages at once and time until all came back;
 *   3. size: bytes one message takes on the wire in that protocol;
 *   4. crypto cost: time to encrypt + decrypt one message on this phone (no network).
 */

const $ = (s) => document.querySelector(s);
const results = [];

function log(text) {
  $('#log').textContent += text + '\n';
}

function withTimeout(promise, ms, what) {
  return Promise.race([promise, new Promise((_, reject) => setTimeout(() => reject(new Error('timeout: ' + what)), ms))]);
}

function stats(values) {
  const s = [...values].sort((a, b) => a - b);
  const pct = (p) => s[Math.min(s.length - 1, Math.max(0, Math.ceil(p / 100 * s.length) - 1))];
  return {
    avg: s.reduce((a, b) => a + b, 0) / s.length,
    p50: pct(50), p95: pct(95), min: s[0], max: s[s.length - 1],
  };
}

async function runTest(protocol, encrypted) {
  const base = $('#name').value.trim() || 'bench';
  const user = ('bench_' + base).slice(0, 20);
  if (!USER_RE.test(user)) throw new Error('name: letters, digits, _ or - only');
  const n = Math.max(10, parseInt($('#count').value, 10) || 100);
  const size = Math.max(1, parseInt($('#size').value, 10) || 100);
  const label = (protocol === 'cmp' ? 'CMP/WebSocket' : 'JSON/HTTP+SSE') + (encrypted ? ' + E2E' : '');
  log(`running ${label} ...`);

  // connect, skipping old history (start from the server's current seq)
  const cfg = await fetchConfig();
  const waiting = new Map(); // message id -> resolve(echo)
  let synced;
  const syncDone = new Promise((r) => { synced = r; });
  const Transport = protocol === 'json' ? HttpJsonTransport : WsCmpTransport;
  const t = new Transport({
    onMessage(m) {
      if (m.type === 'SYNC_DONE') synced();
      if (m.type === 'MSG' && waiting.has(m.id)) {
        const resolve = waiting.get(m.id);
        waiting.delete(m.id);
        resolve(m);
      }
    },
    onClose() {},
  });
  t.open({ user, lastSeq: cfg.lastSeq, epoch: cfg.epoch });
  await withTimeout(syncDone, 10000, 'connect');

  const chat = directChatId(user, user);
  const key = E2E.deriveKey(chat, 'benchmark-passphrase');
  const payload = 'x'.repeat(size);

  // one message: (encrypt) -> send -> wait for the echo -> (decrypt)
  const once = () => {
    const id = newId();
    const t0 = performance.now();
    const body = encrypted ? E2E.encrypt(key, payload) : payload;
    const msg = { type: 'MSG', id, chat, enc: encrypted, clientTs: Date.now(), body };
    const echo = new Promise((resolve) => waiting.set(id, resolve)).then((m) => {
      if (encrypted && E2E.decrypt(key, m.body) !== payload) throw new Error('decryption failed');
      return performance.now() - t0;
    });
    if (!t.send(msg)) throw new Error('not connected');
    return { echo, msg };
  };

  try {
    for (let i = 0; i < 5; i++) await withTimeout(once().echo, 5000, 'warm-up'); // warm up JIT and connections

    const rtts = [];
    let sample = null;
    for (let i = 0; i < n; i++) {
      const { echo, msg } = once();
      sample = msg;
      rtts.push(await withTimeout(echo, 5000, 'latency message ' + i));
    }

    const start = performance.now();
    const burst = [];
    for (let i = 0; i < n; i++) burst.push(once().echo);
    await withTimeout(Promise.all(burst), 30000, 'throughput burst');
    const seconds = (performance.now() - start) / 1000;

    let cryptoMs = null;
    if (encrypted) {
      const c0 = performance.now();
      for (let i = 0; i < n; i++) E2E.decrypt(key, E2E.encrypt(key, payload));
      cryptoMs = (performance.now() - c0) / n;
    }

    const s = stats(rtts);
    const row = {
      location: $('#location').value.trim() || '-',
      test: label,
      avg: s.avg, p50: s.p50, p95: s.p95, min: s.min, max: s.max,
      throughput: n / seconds,
      bytes: utf8Length(t.codec.encode(sample)),
      cryptoMs,
    };
    results.push(row);
    log(`  done: avg ${row.avg.toFixed(1)} ms, ${row.throughput.toFixed(0)} msg/s`);
    renderResults();
  } finally {
    t.close();
  }
}

function fmt(v, digits = 1) {
  return v === null || v === undefined ? '-' : v.toFixed(digits);
}

function renderResults() {
  const body = $('#results');
  body.replaceChildren();
  for (const r of results) {
    const tr = document.createElement('tr');
    for (const v of [r.location, r.test, fmt(r.avg), fmt(r.p50), fmt(r.p95), fmt(r.min), fmt(r.max),
      fmt(r.throughput, 0), String(r.bytes), fmt(r.cryptoMs, 3)]) {
      const td = document.createElement('td');
      td.textContent = v;
      tr.append(td);
    }
    body.append(tr);
  }
  const header = 'location,test,avg_ms,p50_ms,p95_ms,min_ms,max_ms,throughput_msg_s,bytes_per_msg,crypto_ms_per_msg';
  $('#csv').value = [header, ...results.map((r) => [r.location, r.test, fmt(r.avg, 2), fmt(r.p50, 2), fmt(r.p95, 2),
    fmt(r.min, 2), fmt(r.max, 2), fmt(r.throughput, 1), r.bytes, fmt(r.cryptoMs, 4)].join(','))].join('\n');
}

async function guarded(fn) {
  const buttons = document.querySelectorAll('button');
  buttons.forEach((b) => { b.disabled = true; });
  try {
    await fn();
  } catch (e) {
    log('ERROR: ' + e.message);
  } finally {
    buttons.forEach((b) => { b.disabled = false; });
  }
}

$('#run-all').onclick = () => guarded(async () => {
  for (const [p, e] of [['cmp', false], ['cmp', true], ['json', false], ['json', true]]) await runTest(p, e);
  log('all tests finished');
});
document.querySelectorAll('button[data-p]').forEach((b) => {
  b.onclick = () => guarded(() => runTest(b.dataset.p, b.dataset.e === '1'));
});
$('#copy').onclick = async () => {
  $('#csv').select();
  try {
    await navigator.clipboard.writeText($('#csv').value);
  } catch (e) {
    document.execCommand('copy');
  }
  log('CSV copied');
};
try {
  const s = JSON.parse(localStorage.getItem('chat.session'));
  if (s && s.me) $('#name').value = s.me.slice(0, 14);
} catch (e) { /* ignore */ }
