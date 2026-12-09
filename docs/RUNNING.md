# Running the system and the demo

## Requirements
- Laptop: **JDK 17 or newer** (`java -version`). No other libraries, no Maven needed.
- Phones: any modern browser (Chrome, Safari). Everyone on the **same Wi-Fi** as the laptop.

## Start
```sh
cd server
sh build.sh       # Windows: build.bat
sh run.sh         # Windows: run.bat     (options: --http 8080 --ws 8081)
```
The server prints the laptop's addresses, e.g. `phones open: http://192.168.1.23:8080`. Open that on every phone,
type a name, choose a protocol, press **Join**.

## If phones cannot connect
1. Phone and laptop on the same network? Compare the first three numbers of the IPs.
2. Firewall: allow Java / ports **8080 and 8081**.
   - Windows: allow "Java(TM) Platform SE binary" on **Private** networks when asked, or in "Windows Defender Firewall → Allow an app".
     Set the Wi-Fi network profile to **Private**.
   - macOS: System Settings → Network → Firewall → allow incoming for `java`.
3. Room Wi-Fi blocks devices from talking to each other (client isolation) → turn on a **phone hotspot**, connect the laptop
   and the other phones to it, restart the server and use the new IP.
4. Test from the laptop first: `http://localhost:8080`.

## Checks before the TA slot
- `sh selftest.sh` (Windows: `selftest.bat`) → `58 passed, 0 failed`.
- Do one full practice run with the **same laptop, phones and hotspot** you will use on the day (some hotspots block
  devices from reaching each other).
- Set every phone's **screen timeout / auto-lock to 10 minutes or more** (a locked phone can drop its connection).
- All 4 phones logged in; `http://<ip>:8080/metrics.html` open on the laptop screen.
- Restart the server right before the demo (clears load-test users and old messages).
- Phones charged, Wi-Fi power saving off. No printed copy needed: the PDF and README are in the repo.

## Rubric checklist (what the TA will do, and what to show)
| Rubric item | What to do / show |
|---|---|
| All clients connect | Everyone opens the URL and joins; metrics page shows the count. One phone closes the tab and opens the URL again: it logs back in by itself. |
| Instant sync after offline | Phone B airplane mode → A sends B 2–3 messages → B airplane mode off, don't touch the app → messages appear within a few seconds. |
| Real-time metrics | `metrics.html`: active connections, messages/s, bytes/s update every second without reload. |
| Encapsulation | TA types Arabic, quotes, `{}`, `|`, `\`, `\n`, `\t`, several lines. On a phone **Enter = new line**, the **➤ button sends**. |
| No loss / no duplication | Numbered messages 1, 2, 3… with all online, then with the receiver in airplane mode. |
| Multiple clients | All phones connected at once; a silent phone doesn't delay others; a laptop browser can join mid-chat. |
| Bi-directional | Message around the circle A→B→C→…→A; a DM only appears on the two phones in it. |
| UI | Separate chat per person and per group. |
| Two protocols | Show CMP and JSON (switch in the top menu, or half the phones on each); airplane-mode test on each. Explain the difference (see report). |
| Closed sockets | Close a tab or turn on airplane mode: others keep chatting; the connection count drops within ~10 s. |
| Group chat (3 checks) | Group of 3+ → everyone gets it; one member in airplane mode → gets all missed group messages once; group messages never appear in DMs. |
| E2E encryption (3 checks) | Show the **server window**: every message is printed there, encrypted ones only as ciphertext. Key: passphrase agreed in person, typed on each phone, never sent. Algorithm: XSalsa20-Poly1305 from the TweetNaCl library. |
| Code | Be able to open your own files in ~30 s and explain them. |

## Performance measurements (for the report)
- **Phone tests**: open `http://<ip>:8080/bench.html`, set "Location", press **Run all 4 tests**, **Copy CSV**.
  Do it near the router and again far away (another room) → latency, protocol comparison, encryption comparison, near/far.
- **Scalability**: on a second laptop on the same Wi-Fi:
  `sh loadtest.sh --host <server-ip> --protocol both --clients 1,5,10,25,50 --messages 50`
  (prints CSV: latency avg/p50/p95/max, lost, duplicates, deliveries/s).
