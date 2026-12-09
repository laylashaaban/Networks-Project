'use strict';

const PING_EVERY_MS = 3000;
const SILENCE_LIMIT_MS = 9000;

function startHeartbeat(t) {
  t.lastHeard = Date.now();
  return setInterval(() => {
    if (Date.now() - t.lastHeard > SILENCE_LIMIT_MS) {
      t.close();
      t.finished();
      return;
    }
    t.send({ type: 'PING' });
  }, PING_EVERY_MS);
}

async function fetchConfig() {
  const res = await fetch('/api/config', { cache: 'no-store' });
  if (!res.ok) throw new Error('config ' + res.status);
  return res.json();
}

class WsCmpTransport {
  constructor(handlers) {
    this.h = handlers;
    this.label = 'CMP / WebSocket';
    this.codec = CMP;
    this.ws = null;
    this.done = false;
  }

  async open(hello) {
    try {
      const cfg = await fetchConfig();
      if (this.done) return;
      const scheme = location.protocol === 'https:' ? 'wss' : 'ws';
      this.ws = new WebSocket(`${scheme}://${location.hostname}:${cfg.wsPort}/chat`);
      this.beat = startHeartbeat(this);
      this.ws.onopen = () => this.ws.send(CMP.encode({ type: 'HELLO', ...hello }));
      this.ws.onmessage = (event) => {
        this.lastHeard = Date.now();
        let msg;
        try {
          msg = CMP.decode(event.data);
        } catch (err) {
          console.warn('bad CMP from server', err);
          return;
        }
        this.h.onMessage(msg);
      };
      this.ws.onclose = () => this.finished();
    } catch (err) {
      this.finished();
    }
  }

  send(msg) {
    if (!this.ws || this.ws.readyState !== WebSocket.OPEN) return false;
    this.ws.send(CMP.encode(msg));
    return true;
  }

  close() {
    clearInterval(this.beat);
    this.done = true;
    if (this.ws) this.ws.close();
  }

  finished() {
    clearInterval(this.beat);
    if (this.closedOnce) return;
    this.closedOnce = true;
    this.h.onClose();
  }
}

class HttpJsonTransport {
  constructor(handlers) {
    this.h = handlers;
    this.label = 'JSON / HTTP + SSE';
    this.codec = JSONP;
    this.sid = null;
    this.done = false;
  }

  open(hello) {
    const query = new URLSearchParams({ user: hello.user, lastSeq: hello.lastSeq || 0, epoch: hello.epoch || '' });
    this.es = new EventSource('/api/events?' + query);
    this.beat = startHeartbeat(this);
    this.es.onmessage = (event) => {
      this.lastHeard = Date.now();
      let msg;
      try {
        msg = JSONP.decode(event.data);
      } catch (err) {
        console.warn('bad JSON from server', err);
        return;
      }
      if (msg.type === 'WELCOME') this.sid = msg.sid;
      this.h.onMessage(msg);
    };

    this.es.onerror = () => {
      this.es.close();
      this.finished();
    };
  }

  send(msg) {
    if (!this.sid || this.done) return false;
    fetch('/api/send?sid=' + encodeURIComponent(this.sid), {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSONP.encode(msg),
    }).then((res) => {
      if (res.status === 410) { 
        this.close();
        this.finished();
      }
    }).catch(() => { });
    return true;
  }

  close() {
    clearInterval(this.beat);
    this.done = true;
    if (this.es) this.es.close();
  }

  finished() {
    clearInterval(this.beat);
    if (this.closedOnce) return;
    this.closedOnce = true;
    this.h.onClose();
  }
}
