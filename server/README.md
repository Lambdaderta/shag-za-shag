# Operating the online journal

The Android release connects to the HTTPS endpoint configured at build time. The app trusts the public CA certificate in `app/src/online/res/raw/shag_ca.pem` for this connection and still checks the IP on the leaf certificate. The device needs Internet access. No system-wide certificate installation, SSH or VPN is required on the phone. A browser without this private CA will warn about the certificate.

## Check the live installation

Run these from the project root on the build Mac. Substitute your SSH host for the example alias `gpu-arch`.

```sh
curl --fail --cacert app/src/online/res/raw/shag_ca.pem "$(cat shag-server.local)/health"
ssh gpu-arch 'systemctl --user status shag.service shag-ingress.service --no-pager'
ssh gpu-arch 'systemctl --user list-timers "shag-ingress*" --no-pager'
ssh gpu-arch 'journalctl --user -u shag.service --since "1 hour ago" --no-pager'
```

Nginx terminates TLS on the server's LAN interface and forwards to the Kotlin service on `127.0.0.1:18444`. It overwrites the client-IP headers and disables access logging and caching. The router forwards one external TCP port. A user timer renews its one-hour UPnP lease every 15 minutes. A second timer checks for certificate renewal daily. The service account has lingering enabled. See [ingress setup and removal](ingress/README.md).

If the WAN address changes, update the ingress IP and reissue the leaf certificate with the existing CA, update `shag-server.local` and distribute an updated APK. If only the LAN address changes, update the ingress configuration and router mapping.

## First run and upgrades

Keep the private one-time server owner code separate from the APK. The first administrator uses **Вход администратора → Настроить первого администратора**. This action creates the administrator and permanently closes first-time setup for that journal. Testers need their own accounts or a specialist activation code. The app keeps the offline demo separate. There is no automatic import of local accounts or journals.

The live host has Java 21, Python 3, OpenSSL, rsync and a user systemd manager. From an Android build environment with JDK 17 or 21, build the JVM distribution, test it locally and update the existing installation.

```sh
./gradlew :server:installDist
python3 server/smoke.py
server/deploy.sh gpu-arch live
```

The deploy script installs the service under `~/.local/lib/shag`, writes `~/.config/systemd/user/shag.service`, restarts it and checks its loopback health endpoint. It preserves the journal. Only for provisioning an empty host, install the ingress and run the next command before the first deployment.

```sh
python3 server/initialize.py live "$HOME/Downloads/shag-online-private-code.txt" --host gpu-arch
```

The initializer refuses to overwrite either the local file or the remote data directory. It saves a random owner code in a mode-0600 file and sends its SHA-256 digest over SSH. The server generates its own database encryption key. The optional `stage` mode selects a separate journal. Deploying that mode on the same host switches the endpoint for every client. Use an isolated test host for subsequent tests while real users are active.

For release builds run `scripts/build-online.sh`. The script reads the original online signing key and password from `$HOME/.android/shag-online/signing.p12` and `signing.pass` on the build Mac. Keep these files private and back them up together. The release package is `ru.shagzashagom.online`. The signing key is independent of the existing demo's debug key.

## How the service handles data

* The shared Kotlin journal enforces role checks, course versioning and Rivermead scoring. The HTTP API maps explicit commands to these operations. The server determines the actor from a bearer session, rechecks the current patient link and computes results. It uses the Europe/Moscow calendar for program and report validation.
* The database stores the hash of a 30-day session token. Android encrypts the token with a Keystore key. Signing out revokes that session when connected. If a phone signs out offline, it forgets the credential locally and the server entry expires on schedule. Suspending a specialist revokes all their sessions.
* The foreground app asks for updates every three seconds and receives a new role-filtered view when a relevant version changes. The Android journal view lives in memory. A disconnected client keeps the last loaded view and shows a warning. Edits require a server response. No background push or offline message queue is configured.
* Patients and representatives have separate conversations. A successor therapist cannot read the previous therapist's conversations or private notes. Application documents are restricted to administrators, who have no access to patient journals or reports.
* Attachments are streamed to private directories. Each download, conditional request and video range request checks the active role and link before returning data. Files have random, immutable names. Videos can be up to 1 GiB, photos 512 MiB and qualification documents 24 MiB. The service removes unclaimed uploads after 24 hours during hourly cleanup.
* The service serializes journal transactions in SQLite. Network transfers run outside the database lock. Unchanged polls return a revision. Changes return a complete authorized view. A large caseload or long conversation history increases the cost of changed views. The process allows 12 simultaneous file transfers.

## Recovery and pilot limits

The live directory is `~/.local/share/shag/live`. It contains the SQLite journal and WAL, AES-GCM record key, owner digest and attachments. File contents and the SQLite indexes rely on operating-system access controls. Attachments are stored as ordinary files. The CA and leaf keys live under `~/.local/share/shag-ingress/pki`.

For a consistent cold backup, stop `shag.service` during a maintenance window, copy the whole live directory and the ingress PKI to protected encrypted backup storage, then start the service and check health. Restore the matching journal, encryption key and attachment directories together. Keep a separate protected copy of the Android signing materials. No off-host backup destination has been configured.

Use synthetic data during the pilot. Before using real patient records, arrange an access and retention review, backup and restore drills, monitoring and a representative workload test. The current service runs on one host. A host outage or an IP change interrupts access. See [the verification record](../docs/online-verification.md).
