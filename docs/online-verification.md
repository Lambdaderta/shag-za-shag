# Online release verification

12 December 2026. Android 1.5.0, version code 8, package `ru.shagzashagom.online`. The release was built with JDK 21 and targets Android 16. The minimum Android version is 8.0. The APK SHA-256 is `e83535a6ca9b94082ca11f3389f937f50ec99ded42e1e6fd63c3b9092d272dcb`.

## Automated checks

| Check | Observed result |
| --- | --- |
| Online build | All 31 JVM and Robolectric tests passed. Android Lint reported zero errors and 16 warnings. One warning flags the public CA as unused because the app resolves it by name. The packaged certificate was checked byte for byte. |
| Offline demo | The Android 16 regression run passed 11 tests. It skipped the staging-only test, which ran separately with a private staging owner code. |
| Online instrumentation | Three independent Android client contexts used separate Keystore-backed sessions over public HTTPS. The flow covered application review, credential retrieval, activation, exercise publication, patient intake, 31-item assessment, therapist scoring, course assignment, report, quality review, chat and quoted reply. The administrator could not retrieve a private report even with a cached copy. |
| Streaming and downloads | ExoPlayer rendered a video frame over HTTPS before a local copy existed. A seek returned the expected 32 bytes. The complete media download also passed. A separate 129 MiB synthetic payload went through the router and HTTPS proxy. Its downloaded SHA-256 matched the upload. |
| Server integration | `python3 server/smoke.py` used temporary local data. Tests covered identity, invite consumption, account suspension and reactivation, chat separation, therapist changes, private notes, drafts, file permissions, byte ranges and a server restart. |
| Release signing | Android build tools verified alignment, signing and package metadata. The owner code, its hash and private keys are absent from the APK. |

## Manual checks on two Android emulators

Two API 36 emulators signed into a therapist account and a patient account on the same isolated server journal. Both received chat messages, quoted replies and read receipts while the screens were open. With the keyboard open, a new incoming message stayed visible and preserved the unsent draft. An APK update retained both sign-ins. A temporary service outage showed a warning and the chat reconnected on restart. Suspending the therapist closed the patient's active conversation.

The tests used synthetic data. After switching to the clean live directory, the database reported zero records, zero sessions and zero uploads. SQLite's integrity check passed. The release APK reached **Вход администратора → Настроить первого администратора**. The one-time owner code was checked against the live server digest without consuming it. The public TLS health endpoint and the router lease renewal both passed.

## Limits

A loopback timing check returned 1,000 unchanged polling results for distinct sessions on one synthetic account in 0.313 seconds on the build Mac. This measures only the unchanged polling path. It does not establish capacity for 1,000 simultaneous users. Physical phones, mobile carrier networks, concurrent large video transfers, full 1 GiB uploads, prolonged operation and off-host recovery remain unverified. See the [operations guide](../server/README.md) for pilot constraints.
