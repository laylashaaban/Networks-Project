# Application-layer protocol specification

Both protocols carry the **same messages** (same types, same fields). They differ only in syntax and in how they travel.
Java: `server/src/chat/protocol/` · Browser: `client/js/protocol.js`.

## Common message model

A message = **type** + **fields** (single-line text) + optional **body** (any text).

| Field | Meaning |
|---|---|
| `id` | Random id chosen by the sender (used for ACK and de-duplication) |
| `seq` | Global sequence number given by the server |
| `from` | Sender, **always set by the server** (`*` = system notice) |
| `chat` | `dm:<a>,<b>` (names sorted) or `g:<group>` |
| `ts` / `clientTs` | Server time / sender's clock (ms) |
| `enc` | `true` if the body is end-to-end encrypted |
| `user`, `lastSeq`, `epoch`, `sid` | Connection set-up and offline sync |
| `members`, `users`, `online` | Lists of names (comma separated in CMP, arrays in JSON) |
| `error`, `ref` | Error text and the id of the message that caused it |

Names: 1–20 characters `A-Z a-z 0-9 _ -` (groups: up to 24). Body ≤ 16 KB.

| Type | Direction | Required fields | Purpose |
|---|---|---|---|
| HELLO | C→S | user (lastSeq, epoch) | First message: identify, ask for missed messages |
| WELCOME | S→C | user, sid (epoch, seq, reset) | Accepted; `reset=true` → drop the old local log |
| MSG | both | id, chat + body | Chat message (server adds seq, from, ts) |
| ACK | S→C | id, seq | "Stored": sender can stop retrying |
| SYNC_DONE | S→C | seq (count) | End of the replay of missed messages |
| PRESENCE | S→C | users, online | All known users / who is online |
| GROUP_CREATE | C→S | chat, members | Create a group |
| GROUP_ADD | C→S | chat, members | Add members (members only) |
| GROUP_LEAVE | C→S | chat | Leave a group |
| GROUP_INFO | S→C | chat, members | Current members (sent on change and on connect) |
| PING | C→S | – | Keep-alive, sent every 3 s by each phone |
| PONG | S→C | – | Answer to PING; a phone that hears nothing for 9 s reconnects |
| ERROR | S→C | error (ref) | The client broke a rule; the connection stays open |

### Typical exchanges
```
Connect:   C: HELLO(user=bob,lastSeq=41)  →  S: WELCOME, GROUP_INFO…, MSG(seq 42…), SYNC_DONE, PRESENCE
Send:      C: MSG(id=k1)  →  S: ACK(id=k1,seq=50) to sender + MSG(seq=50,from=alice) to every member device
Resend:    C: MSG(id=k1) again  →  S: ACK(id=k1,seq=50) only (no second delivery)
```

## Protocol 1 — CMP/1 (custom text protocol over WebSocket)

One CMP message = one WebSocket text frame (port 8081, path `/chat`).
```
CMP/1 MSG                 ← start line: version SP type LF
id: 9f1c2a7e              ← header: name ": " value LF   (each name at most once)
chat: g:team
enc: false
len: 5                    ← required if there is a body: size of the body in UTF-8 BYTES
                          ← empty line ends the headers
hello                     ← body (may contain new lines)
```
Rules the decoder enforces: start line exactly `CMP/1 <TYPE>`, known type, valid header lines, no duplicate headers,
`len` equals the real body size, no body without `len`, required fields present, values on one line.

## Protocol 2 — JSON over HTTP + Server-Sent Events (port 8080)

- **Up**: `POST /api/send?sid=<sid>` with one JSON message → `202` (accepted), `400` (bad message), `410` (session gone: reconnect).
- **Down**: `GET /api/events?user=<name>&lastSeq=<n>&epoch=<e>` → `text/event-stream`. The GET itself acts as HELLO.
  Each message is one event: `data: {json}` + empty line. `: ping` comment every 15 s keeps the stream alive.
- **Keep-alive**: the phone POSTs a `PING` every 3 s; if the server hears nothing from a phone for 8 s it closes that
  session (WebSocket: server ping frame every 3 s, socket read timeout 8 s). A phone that vanishes in airplane mode is
  therefore removed from the active connections within about 10 s.
```json
{"v":1,"type":"MSG","id":"9f1c2a7e","chat":"g:team","enc":false,"body":"hello"}
```
Rules: `v` must be 1, `type` a known type, numbers/booleans/lists use JSON types, other fields are strings,
no nested objects, same common checks as CMP.

## Other HTTP endpoints
`GET /` web client · `GET /api/config` (WebSocket port, epoch, last seq) · `GET /metrics` JSON · `GET /metrics.html` dashboard.

## Encrypted body format (feature 2)
`enc=true`, body = `base64( nonce[24 bytes] ‖ secretbox(plaintext) )` — XSalsa20-Poly1305, key derived on the phone
from the chat's shared passphrase. The server never sees the key or the plaintext.
