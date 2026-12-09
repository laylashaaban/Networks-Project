# Running the system and the demo

## Requirements
- Laptop: **JDK 17 or newer** (`java -version`). No other libraries, no Maven needed.
- Phones: any modern browser (Chrome, Safari). Everyone on the **same Wi-Fi** as the laptop.

## Start
```sh
cd server
./build.sh        # Windows: build.bat
./run.sh          # Windows: run.bat     (options: --http 8080 --ws 8081)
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
- `./selftest.sh` → `53 passed, 0 failed`.
- All 4 phones logged in; `http://<ip>:8080/metrics.html` open on the laptop screen.
- Restart the server right before the demo (clears load-test users and old messages).
- Phones charged, screen-lock time set long, Wi-Fi saving off.

## 5-minute demo script
| Time | Who | What to show | Grading point |
|---|---|---|---|
| 0:00 | P1 | Server terminal (IPs/MAC), metrics page: 4 active connections | connect, multiple clients, metrics |
| 0:40 | P2 | Two phones on **CMP**, two on **JSON**; DM between a CMP and a JSON phone; switch protocol live | 2 protocols, bi-directional |
| 1:30 | P3 | Create group "team" with everyone, chat; add/leave a member; non-member cannot post | group chat |
| 2:20 | P3 | Phone B airplane mode → others send 3 messages → B back online → messages appear at once, no duplicates | sync, no loss, no duplication |
| 3:00 | P1 | Close one phone's browser tab: others keep chatting; metrics show the disconnect | graceful closed sockets |
| 3:30 | P4 | All set the same passphrase 🔒, send a message; show key code; a phone with a wrong passphrase can't read it | E2E encryption |
| 4:15 | P4 | `bench.html` results table (protocol + encryption comparison) | performance |

## Performance measurements (for the report)
- **Phone tests**: open `http://<ip>:8080/bench.html`, set "Location", press **Run all 4 tests**, **Copy CSV**.
  Do it near the router and again far away (another room) → latency, protocol comparison, encryption comparison, near/far.
- **Scalability**: on a second laptop on the same Wi-Fi:
  `./loadtest.sh --host <server-ip> --protocol both --clients 1,5,10,25,50 --messages 50`
  (prints CSV: latency avg/p50/p95/max, lost, duplicates, deliveries/s).
