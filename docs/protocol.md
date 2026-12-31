# AMS (Android, Mac Sync) Protocol Specification (v1)

One job only: keep Do Not Disturb (DND) identical on one Mac and one Android
phone over direct TCP on the same Wi-Fi.

## 1. Pairing String

The Mac generates a fresh 32-byte cryptographically random pairing secret and
prints a QR code and text string in the terminal:

```text
ams1:<base64url-secret>:<mac-hostname.local>:<mac-port>
```

- Scheme prefix: `ams1:` (exact match required)
- `<base64url-secret>`: RFC 4648 URL-safe Base64 without `=` padding, decoding
  to exactly 32 bytes.
- `<mac-hostname.local>`: Bonjour/mDNS hostname or LAN IPv4 address / IPv6 literal.
- `<mac-port>`: TCP port integer in `1...65535` (default `47820`).

The Mac opens a pairing window for **2 minutes** after `ams pair` runs.
The first valid encrypted message from the phone completes pairing. Expired or
old codes are rejected silently.

## 2. Key Derivation

Two directional 256-bit AES keys are derived from the 32-byte pairing secret
using **HKDF-SHA256** (RFC 5869):

- Salt (UTF-8): `ams-v1`
- Mac → Phone key info (UTF-8): `mac-to-phone`
- Phone → Mac key info (UTF-8): `phone-to-mac`
- Output length: 32 bytes per key

## 3. Binary Frame Layout

Maximum total wire frame size: **512 bytes** (including the 2-byte length
prefix).

| Offset | Size | Field | Description |
|---|---:|---|---|
| 0 | 2 | `length` | Big-endian `uint16` byte count of bytes following this field (`1 + 1 + 12 + ciphertext + tag`) |
| 2 | 1 | `version` | Protocol version; must be `1` |
| 3 | 1 | `sender` | Sender ID: `1` = Mac, `2` = Phone |
| 4 | 12 | `nonce` | Fresh 12-byte random AES-GCM nonce |
| 16 | N | `ciphertextAndTag` | AES-256-GCM ciphertext followed by 16-byte authentication tag |

- **Additional Authenticated Data (AAD):** the 2 bytes `[version, sender]`.
- Minimum `length` value: `1 + 1 + 12 + 16 = 30` bytes (32 total wire bytes).
- Maximum `length` value: `510` bytes (512 total wire bytes).
- Wrong sender ID for the receiving endpoint (for example, Mac receiving
  `sender = 1`) is rejected.

## 4. Plaintext JSON Payload

The decrypted payload is UTF-8 JSON with exactly these four fields:

```json
{"type":"state","isDndOn":true,"stateVersion":1,"messageCounter":1}
```

| Field | Type | Rules |
|---|---|---|
| `type` | string | `"state"` or `"ack"` only |
| `isDndOn` | boolean | Current DND status (`true` = on, `false` = off) |
| `stateVersion` | integer (`int64`) | Logical version; `>= 0` |
| `messageCounter` | integer (`int64`) | Strictly increasing per sender; `>= 1` |

## 5. Replay Protection

- Each sender persists its outgoing `messageCounter` **before** transmitting a
  frame.
- Each receiver persists the highest accepted `messageCounter` from its peer
  **only after** frame length, version, sender, AES-GCM tag, and JSON
  validation succeed.
- Accepted counters are tracked separately for `"state"` and `"ack"` messages.
  Both devices may dial at once, so a `"state"` and an `"ack"` can arrive out of
  order on two connections; within one type, order is guaranteed.
- A listener accepts only `"state"`; a dialer accepts only `"ack"`.
- Counters belong to a pairing secret. Pairing again with the same code must
  not reset them.
- Any incoming message with `messageCounter <= lastAcceptedCounter` is
  rejected silently with no state change.

## 6. State Convergence & Conflict Resolution

- Never order states by wall clock time.
- On a local **user** DND change, set:
  `stateVersion = highestSeenStateVersion + 1`.
- Merge rule comparing `incoming` against `current`:
  1. If `incoming.stateVersion > current.stateVersion`: accept `incoming`.
  2. If `incoming.stateVersion < current.stateVersion`: keep `current`.
  3. If `incoming.stateVersion == current.stateVersion`: **DND on wins**
     (`isDndOn = incoming.isDndOn || current.isDndOn`).
- When a peer receives a `"state"` message, it merges the state, applies any
  change locally, and replies with an `"ack"` frame carrying the receiver's
  **current** state (so the sender converges too).
- A **paused** receiver changes nothing locally and its `"ack"` echoes the
  sender's own state, so it never changes the sender.
- A local observation equal to the stored state is not a change and does not
  bump `stateVersion`.
- On start, each device compares or replays DND changes that happened while it
  was not running and treats them as local user changes.

## 7. Transport & Discovery

- Direct TCP, one connection handled at a time, read timeout **3 seconds**.
- Either side dials the other when its state changes or on recovery events
  (Mac wake, network change, phone service connect, agent start), sends one
  `"state"` frame, reads one `"ack"` frame, and closes. No connection is held
  open.
- A failed send is retried after 2, 10, and 30 seconds, then dropped until the
  next event. A newer send replaces pending retries. There is no polling.
- Default ports: Mac `47820`, Phone `47821` (configurable).
- Bonjour/NSD service type: `_ams._tcp` with no pair identifier, secret, or
  sensitive TXT records.
- Anything failing length, authentication, version, sender, JSON, or counter
  checks: close silently, change nothing.
- No network data is ever passed to a shell or command interpreter.

## 8. Shared Test Vectors

`testdata/protocol_vectors.json` contains fixed inputs (pairing secret, derived
keys, nonce, plaintext JSON, exact wire bytes) verified by both the Swift
(`mac/Tests/AMSProtocolTests`) and Java (`android/app/src/test/...`) test
suites.
