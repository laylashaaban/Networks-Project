# LAN Chat — Real-Time Client-Server Messaging (CSEN 503)

One laptop runs the **Java server**; each team member's **phone** opens a mobile web client over the same Wi-Fi.
Additional features: **group chat** and **symmetric end-to-end encryption**.

- Run: `server/run.sh` (or `run.bat`), then open the printed `http://<laptop-ip>:8080` on each phone → [docs/RUNNING.md](docs/RUNNING.md)
- Tests: `server/selftest.sh` (53 automated checks) · Load test: `server/loadtest.sh --host <ip>`
- Full protocol specification: [docs/PROTOCOLS.md](docs/PROTOCOLS.md) · Team split: [docs/WORK_SPLIT.md](docs/WORK_SPLIT.md)

## 1. Architecture

```
 Phone (browser)                         Laptop (Java 17, no external libraries)
 ┌────────────────────┐   CMP / WebSocket  ┌───────────────────────────────────────────┐
 │ app.js  (UI, outbox│ ◄────── :8081 ───► │ WebSocketServer → WsSession ─┐            │
 │ e2e.js  (encrypt)  │                    │                              ├► ChatService│
 │ transport.js       │   JSON / HTTP+SSE  │ HttpGateway → SseSession ────┘  ├ MessageStore
 │ protocol.js        │ ◄────── :8080 ───► │ (also serves the web client,    ├ GroupManager
 └────────────────────┘                    │  /metrics, /metrics.html)       └ Metrics   │
                                           └───────────────────────────────────────────┘
```
- `server/src/chat/net` network/link · `transport` sockets & framing · `protocol` message formats · `core` chat logic · `tools` tests
- The core only sees `Message` objects → a CMP phone and a JSON phone can chat with each other.

## 2. Network & link layer
- Server and phones join the **same Wi-Fi (same subnet)**; a phone hotspot is the backup if the room's Wi-Fi isolates clients.
- `NetworkInfo` lists each active interface: name, **MAC** (link layer), **IPv4/prefix** (network layer) and prints the URL to open.
- Server sockets bind to `0.0.0.0` (every interface). Phones find the server by its private IP (`192.168.x.x` / `10.x.x.x`).
- The OS firewall must allow inbound TCP **8080** and **8081** (see RUNNING.md).

## 3. Transport layer
- **TCP** for everything: reliable, ordered byte stream → the basis for "no loss" while a connection is up.
- **WebSocket written from scratch** on `java.net.ServerSocket` (`WebSocketConnection`): HTTP Upgrade handshake
  (`Sec-WebSocket-Accept = base64(SHA-1(key + GUID))`), frame parsing (FIN/opcode, 7/16/64-bit length, client mask),
  fragmentation, ping/pong, close handshake, UTF-8 validation, size limits.
- **HTTP** via the JDK `HttpServer`; Server-Sent Events keep one response open per phone (chunked transfer).
- **Many simultaneous clients**: thread-per-connection; each session has its **own outgoing queue + writer thread**, so a slow
  phone never blocks others. `TCP_NODELAY` on → small chat frames are sent immediately.
- **Closed sockets handled gracefully**: read errors / timeouts end only that session (`finally → disconnect`); others keep going.
  Dead phones are detected by **ping every 15 s / 45 s read timeout** (WebSocket) and **SSE heartbeat** writes.
- Abrupt disconnects, broken handshakes and garbage input are covered by the self-test.

## 4. Application layer — two protocols (same message model)
| | **Protocol A: CMP/1 (custom)** | **Protocol B: JSON over HTTP + SSE** |
|---|---|---|
| Carried by | WebSocket text frames (1 full-duplex TCP connection) | `POST /api/send` (up) + `GET /api/events` SSE (down) |
| Syntax | `CMP/1 TYPE` start line, `key: value` headers, `len:` + blank line + body | One JSON object `{"v":1,"type":...,"body":...}` |
| Framing / integrity | `len` = body bytes in UTF-8 → truncation detected | JSON grammar; SSE `data:` lines, blank line ends event |
| Overhead | Small text headers; no per-message HTTP request | Full HTTP request per sent message |
| Strengths | Lowest latency, highest throughput | Works through anything that allows HTTP; easy to debug |

- Message types: `HELLO, WELCOME, MSG, ACK, SYNC_DONE, PRESENCE, GROUP_CREATE, GROUP_ADD, GROUP_LEAVE, GROUP_INFO, ERROR`.
- **Encapsulation checks** (both protocols): known type, required fields, single-line fields, size limits, `len` match.
  Bad input → `ERROR` reply (with `ref` = message id); the connection stays open.
- **Reliability (no loss / no duplication / instant sync)**
  - Server gives every message a global **sequence number** and stores it **before** delivering it.
  - Sender keeps the message in an **outbox** (saved in `localStorage`) until the **ACK**; resends after reconnect or 5 s.
  - Server **de-duplicates** by (sender, message id): a resend gets the original ACK, never a second copy.
  - Phone sends its **last seq** in `HELLO`; server replays everything missed, then `SYNC_DONE` → appears with no refresh.
  - Server **epoch** detects a server restart → client resets its log instead of missing messages.
  - The server sets `from` and `ts` itself (a client cannot pretend to be someone else).
- **UI**: separate chat log per person and per group, unread badges, online dots, ✓ / 🕓 / ⚠ status, live protocol switch.
- **Metrics** (`/metrics.html`, JSON at `/metrics`): active connections per protocol, messages/s, bytes/s in/out,
  routed / delivered / duplicates dropped / replayed / errors / abrupt disconnects, avg processing time, 60 s graph.

## 5. Additional feature 1 — Group chat
- `GROUP_CREATE` (name + members), `GROUP_ADD`, `GROUP_LEAVE`; `GROUP_INFO` pushes the member list to every member.
- Server checks membership on every send; non-members get `ERROR`.
- Each member has a **join sequence number** → new members only see messages after joining; leavers stop receiving at once.
- System notices ("alice added bob") are stored as messages → they sync like everything else. Offline members are added too
  and receive the group on their next connect.

## 6. Additional feature 2 — Symmetric end-to-end encryption
- **XSalsa20-Poly1305** (`nacl.secretbox`, TweetNaCl): confidentiality + integrity (tampering is detected).
- Key = 32 bytes from **SHA-512 hashed 5000×** over `chat id + shared passphrase`; members agree on the passphrase in person.
  A 6-hex **key code** lets members confirm they typed the same passphrase.
- Fresh random 24-byte **nonce** per message; body = `base64(nonce ‖ ciphertext+tag)`, flag `enc=true`.
- Encryption/decryption happen **only on the phones**; the server stores and forwards ciphertext it cannot read.
- Why not `crypto.subtle`: browsers only allow it on HTTPS; our LAN page is plain HTTP.
- Limits: pre-shared key (no key exchange), no forward secrecy, metadata (who/when/which chat) visible to the server.

## 7. Performance evaluation  *(fill in with your own measurements on the demo Wi-Fi)*
- **Method**: `bench.html` on a phone → round trip phone→server→phone (one-way ≈ RTT/2), N = 100, 100-char payload;
  `LoadTest` on a 2nd laptop → one-way latency for N clients in one group.

| Metric | Setup | Result |
|---|---|---|
| 1. Latency | CMP, near router, avg / p95 RTT | ___ ms / ___ ms |
| 2. Protocol comparison | CMP vs JSON: avg RTT · throughput · bytes/msg | ___ vs ___ ms · ___ vs ___ msg/s · ___ vs ___ B |
| 3. Encryption (feature) | plain vs E2E: avg RTT · bytes/msg · crypto ms/msg | ___ vs ___ ms · ___ vs ___ B · ___ ms |
| 4. Scalability | 1 / 5 / 10 / 25 / 50 clients: avg latency, lost, duplicates | ___ |
| 5. Network conditions | near vs far from router (CMP) | ___ vs ___ ms |

- Expected pattern (seen on localhost tests): CMP ≈ several times lower latency and ~10× higher throughput than JSON/HTTP;
  encryption adds ~90 bytes/message and well under 1 ms of CPU; 0 lost / 0 duplicates up to 50 clients.

## 8. Limitations
- Messages live in server memory (lost if the server process stops); no accounts/passwords (registration was not chosen).
- Plain HTTP/WS on the LAN — confidentiality of message text comes from the end-to-end encryption.
