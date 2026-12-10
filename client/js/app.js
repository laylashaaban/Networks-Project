'use strict';
/*
 * The chat app: state, reliability on the client side, and the user interface.
 *
 * Client-side reliability:
 *  - OUTBOX: every message I send stays in the outbox (also saved in localStorage) until the
 *    server's ACK arrives. On reconnect, or if no ACK comes within 5 s, it is sent again.
 *    The server drops repeats (same id), so retrying can never create duplicates.
 *  - LAST SEQ: I remember the highest server sequence number I have. When I (re)connect I
 *    send it in HELLO and the server replays everything I missed -> instant offline sync.
 *  - DE-DUP: messages are indexed by sender + id, so a message is never shown twice.
 */

const $ = (sel) => document.querySelector(sel);

/** localStorage can throw (private mode, full); never let that break the app. */
const storage = {
  get(key, fallback) {
    try {
      const v = localStorage.getItem(key);
      return v === null ? fallback : JSON.parse(v);
    } catch (e) {
      return fallback;
    }
  },
  set(key, value) {
    try { localStorage.setItem(key, JSON.stringify(value)); } catch (e) { /* ignore */ }
  },
  remove(key) {
    try { localStorage.removeItem(key); } catch (e) { /* ignore */ }
  },
};

const state = {
  me: null,
  protocol: 'cmp',
  transport: null,
  status: 'offline',       // offline | connecting | online
  epoch: '',
  lastSeq: 0,
  chats: new Map(),        // chat id -> { id, kind, members, messages[], byKey Map, unread, lastActivity }
  users: [],
  online: new Set(),
  current: null,           // id of the open chat
  outbox: [],              // MSG objects waiting for an ACK
  keys: {},                // chat id -> Uint8Array (end-to-end key)
  retryDelay: 1000,
  retryTimer: null,
};

// =====================================================================
//  Connection management
// =====================================================================

function login(name, protocol) {
  state.me = name;
  state.protocol = protocol;
  storage.set('chat.session', { me: name, protocol });
  // restore unsent messages and encryption keys saved on this device
  state.outbox = storage.get('chat.outbox.' + name, []);
  const savedKeys = storage.get('chat.keys.' + name, {});
  for (const [chat, hex] of Object.entries(savedKeys)) state.keys[chat] = E2E.fromHex(hex);
  for (const m of state.outbox) addLocalMessage(m);

  $('#login').classList.add('hidden');
  $('#main').classList.remove('hidden');
  $('#me-name').textContent = name;
  $('#protocol-switch').value = protocol;
  connect();
  render();
}

function logout() {
  if (state.transport) state.transport.close();
  storage.remove('chat.session');
  location.reload();
}

function connect() {
  clearTimeout(state.retryTimer);
  if (state.transport) state.transport.close();
  const Transport = state.protocol === 'json' ? HttpJsonTransport : WsCmpTransport;
  const t = new Transport({
    onMessage: (msg) => onServerMessage(t, msg),
    onClose: () => onTransportClosed(t),
  });
  state.transport = t;
  setStatus('connecting');
  t.open({ user: state.me, lastSeq: state.lastSeq, epoch: state.epoch });
}

function onTransportClosed(t) {
  if (t !== state.transport || t.handledClose) return; // an old transport, or already handled
  t.handledClose = true;
  setStatus('offline');
  state.retryTimer = setTimeout(connect, state.retryDelay);
  state.retryDelay = Math.min(state.retryDelay * 2, 8000); // back off: 1 s, 2 s, 4 s, 8 s
}

function switchProtocol(protocol) {
  state.protocol = protocol;
  storage.set('chat.session', { me: state.me, protocol });
  connect();
  toast('Switched to ' + (protocol === 'json' ? 'JSON over HTTP + SSE' : 'CMP over WebSocket'));
}

function setStatus(status) {
  state.status = status;
  const el = $('#status');
  el.className = 'status ' + status;
  el.textContent = status + (state.transport ? ' · ' + state.transport.label : '');
}

// Phones freeze background tabs; reconnect as soon as the user comes back.
document.addEventListener('visibilitychange', () => {
  if (document.visibilityState === 'visible' && state.me) {
    if (state.status === 'offline') connect();
    markRead();
  }
});
// After airplane mode the old connection may be dead without the browser noticing: always reconnect at once.
window.addEventListener('online', () => {
  if (!state.me) return;
  state.retryDelay = 1000;
  connect();
});
window.addEventListener('offline', () => {
  if (state.me && state.transport) {
    state.transport.close();
    onTransportClosed(state.transport);
  }
});

// =====================================================================
//  Messages from the server
// =====================================================================

function onServerMessage(t, msg) {
  if (t !== state.transport) return;
  switch (msg.type) {
    case 'WELCOME':
      if (msg.reset) resetHistory(); // the server restarted: our sequence numbers mean nothing now
      state.epoch = msg.epoch;
      break;
    case 'GROUP_INFO':
      onGroupInfo(msg);
      break;
    case 'MSG':
      onChatMessage(msg);
      break;
    case 'ACK':
      onAck(msg);
      break;
    case 'SYNC_DONE':
      setStatus('online');
      state.retryDelay = 1000;
      if (msg.count > 0 && state.wasConnected) toast(`Synced ${msg.count} missed message${msg.count > 1 ? 's' : ''}`);
      state.wasConnected = true;
      flushOutbox(true);
      break;
    case 'PRESENCE':
      state.users = msg.users || [];
      state.online = new Set(msg.online || []);
      break;
    case 'ERROR':
      onError(msg);
      break;
    case 'PONG': // keep-alive answer, nothing to show
      return;
    default:
      console.warn('unknown message type', msg.type);
  }
  scheduleRender();
}

function chatFor(id) {
  let c = state.chats.get(id);
  if (!c) {
    c = { id, kind: id.startsWith('g:') ? 'group' : 'dm', members: [], messages: [], byKey: new Map(), unread: 0, lastActivity: 0 };
    state.chats.set(id, c);
  }
  return c;
}

function onChatMessage(m) {
  const chat = chatFor(m.chat);
  const key = m.from + '|' + m.id;
  let entry = chat.byKey.get(key);
  if (entry) { // already shown (my own pending message, or a replay): just update it
    entry.seq = m.seq;
    entry.ts = m.ts;
    entry.status = 'sent';
  } else {
    entry = {
      key, id: m.id, from: m.from, body: m.body, enc: !!m.enc, seq: m.seq, ts: m.ts,
      status: 'sent', mine: m.from === state.me, system: m.from === '*',
    };
    chat.byKey.set(key, entry);
    chat.messages.push(entry);
    const looking = state.current === chat.id && document.visibilityState === 'visible';
    if (!entry.mine && !entry.system && !looking) chat.unread++;
  }
  chat.sorted = false;
  chat.lastActivity = Math.max(chat.lastActivity, m.ts || 0);
  if (m.from === state.me) removeFromOutbox(m.id);
  if (m.seq > state.lastSeq) state.lastSeq = m.seq;
}

function onAck(m) {
  const pending = state.outbox.find((o) => o.id === m.id);
  if (!pending) return;
  const entry = chatFor(pending.chat).byKey.get(state.me + '|' + m.id);
  if (entry) {
    entry.status = 'sent';
    entry.seq = m.seq;
    chatFor(pending.chat).sorted = false;
  }
  removeFromOutbox(m.id);
}

function onError(m) {
  toast(m.error);
  if (!m.ref) return;
  const pending = state.outbox.find((o) => o.id === m.ref);
  if (pending) { // the server refused this message: retrying will not help
    const entry = chatFor(pending.chat).byKey.get(state.me + '|' + m.ref);
    if (entry) entry.status = 'failed';
    removeFromOutbox(m.ref);
  }
}

function onGroupInfo(m) {
  if (m.members.includes(state.me)) {
    const chat = chatFor(m.chat);
    chat.members = m.members;
    chat.creator = m.creator;
  } else { // I left
    state.chats.delete(m.chat);
    if (state.current === m.chat) closeChat();
  }
}

function resetHistory() {
  state.lastSeq = 0;
  for (const chat of state.chats.values()) {
    chat.messages = chat.messages.filter((e) => e.status === 'pending');
    chat.byKey = new Map(chat.messages.map((e) => [e.key, e]));
    chat.unread = 0;
  }
}

// =====================================================================
//  Sending
// =====================================================================

function sendText(text) {
  const chat = state.chats.get(state.current);
  if (!chat || !text.trim()) return;
  const key = state.keys[chat.id];
  const msg = {
    type: 'MSG',
    id: newId(),
    chat: chat.id,
    enc: !!key,
    clientTs: Date.now(),
    body: key ? E2E.encrypt(key, text) : text, // encrypted on the phone, before it leaves
  };
  addLocalMessage(msg);
  state.outbox.push(msg);
  saveOutbox();
  transmit(msg);
  render();
}

/** Shows my own message immediately, marked "pending" until the server ACKs it. */
function addLocalMessage(msg) {
  const chat = chatFor(msg.chat);
  const key = state.me + '|' + msg.id;
  if (chat.byKey.has(key)) return;
  const entry = {
    key, id: msg.id, from: state.me, body: msg.body, enc: msg.enc, seq: undefined, ts: msg.clientTs,
    status: 'pending', mine: true, system: false,
  };
  chat.byKey.set(key, entry);
  chat.messages.push(entry);
  chat.lastActivity = Math.max(chat.lastActivity, msg.clientTs);
  chat.sorted = false;
}

function transmit(msg) {
  if (state.status === 'online' && state.transport.send(msg)) msg._sentAt = Date.now();
}

/** Re-sends messages that have no ACK yet (all of them right after a reconnect). */
function flushOutbox(all) {
  const now = Date.now();
  for (const msg of state.outbox) {
    if (all || now - (msg._sentAt || 0) > 5000) transmit(msg);
  }
}
setInterval(() => { if (state.status === 'online') flushOutbox(false); }, 2000);

function removeFromOutbox(id) {
  const before = state.outbox.length;
  state.outbox = state.outbox.filter((o) => o.id !== id);
  if (state.outbox.length !== before) saveOutbox();
}

function saveOutbox() {
  storage.set('chat.outbox.' + state.me, state.outbox.map(({ _sentAt, ...m }) => m));
}

function sendControl(msg) {
  if (state.status !== 'online' || !state.transport.send(msg)) {
    toast('Not connected - try again in a moment');
    return false;
  }
  return true;
}

// =====================================================================
//  End-to-end encryption keys
// =====================================================================

function setKey(chatId, passphrase) {
  if (passphrase) state.keys[chatId] = E2E.deriveKey(chatId, passphrase);
  else delete state.keys[chatId];
  const saved = {};
  for (const [c, k] of Object.entries(state.keys)) saved[c] = E2E.toHex(k);
  storage.set('chat.keys.' + state.me, saved);
  for (const e of chatFor(chatId).messages) delete e.plain; // decrypt again with the new key
  render();
}

/** Text to show for a message: decrypts when needed. Returns null if it cannot be read. */
function displayText(entry, chatId) {
  if (!entry.enc) return entry.body;
  if (entry.plain === undefined) {
    const key = state.keys[chatId];
    entry.plain = key ? E2E.decrypt(key, entry.body) : null;
  }
  return entry.plain;
}

// =====================================================================
//  Rendering
// =====================================================================

let renderQueued = false;
function scheduleRender() {
  if (renderQueued) return;
  renderQueued = true;
  requestAnimationFrame(() => {
    renderQueued = false;
    render();
  });
}

function render() {
  if (!state.me) return;
  renderChatList();
  renderChat();
}

const COLORS = ['#0f766e', '#7c3aed', '#c2410c', '#0369a1', '#be185d', '#4d7c0f', '#a16207', '#4338ca'];
function colorFor(name) {
  let h = 0;
  for (const ch of name) h = (h * 31 + ch.charCodeAt(0)) >>> 0;
  return COLORS[h % COLORS.length];
}

function peerOf(chatId) {
  const [a, b] = chatId.slice(3).split(',');
  return a === state.me ? b : a;
}

function chatTitle(chat) {
  if (chat.kind === 'group') return '# ' + chat.id.slice(2);
  const peer = peerOf(chat.id);
  return peer === state.me ? state.me + ' (you)' : peer;
}

function preview(chat) {
  const last = chat.messages[chat.messages.length - 1];
  if (!last) return chat.kind === 'group' ? chat.members.length + ' members' : (state.online.has(peerOf(chat.id)) ? 'online' : 'offline');
  const text = displayText(last, chat.id);
  const who = last.system ? '' : (last.mine ? 'You: ' : (chat.kind === 'group' ? last.from + ': ' : ''));
  return who + (text === null ? '🔒 Encrypted message' : text);
}

function renderChatList() {
  // one entry per group I am in + one direct chat per known user
  for (const u of state.users) if (u !== state.me) chatFor(directChatId(state.me, u));
  const all = [...state.chats.values()];
  const groups = all.filter((c) => c.kind === 'group').sort(byActivity);
  const dms = all.filter((c) => c.kind === 'dm').sort(byActivity);

  const list = $('#chat-list');
  list.replaceChildren();
  const section = (label) => {
    const li = document.createElement('li');
    li.className = 'section-label';
    li.textContent = label;
    list.append(li);
  };
  if (groups.length) section('Groups');
  groups.forEach((c) => list.append(chatItem(c)));
  if (dms.length) section('People');
  dms.forEach((c) => list.append(chatItem(c)));
  if (!groups.length && !dms.length) {
    const li = document.createElement('li');
    li.className = 'section-label';
    li.textContent = 'Nobody else has joined yet. Open this page on another phone.';
    list.append(li);
  }
}

function byActivity(a, b) {
  return (b.lastActivity - a.lastActivity) || chatTitle(a).localeCompare(chatTitle(b));
}

function chatItem(chat) {
  const li = document.createElement('li');
  if (chat.id === state.current) li.className = 'active';
  const name = chat.kind === 'group' ? chat.id.slice(2) : peerOf(chat.id);
  const avatar = document.createElement('div');
  avatar.className = 'avatar' + (chat.kind === 'dm' && state.online.has(name) ? ' dot' : '');
  avatar.style.background = colorFor(name);
  avatar.textContent = chat.kind === 'group' ? '#' : name[0];
  const text = document.createElement('div');
  text.className = 'item-text';
  const n = document.createElement('div');
  n.className = 'item-name';
  n.textContent = chatTitle(chat) + (state.keys[chat.id] ? ' 🔒' : '');
  const p = document.createElement('div');
  p.className = 'item-preview';
  p.textContent = preview(chat);
  text.append(n, p);
  li.append(avatar, text);
  if (chat.unread) {
    const b = document.createElement('span');
    b.className = 'badge';
    b.textContent = chat.unread;
    li.append(b);
  }
  li.onclick = () => openChat(chat.id);
  return li;
}

function renderChat() {
  const chat = state.current ? state.chats.get(state.current) : null;
  $('#empty-chat').classList.toggle('hidden', !!chat);
  $('#messages').classList.toggle('hidden', !chat);
  $('#composer').classList.toggle('hidden', !chat);
  $('#lock').classList.toggle('hidden', !chat);
  $('#group-menu').classList.toggle('hidden', !chat || chat.kind !== 'group');
  if (!chat) {
    $('#chat-title').textContent = '';
    $('#chat-sub').textContent = '';
    return;
  }

  $('#chat-title').textContent = chatTitle(chat);
  if (chat.kind === 'group') {
    $('#chat-sub').textContent = chat.members.map((m) => (state.online.has(m) ? m + ' ●' : m)).join(', ');
  } else {
    $('#chat-sub').textContent = state.online.has(peerOf(chat.id)) ? 'online' : 'offline';
  }
  $('#lock').textContent = state.keys[chat.id] ? '🔒' : '🔓';

  if (!chat.sorted) {
    // server order (seq) first; my pending messages (no seq yet) at the end in send order
    chat.messages.sort((a, b) => (a.seq ?? Infinity) - (b.seq ?? Infinity) || a.ts - b.ts);
    chat.sorted = true;
  }

  const box = $('#messages');
  const atBottom = box.scrollHeight - box.scrollTop - box.clientHeight < 80;
  box.replaceChildren(...chat.messages.map((e) => messageElement(e, chat)));
  if (atBottom || chat.scrollToEnd) box.scrollTop = box.scrollHeight;
  chat.scrollToEnd = false;
}

function messageElement(entry, chat) {
  const row = document.createElement('div');
  row.className = 'msg ' + (entry.system ? 'system' : entry.mine ? 'mine' : 'theirs');
  const bubble = document.createElement('div');
  bubble.className = 'bubble';
  if (chat.kind === 'group' && !entry.mine && !entry.system) {
    const s = document.createElement('div');
    s.className = 'sender';
    s.textContent = entry.from;
    bubble.append(s);
  }
  const text = displayText(entry, chat.id);
  const t = document.createElement('div');
  t.className = 'text' + (text === null ? ' locked' : '');
  t.textContent = text === null
    ? (state.keys[chat.id] ? '🔒 Cannot decrypt (different passphrase?)' : '🔒 Encrypted message - tap 🔓 to enter the passphrase')
    : text;
  bubble.append(t);
  if (!entry.system) {
    const meta = document.createElement('div');
    meta.className = 'meta';
    const time = entry.ts ? new Date(entry.ts).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' }) : '';
    let tick = '';
    if (entry.mine) tick = entry.status === 'pending' ? ' 🕓' : entry.status === 'failed' ? ' ⚠ not sent' : ' ✓';
    meta.textContent = (entry.enc ? '🔒 ' : '') + time + tick;
    if (entry.status === 'failed') meta.classList.add('failed');
    bubble.append(meta);
  }
  row.append(bubble);
  return row;
}

function openChat(id) {
  state.current = id;
  const chat = chatFor(id);
  chat.scrollToEnd = true;
  document.body.classList.add('in-chat');
  markRead();
  render();
  if (window.matchMedia('(min-width: 760px)').matches) $('#text').focus();
}

function closeChat() {
  state.current = null;
  document.body.classList.remove('in-chat');
  render();
}

function markRead() {
  const chat = state.current && state.chats.get(state.current);
  if (chat && chat.unread) {
    chat.unread = 0;
    scheduleRender();
  }
}

// =====================================================================
//  Dialogs
// =====================================================================

function openModal(title, bodyNodes, actions) {
  $('#modal-title').textContent = title;
  $('#modal-body').replaceChildren(...bodyNodes);
  const bar = $('#modal-actions');
  bar.replaceChildren();
  for (const a of actions) {
    const b = document.createElement('button');
    b.textContent = a.label;
    if (a.className) b.className = a.className;
    b.onclick = () => {
      if (a.onClick() !== false) closeModal();
    };
    bar.append(b);
  }
  $('#modal').classList.remove('hidden');
  const first = $('#modal-body input');
  if (first) first.focus();
}

function closeModal() {
  $('#modal').classList.add('hidden');
}

function el(tag, props = {}, text) {
  const e = document.createElement(tag);
  Object.assign(e, props);
  if (text !== undefined) e.textContent = text;
  return e;
}

function userCheckboxes(users) {
  if (!users.length) return [el('p', { className: 'hint' }, 'No other users yet.')];
  return users.map((u) => {
    const label = el('label', { className: 'check' });
    label.append(el('input', { type: 'checkbox', value: u }), el('span', {}, u + (state.online.has(u) ? ' ●' : '')));
    return label;
  });
}

function checkedUsers() {
  return [...document.querySelectorAll('#modal-body input[type=checkbox]:checked')].map((c) => c.value);
}

function newGroupDialog() {
  const name = el('input', { type: 'text', placeholder: 'group name, e.g. team', maxLength: 24 });
  const others = state.users.filter((u) => u !== state.me);
  openModal('New group', [
    el('p', { className: 'hint' }, 'Letters, digits, _ or -'), name,
    el('p', { className: 'hint' }, 'Members (offline people will get the messages when they come online):'),
    ...userCheckboxes(others),
  ], [
    { label: 'Cancel', onClick: () => {} },
    {
      label: 'Create', className: 'main', onClick: () => {
        const n = name.value.trim();
        if (!GROUP_RE.test(n)) { toast('Invalid group name'); return false; }
        if (sendControl({ type: 'GROUP_CREATE', chat: 'g:' + n, members: checkedUsers() })) {
          // open the new group as soon as the server confirms it with GROUP_INFO
          setTimeout(() => { if (state.chats.has('g:' + n)) openChat('g:' + n); }, 400);
        }
        return true;
      },
    },
  ]);
}

function groupMenuDialog() {
  const chat = state.chats.get(state.current);
  if (!chat) return;
  const others = state.users.filter((u) => !chat.members.includes(u));
  openModal('Group ' + chat.id.slice(2), [
    el('p', { className: 'hint' }, 'Members: ' + chat.members.join(', ')),
    el('p', { className: 'hint' }, 'Add people:'),
    ...userCheckboxes(others),
  ], [
    {
      label: 'Leave group', className: 'danger', onClick: () => {
        sendControl({ type: 'GROUP_LEAVE', chat: chat.id });
      },
    },
    { label: 'Cancel', onClick: () => {} },
    {
      label: 'Add', className: 'main', onClick: () => {
        const users = checkedUsers();
        if (!users.length) { toast('Pick someone to add'); return false; }
        sendControl({ type: 'GROUP_ADD', chat: chat.id, members: users });
        return true;
      },
    },
  ]);
}

function keyDialog() {
  const chat = state.chats.get(state.current);
  if (!chat) return;
  const current = state.keys[chat.id];
  const input = el('input', { type: 'password', placeholder: 'shared passphrase' });
  const body = [
    el('p', { className: 'hint' }, 'End-to-end encryption: everyone in this chat types the SAME passphrase on their own phone '
      + '(agree on it in person). Messages are encrypted on the phone; the server only sees ciphertext.'),
    input,
  ];
  if (current) {
    body.push(el('p', { className: 'hint' }, 'Current key code (compare it with the others):'));
    body.push(el('p', { className: 'code' }, E2E.fingerprint(current)));
  }
  openModal(current ? 'Encryption is ON' : 'Turn on encryption', body, [
    ...(current ? [{ label: 'Turn off', className: 'danger', onClick: () => { setKey(chat.id, null); toast('Encryption off for this chat'); } }] : []),
    { label: 'Cancel', onClick: () => {} },
    {
      label: 'Save', className: 'main', onClick: () => {
        if (input.value.length < 4) { toast('Use at least 4 characters'); return false; }
        setKey(chat.id, input.value);
        toast('Encryption on · key code ' + E2E.fingerprint(state.keys[chat.id]));
        return true;
      },
    },
  ]);
}

let toastTimer;
function toast(text) {
  const t = $('#toast');
  t.textContent = text;
  t.classList.remove('hidden');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => t.classList.add('hidden'), 3000);
}

// =====================================================================
//  Wiring
// =====================================================================

$('#login-form').addEventListener('submit', (e) => {
  e.preventDefault();
  const name = $('#username').value.trim();
  if (!USER_RE.test(name)) {
    $('#login-error').textContent = 'Use 1-20 letters, digits, _ or - (no spaces).';
    return;
  }
  login(name, document.querySelector('input[name=protocol]:checked').value);
});

$('#composer').addEventListener('submit', (e) => {
  e.preventDefault();
  const box = $('#text');
  sendText(box.value);
  box.value = '';
  box.style.height = '';
  box.focus();
});
// On a computer Enter sends (Shift+Enter = new line). On a phone Enter makes a new line and the ➤ button sends.
const isTouchDevice = window.matchMedia('(pointer: coarse)').matches;
$('#text').addEventListener('keydown', (e) => {
  if (e.key === 'Enter' && !e.shiftKey && !e.isComposing && !isTouchDevice) {
    e.preventDefault();
    $('#composer').requestSubmit();
  }
});
$('#text').addEventListener('input', (e) => {
  e.target.style.height = '';
  e.target.style.height = Math.min(e.target.scrollHeight, 120) + 'px';
});
$('#back').onclick = closeChat;
$('#new-group').onclick = newGroupDialog;
$('#group-menu').onclick = groupMenuDialog;
$('#lock').onclick = keyDialog;
$('#logout').onclick = logout;
$('#protocol-switch').onchange = (e) => switchProtocol(e.target.value);
$('#modal').addEventListener('click', (e) => { if (e.target.id === 'modal') closeModal(); });

// Auto-login on reload (keeps the same name and protocol on this phone)
const saved = storage.get('chat.session', null);
if (saved && USER_RE.test(saved.me)) login(saved.me, saved.protocol === 'json' ? 'json' : 'cmp');
