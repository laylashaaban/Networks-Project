# LAN Chat — Real-Time Client-Server Messaging (CSEN 503)

A real-time chat system for phones on the same Wi-Fi. One laptop runs the **Java server**; every phone opens the
**web app** in its browser. Messages are never lost or duplicated, and a phone that was offline gets everything it
missed as soon as it is back online.

- **Two application-layer protocols:** our own **CMP/1** text protocol over WebSocket, and **JSON over HTTP + Server-Sent Events**.
- **Additional features:** **group chat** and **symmetric end-to-end encryption** (XSalsa20-Poly1305).
- **Live server metrics** page, automated tests and a load test.
- Project report: [CSEN503_Project_Report.pdf](CSEN503_Project_Report.pdf) · Protocol spec: [docs/PROTOCOLS.md](docs/PROTOCOLS.md) · Demo guide: [docs/RUNNING.md](docs/RUNNING.md)

## Folder layout

| Folder | What it contains |
|---|---|
| `server/src/chat/net` | Network/link layer: finds the laptop's LAN IP and MAC addresses |
| `server/src/chat/transport` | Transport layer: WebSocket server built on TCP sockets, HTTP + SSE gateway |
| `server/src/chat/protocol` | Application-layer protocols: message model, CMP and JSON codecs |
| `server/src/chat/core` | Chat logic: routing, ACKs, offline sync, de-duplication, group chat, metrics |
| `server/src/chat/tools` | Self-test and load test |
| `client/` | Phone web app (`index.html`), metrics dashboard (`metrics.html`), benchmark page (`bench.html`) |
| `client/js` | App logic, protocol codecs, transports, end-to-end encryption |
| `docs/` | Protocol specification, demo/run guide, work split |

## Requirements

- Laptop with **Java JDK 17 or newer** (check with `java -version`). No other libraries or tools are needed.
- Phones with any modern browser, connected to the **same Wi-Fi or hotspot** as the laptop.

## How to run

1. Download the repository (**Code → Download ZIP**) and unzip it, or `git clone` it.
2. Start the server:
   - **Windows:** double-click `server\run.bat`, or in a terminal: `cd server` then `run.bat`
   - **Mac / Linux:** `cd server` then `sh run.sh`
3. The server prints the laptop's address, for example `phones open: http://192.168.1.23:8080`.
4. On every phone, open that address, type a name, pick a protocol and press **Join**.
5. Open `http://<laptop-ip>:8080/metrics.html` on the laptop to watch the live metrics.

If a phone cannot connect: check that it is on the same network and allow Java through the firewall (ports 8080 and 8081).
See [docs/RUNNING.md](docs/RUNNING.md) for troubleshooting and the demo checklist.

## How to use

- Tap a person to chat one-to-one, or **＋ New group** to create a group.
- 🔓 in a chat turns on end-to-end encryption: everyone in the chat types the same passphrase (agreed in person).
- The menu at the top switches between the two protocols while chatting.
- Each message shows 🕓 (waiting for the server) or ✓ (stored by the server).
- The server window prints every message it handles; encrypted messages appear there only as ciphertext.

## Tests

- **Self-test** (58 checks, starts its own server): `server\selftest.bat` or `sh server/selftest.sh`
- **Load test** against a running server: `server\loadtest.bat --host <laptop-ip>` (or `sh loadtest.sh ...`)
- **Phone benchmark:** open `http://<laptop-ip>:8080/bench.html` on a phone and press **Run all 4 tests**.

## Team

| Member (GitHub) | Part |
|---|---|
| hayaibrahimelbanna-png | Network/link and transport layer, metrics, load test |
| laylashaaban | Application-layer protocols (CMP and JSON/HTTP+SSE) |
| ahmedmohdfathy | Chat core, reliability, group chat, self-test |
| abdelrahman_655 | Web UI, end-to-end encryption, benchmark page |
