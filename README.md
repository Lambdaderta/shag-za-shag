# Шаг за шагом

A native Android rehabilitation diary for patients, occupational therapists and family representatives. The online APK, `shag-za-shag-online-1.5.0.apk`, connects accounts on different phones. It requires Android 8.0 or newer. Its package ID is `ru.shagzashagom.online`, so it can be installed alongside the earlier local and demo packages.

## Using the online journal

The online service starts with an empty journal. The owner creates the first administrator using the private setup code. A specialist submits a qualification document through **Войти как специалист → Подать заявку**. The administrator reviews the application, gives the specialist an activation code and publishes exercises in the library. A patient registers, completes the intake and preliminary questionnaire, then enters the activated specialist’s login under **Выбрать специалиста**. A patient can also invite a representative from settings.

The therapist can now assign a course from their phone. The patient sees the assignment, records its completion and can attach a photo or video. The therapist receives the report, reviews it and can reply by chat. Opening the journal on another phone loads the records available to the signed-in account. While open in the foreground the app checks for changes every three seconds. Chat updates appear in the open app. Exercise reminders use the phone’s Android notification settings. Server-side dates use Moscow time.

For a walkthrough with two phones, including approvals and attachments, see the [Russian test instructions](docs/online-test.md).

## Showing the demo

Choose **Посмотреть демоверсию** on the sign-in screen to open the offline sample workspace. The app creates two fictional patients and a course history relative to the device’s local date. Changes persist when switching roles and after relaunch.

1. Open **Кабинет пациента** as Анна Лебедева. Tap **Начать упражнение** for the next assignment. The towel-folding exercise opens with the prescribed duration and written steps.
2. Tap **Завершить упражнение**, choose how difficult the task felt, and save. A comment and a photo or video are optional. Return to the home screen, then tap **Сменить роль**.
3. Open **Кабинет специалиста**. Use **Проверить отчёты** under Анна’s name to open the review queue. Rate the exercise and save. Switch back to see the same report and rating in the patient’s journal.
4. Check **Прогресс** as a patient or **Открыть аналитику** as a therapist. The week view shows assignments by date. **Динамика** compares completed periods. **Отчёты** opens the exercise history.
5. The representative has a separate conversation with the therapist. The administrator can publish exercises with a photo or video and review specialist applications. **Вход и регистрация** in the demo role picker lets you try a code issued in that workspace.

The demo starts with fictional histories and text-only household tasks. In **Кабинет администратора → Библиотека упражнений**, open an exercise for editing and choose a photo or video from the device. Publish the edited exercise and select that version when prescribing a course. In a current prescription the therapist can choose **Обновить инструкцию** in the course editor and save the updated program. Earlier prescriptions retain their snapshots.

To check the new review form, open **Кабинет специалиста → Анна Лебедева → Результаты тестирования → Оценить ответы**. New demos include one pending fictional survey. Upgrades add it once to Anna’s demo record if her history still consists of the original two survey and review pairs. If the therapist has already reviewed all surveys, a demo patient can submit another from **Опрос и история оценок**.

## Accounts and courses

A new patient registers, fills in the intake form and completes the preliminary Rivermead questionnaire. The event date accepts eight digits, for example `15022024`. Patients link their therapist by login and can issue a 30-minute, single-use invitation for a representative.

A specialist submits a qualification document and keeps the application receipt. An administrator reviews the submission and issues a single-use activation code tied to the applicant’s login. It expires after 48 hours. The demo administrator starts with one pending application for «Дарья Примерова». The applicant can check the decision or supply additional information using the receipt.

The administrator manages categories and publishes versioned exercises. A therapist filters the library by category, difficulty and equipment, chooses an exercise and sets days, repetitions, duration and instructions. Each assignment preserves a snapshot of the prescribed exercise version.

Every chat message has a visible **Ответить** button. A short horizontal swipe in either direction selects the same message for a reply and focuses the composer. Both paths preserve the current draft. Tap the send arrow or swipe upward from it to send. The × beside a quote clears the reply target. Tapping a sent quote scrolls to the original message. Copy and forward are available from the message menu or by long press. Read receipts reflect when the recipient opens the conversation. Screen capture is enabled. System, light and dark appearances are available at sign-in and in settings. Local reminders are available to registered patients and representatives.

## How progress is calculated

Completion equals completed assignments divided by completed plus missed assignments. Open assignments for today become missed after local midnight. Future assignments remain separate. The therapist’s quality rating and the patient’s difficulty rating are independent fields. The proportion rated «Хорошо» uses only assessed reports.

Comparisons use the two most recently completed Monday–Sunday weeks or the two most recently completed calendar months. Differences are expressed in percentage points. A period without eligible observations has no percentage.

The Rivermead ADL questionnaire contains 31 items. The specialist sees the submitted answer for each activity and chooses a separate score. The supplied scale assigns 1 for assistance, 2 for supervision or prompts and 3 for independence. The summary accepts a specialist’s conclusion of up to 2,000 characters. Both roles can read the saved conclusion alongside the original answers and individual scores. A partial assessment requires a reason and has no total. The baseline profile summarizes independence, supervision and assistance across those activities. The app records a preliminary patient response, then calculates a confirmed total of 31–93 only when a specialist scores all 31 items. Missing responses carry no score. Trends compare complete confirmed assessments from the same scale version. The original source and its scoring rules are documented in [the scale notes](docs/sources.md).

## Build and test

Install JDK 17 or 21, Android platform 36, build tools 35.0.0 and platform tools. Set `JAVA_HOME` and `ANDROID_HOME`, or configure the SDK in Android Studio. The Gradle wrapper downloads the build dependencies on first use. On Windows, use `gradlew.bat` in place of `./gradlew`.

For the online build, put your HTTPS endpoint on a single line in `shag-server.local` at the project root or pass `-PshagServerUrl=https://your-host:18443`. For a private CA, copy its public certificate to `app/src/online/res/raw/shag_ca.pem` using the [ingress instructions](server/ingress/README.md). Git ignores both deployment files. The offline demo works without either file.

```sh
./gradlew -PshagOnline=true :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The installed app uses Android Keystore for the session credential. Account and journal changes require a successful server response. The phone uploads attachments when submitted. Videos stream on demand and support seeking. The phone downloads photos and qualification documents when opened. To reproduce the signed online APK with the existing release key, run `scripts/build-online.sh` as described in the [server operations guide](server/README.md).

To build the single-device demo and run its automated regression suite, use the following commands.

```sh
./gradlew -PshagDemoBuild=true :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
./gradlew -PshagDemoBuild=true :app:connectedDebugAndroidTest
```

The separate demo package is `ru.shagzashagom.demo`. Omitting both build properties produces the original local package `ru.shagzashagom`. Android requires the original signing key for updates to an installed package. For first-time administration of a local workspace, pass the lowercase SHA-256 digest of a private owner code with `-PshagAdminCodeHash=<digest>`. In the offline demo, the role picker provides a ready-to-use sample administrator.

Photo attachments may be up to 512 MiB (536,870,912 bytes). The default video import limit is 1 GiB (1,073,741,824 bytes). The importer checks the available storage and actual bytes during the copy. On local builds the video limit can be set with `-PshagVideoLimitBytes=<bytes>`.

## Storage and deployment

The server stores online records and attachments and enforces access to each patient’s journal. The online app keeps the signed-in account’s journal snapshot in memory and downloads attachments to app-private storage. The offline demo has its own SQLite database with AES-GCM-encrypted record payloads, private media files and fictional accounts. Its edits stay on that phone. See the [server setup guide](server/README.md) for deployment and the [1.5.0 verification record](docs/online-verification.md) for tested behavior and limitations. The [1.4.2 verification record](docs/verification.md) covers the previous offline release.

## License

The [proprietary license](LICENSE) permits authorized participants to develop, test and operate Шаг за шагом. It allows them to share compiled apps with approved users. Public redistribution of the source requires permission.

Third-party components retain their own licenses. The Gradle wrapper includes its Apache 2.0 license in `gradle/wrapper/gradle-wrapper.jar`. The [Rivermead questionnaire](docs/sources.md) and supplied branding are outside the project license.
