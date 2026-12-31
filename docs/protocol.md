# PingPort Protocol Specification (v1)

**Private notifications. Unified focus.**

A private, end-to-end encrypted Android-to-macOS notification relay with
bidirectional Do Not Disturb synchronization over local Wi-Fi.

## 1. Pairing String

The Mac generates a fresh 32-byte cryptographically random pairing secret and
prints a QR code and text string in the terminal:

```text
pingport1:<base64url-secret>:<mac-hostname.local>:<mac-port>
```

- Primary scheme prefix: `pingport1:` (all new pairings emit `pingport1:`).
- Legacy backward-compatible prefix accepted on parse: `ams1:`.
- `<base64url-secret>`: RFC 4648 URL-safe Base64 without `=` padding, decoding
  to exactly 32 bytes.
- `<mac-hostname.local>`: Bonjour/mDNS hostname or LAN IPv4 address / IPv6 literal.
- `<mac-port>`: TCP port integer in `1...65535` (default `47820`).

The Mac opens a pairing window for **2 minutes** after `pingport pair` runs.
The first valid encrypted message from the phone completes pairing. Expired or
old codes are rejected silently.

## 2. Key Derivation

Two directional 256-bit AES keys are derived from the 32-byte pairing secret
using **HKDF-SHA256** (RFC 5869):

- Salt (UTF-8): `ams-v1` (intentionally preserved for v1 wire-level cryptographic compatibility with existing AMS pairings)
- Mac → Phone key info (UTF-8): `mac-to-phone`
- Phone → Mac key info (UTF-8): `phone-to-mac`
- Output length: 32 bytes per key

## 3. Binary Frame Layout

Maximum total wire frame size: **65502 bytes** (including the 2-byte length
prefix). DND `state`/`ack` frames are typically under 120 bytes; the 64 KB cap
accommodates rich Android → Mac notification mirroring (cached launcher icon,
avatar, bounded picture JPEG, action buttons, smart replies, live status) and
inline reply payloads while rejecting oversized headers before allocating memory.

| Offset | Size | Field | Description |
|---|---:|---|---|
| 0 | 2 | `length` | Big-endian `uint16` byte count of bytes following this field (`1 + 1 + 12 + ciphertext + tag`) |
| 2 | 1 | `version` | Protocol version; must be `1` |
| 3 | 1 | `sender` | Sender ID: `1` = Mac, `2` = Phone |
| 4 | 12 | `nonce` | Fresh 12-byte random AES-GCM nonce |
| 16 | N | `ciphertextAndTag` | AES-256-GCM ciphertext followed by 16-byte authentication tag |

- **Additional Authenticated Data (AAD):** the 2 bytes `[version, sender]`.
- Minimum `length` value: `1 + 1 + 12 + 16 = 30` bytes (32 total wire bytes).
- Maximum `length` value: `65500` bytes (65502 total wire bytes).
- Wrong sender ID for the receiving endpoint (for example, Mac receiving
  `sender = 1`) is rejected.

## 4. Plaintext JSON Payload

The decrypted payload is UTF-8 JSON. DND state messages use these exact four
fields (verified by `testdata/protocol_vectors.json`):

```json
{"type":"state","isDndOn":true,"stateVersion":1,"messageCounter":1}
```

| Field | Type | Rules |
|---|---|---|
| `type` | string | `"state"`, `"ack"`, `"notificationPosted"`, `"notificationRemoved"`, `"notificationReply"`, `"notificationAction"`, `"notificationCallControl"`, `"notificationDismiss"`, `"notificationActive"`, or `"deviceInfo"` |
| `isDndOn` | boolean | (`state`/`ack`) Current DND status (`true` = on, `false` = off) |
| `stateVersion` | integer (`int64`) | (`state`/`ack`) Logical version; `>= 0` |
| `messageCounter` | integer (`int64`) | Strictly increasing per sender; `>= 1` |

Notification mirroring messages (same encryption, AAD, and replay counter):

- Phone → Mac `notificationPosted`:
  `{"type":"notificationPosted","messageCounter":N,"notificationId":"...","appName":"...","title":"...","text":"...","hasReplyAction":true}`
  with optional rich fields (omitted when absent): `timestamp` (epoch ms),
  `iconBase64` (PNG), `avatarBase64` (PNG), `pictureBase64` (JPEG), `actions`
  (up to 3 `{"index":I,"title":"..."}`), `smartReplies` (up to 3 strings), and
  `live` (`{"kind":"progress"|"timer"|"call","progress":P,"max":M,"indeterminate":B,"chronometerBase":T}`).
- Phone → Mac `notificationRemoved`:
  `{"type":"notificationRemoved","messageCounter":N,"notificationId":"...","timestamp":T}` (`timestamp` optional)
- Phone → Mac `notificationActive`:
  `{"type":"notificationActive","messageCounter":N,"ids":["..."]}` (up to 200 active notification IDs)
- Mac → Phone `notificationReply`:
  `{"type":"notificationReply","messageCounter":N,"notificationId":"...","replyText":"...","attemptId":"..."}`
- Mac → Phone `notificationAction`:
  `{"type":"notificationAction","messageCounter":N,"notificationId":"...","actionIndex":I,"attemptId":"..."}`
- Mac → Phone `notificationCallControl` (never allows answering on Mac):
  `{"type":"notificationCallControl","messageCounter":N,"notificationId":"...","control":"hangup"|"silence","attemptId":"..."}`
- Mac → Phone `notificationDismiss`:
  `{"type":"notificationDismiss","messageCounter":N,"notificationId":"..."}`
- Either direction `deviceInfo` (optional display name exchange):
  `{"type":"deviceInfo","messageCounter":N,"deviceName":"POCO F6"}`

Long notification strings and media attachments are bounded on Android (dropping
picture, then avatar, then icon if needed) so the encrypted wire frame stays
strictly within 65502 bytes. Duplicate `attemptId` values on both replies and
actions are ignored on Android by bounded 128-entry `ReplyGuard` caches.

## 5. Replay Protection

- Each sender persists its outgoing `messageCounter` **before** transmitting a
  frame.
- Each receiver persists the highest accepted `messageCounter` from its peer
  **only after** frame length, version, sender, AES-GCM tag, and JSON
  validation succeed.
- Accepted counters are tracked separately for `"ack"` messages and for all
  other messages (requests). Both devices may dial at once, so a request and an
  `"ack"` can arrive out of order on two connections; within each group, order
  is guaranteed.
- A listener never accepts `"ack"`; a dialer accepts only `"ack"`.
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
- Mac ignores matching echo reports while running a Shortcut and for **5 s**
  after exit. Android needs no cooldown: its own change already equals the
  stored state, so the callback is not a change.
  Opposite reports are treated immediately as real user actions.
- A Shortcut still running after **20 s** is stopped and counted as failed. The
  Mac shows a warning and tries again on start, resume, wake, or network change.
- When a peer receives a `"state"` message, it merges the state, applies any
  change locally, and replies with an `"ack"` frame carrying the receiver's
  **current** state (so the sender converges too).
- A receiver that is **paused** or has DND sync turned off changes nothing locally and its `"ack"` echoes the
  sender's own state, so it never changes the sender.
- A local observation equal to the stored state is not a change and does not
  bump `stateVersion`.
- On start, each device compares or replays DND changes that happened while it
  was not running and treats them as local user changes.

## 7. Transport & Discovery

- Direct TCP, one connection handled at a time, read timeout **3 seconds**.
- Either side dials the other when its state changes or on recovery events
  (Mac wake, network change, phone service connect, agent start), sends one
  request frame, reads one `"ack"` frame, and closes. No connection is held
  open.
- A failed `"state"` send is retried after 2, 10, and 30 seconds, then dropped until the
  next event. A newer send replaces pending retries. There is no polling.
- Default ports: Mac `47820`, Phone `47821` (configurable).
- Bonjour/NSD service type: `_pingport._tcp` with no pair identifier, secret, or
  sensitive TXT records.
- Anything failing length, authentication, version, sender, JSON, or counter
  checks: close silently, change nothing.
- No network data is ever passed to a shell or command interpreter.

## 8. Shared Test Vectors

`testdata/protocol_vectors.json` contains fixed inputs (pairing secret, derived
keys, nonce, plaintext JSON, exact wire bytes, plus `pingport1:` and legacy
`ams1:` pairing strings) verified by both Swift
(`mac/Tests/PingPortProtocolTests`) and Java (`android/app/src/test/...`).
