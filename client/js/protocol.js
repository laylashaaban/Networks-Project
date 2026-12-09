'use strict';

const NUMBER_FIELDS = ['seq', 'ts', 'clientTs', 'lastSeq', 'count'];
const BOOL_FIELDS = ['enc', 'reset'];
const LIST_FIELDS = ['members', 'users', 'online'];

const utf8Encoder = new TextEncoder();
const utf8Decoder = new TextDecoder();

function utf8Length(s) {
  return utf8Encoder.encode(s).length;
}

function normalize(msg) {
  for (const k of NUMBER_FIELDS) if (k in msg && msg[k] !== '') msg[k] = Number(msg[k]);
  for (const k of BOOL_FIELDS) if (k in msg) msg[k] = msg[k] === true || msg[k] === 'true' || msg[k] === '1';
  for (const k of LIST_FIELDS) {
    if (k in msg && !Array.isArray(msg[k])) msg[k] = msg[k] ? String(msg[k]).split(',').filter(Boolean) : [];
  }
  return msg;
}

const CMP = {
  name: 'CMP',
  encode(msg) {
    let out = 'CMP/1 ' + msg.type + '\n';
    for (const [key, value] of Object.entries(msg)) {
      if (key === 'type' || key === 'body' || value === undefined || value === null || key.startsWith('_')) continue;
      const text = Array.isArray(value) ? value.join(',') : String(value);
      if (/[\r\n]/.test(text)) throw new Error('CMP header "' + key + '" cannot contain a newline');
      out += key + ': ' + text + '\n';
    }
    if (msg.body !== undefined && msg.body !== null) out += 'len: ' + utf8Length(msg.body) + '\n';
    out += '\n';
    if (msg.body !== undefined && msg.body !== null) out += msg.body;
    return out;
  },
  decode(text) {
    const end = text.indexOf('\n\n');
    if (end < 0) throw new Error('CMP: missing empty line after headers');
    const lines = text.slice(0, end).split('\n');
    const rest = text.slice(end + 2);
    if (!lines[0].startsWith('CMP/1 ')) throw new Error('CMP: bad start line');
    const msg = { type: lines[0].slice(6).trim() };
    let len = null;
    for (let i = 1; i < lines.length; i++) {
      const line = lines[i];
      const colon = line.indexOf(': ');
      let key, value;
      if (colon > 0) { key = line.slice(0, colon); value = line.slice(colon + 2); }
      else if (line.endsWith(':')) { key = line.slice(0, -1); value = ''; }
      else throw new Error('CMP: bad header line');
      if (key === 'len') len = parseInt(value, 10);
      else msg[key] = value;
    }
    if (len !== null) {
      if (utf8Length(rest) !== len) throw new Error('CMP: body length does not match len');
      msg.body = rest;
    } else if (rest.length) {
      throw new Error('CMP: body without len header');
    }
    return normalize(msg);
  },
};

const JSONP = {
  name: 'JSON',
  encode(msg) {
    const obj = { v: 1, type: msg.type };
    for (const [key, value] of Object.entries(msg)) {
      if (key === 'type' || value === undefined || key.startsWith('_')) continue;
      obj[key] = value;
    }
    return JSON.stringify(obj);
  },
  decode(text) {
    const obj = JSON.parse(text);
    if (!obj || obj.v !== 1 || typeof obj.type !== 'string') throw new Error('JSON: not a v1 message');
    delete obj.v;
    return normalize(obj);
  },
};

function newId() {
  const bytes = new Uint8Array(8);
  crypto.getRandomValues(bytes);
  return Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
}

const USER_RE = /^[A-Za-z0-9_-]{1,20}$/;
const GROUP_RE = /^[A-Za-z0-9_-]{1,24}$/;

function directChatId(a, b) {
  return a <= b ? `dm:${a},${b}` : `dm:${b},${a}`;
}
