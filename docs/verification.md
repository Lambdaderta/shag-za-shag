# Android demo verification

Version 1.4.2-local (version code 7) was built on 11 December 2026 with the Gradle 8.13 wrapper and JDK 21. The debug APK targets Android 16 (API 36) and supports Android 8.0 (API 26) and later. Device checks used a Pixel 6 ARM64 emulator running API 36.

## Version 1.4.2

| Check | Result |
| --- | --- |
| Build and upgrade | The APK matches the Gradle output, the 1.4.1 signing certificate and the existing owner-code configuration. Installing over 1.4.1 retained the installation timestamp. Anna’s original demo history gained one pending survey. |
| JVM and Robolectric | All 31 tests passed. The new coverage includes the photo size boundary, media selection from different file providers, publishing and replacing an attachment, course versioning and storage of specialist conclusions. |
| Instrumentation | All eight tests passed on Android 16. One test assigned 3 points to all 31 activities and verified 93/93, the saved conclusion and the patient’s original responses. A second test required a reason and confirmation for an incomplete review, then verified the individual score and conclusion without a total. |
| Android Lint | Zero errors and 15 warnings, matching 1.4.1. |
| Rivermead review | Opened Anna’s pending survey after the update. The first answer read «Ответ пациента · 3 — Самостоятельно». Assigning «2 — Нужен присмотр или подсказка» left the submitted response in view, advanced the count to 1 of 31 and made «К итогу» show the incomplete-assessment reason, conclusion and a link to the next missing score. |
| Size boundaries | The importer streamed exactly 512 MiB with a bounded buffer and rejected an extra byte. Sparse-file tests checked both the library and report data stores at and above the limit. These tests exercise file sizes separately from image decoding. |
| Publishing from a draft | On 1.4.1, a video preview pushed Publish out of the viewport. Back silently discarded edits. On 1.4.2, Publish stayed visible after the gallery returned a six-second MP4. Back requested confirmation. Continuing retained the attachment, and publishing the saved draft changed its status from draft version 1 to published version 2. |
| Update a published instruction | The administrator imported a local MP4 through the Android file picker, saved version 2 of «Сложить полотенце», replaced it through the gallery and published version 3. |
| Play a video from an existing assignment | The therapist selected version 3 with «Обновить инструкцию» and assigned the revised program. After restarting the app, the patient opened «Сложить полотенце» from the daily tasks with one repetition and three minutes still prescribed. Playback advanced from 00:00 to 00:02 and finished at 00:06. |

## Earlier walkthroughs on version 1.4.1

| Check | Result |
| --- | --- |
| JVM and Robolectric | All 27 tests passed. A photo publication test copied a valid PNG from a file URI, published the exercise as an administrator, signed in as a patient and retrieved the exact bytes. Other tests cover intake, scoring, scheduling, quality ratings, role permissions, filtering, media limits and demo isolation. |
| Instrumentation | All six tests passed on API 36. They covered chat replies and sending, migration from the previous demo, reopening role-restricted Android Keystore records, restoring the theme, registering a patient and submitting all 31 questionnaire answers, and viewing the same patient from both demo roles. |
| Android Lint | Zero errors and 15 warnings. Nine concern available dependency or build tool updates. The other six concern two disk-space checks, the ordinary launcher label in the demo build, an icon resource folder qualifier, the monochrome layer in the API 26 launcher XML and a bitmap helper. The API 33 launcher XML includes its monochrome layer. |
| Original logo | Compared the two paths, strokes, line caps, joins and daytime colors with the supplied 1.3 artwork. Checked the restored mark in the Android launcher and on the sign-in screen in both light and dark appearance. |
| Reply to a message | Tapping «Ответить» selected the quote. Cancelling the quote preserved the draft. A leftward swipe selected the same message. A 12 dp horizontal movement and a vertical gesture left it unselected. A separate emulator walkthrough confirmed that a 39 dp rightward swipe also selected the quote. |
| Send a message | A tap sent the quoted draft. Reopening the database confirmed the original message ID, and the conversation displayed the original text inside the reply. A 40 dp upward swipe on Send submitted an unquoted draft once. A 16 dp drag, a cancelled 40 dp drag and a whitespace-only draft each produced no additional message. |
| Publish a photo from the Android gallery | The demo administrator selected a QA screenshot in the system photo picker and published it on «Накрыть на одного». After a force-stop and restart, the patient opened the same library exercise, saw the image and could identify it by the accessibility label `Фото к инструкции «Накрыть на одного»`. |
| Update from 1.4 | Before the update, the administrator saved a new exercise and uploaded clip as a draft, and a chat participant sent a message. After the update, the draft and message remained visible, the clip retained its SHA-256 and opening the demo removed the old bundled clip. The migration test also checked the library, exercise snapshots in assigned plans and attached report media across two database opens. |

The package ID is `ru.shagzashagom.demo`. It installs alongside the supplied 1.3 package and stores its own records. Updating the 1.3 package in place would require the original signing key, which was absent from the archive.

## Earlier walkthroughs on version 1.4

| Workflow | Observed result |
| --- | --- |
| Patient report and therapist review | Submitting the towel-folding exercise moved the patient from 1 of 2 tasks complete to 2 of 2. The therapist’s pending reports for that patient rose from 2 to 3. After the therapist opened the comment and rated the exercise «Хорошо», the count returned to 2. |
| Large text and themes | At 150% system text size, patient navigation reflowed into two rows. All four destination labels, the workspace title, role switch and primary exercise action remained visible. The therapist dashboard was inspected in light and dark modes. |
| Specialist application | The demo administrator opened the application for «Дарья Примерова» and viewed its fictional one-page credential. |

## Reproducing the automated checks

Use a local Android SDK and a running emulator or connected test device.

```sh
./gradlew -PshagDemoBuild=true :app:assembleDebug :app:testDebugUnitTest :app:lintDebug :app:connectedDebugAndroidTest
```

These checks cover one device’s local workspace. Physical-device camera capture, full-size 1 GiB capture and a multi-device service for 1,000 users remain unverified.
