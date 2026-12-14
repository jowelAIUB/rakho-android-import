# CI/CD, testing and preview builds

Everything below runs on GitHub Actions. Every action is pinned to a full commit SHA, and Dependabot proposes updates weekly. Release signing keys never reach pull-request jobs.

## Test layers

| Layer | Job | What it proves | Gate |
| --- | --- | --- | --- |
| Unit | `Unit tests and coverage gate` | Editing, timing, section planning, reuse, job state, publishing and preflight rules in `:domain` | All tests pass. **100 % line coverage** enforced by Kover; branch coverage ratchet at 64 % (the rest is compiler-generated `equals`/`hashCode`/`copy`) |
| Integration (Robolectric) | `Robolectric integration tests` | Room on the bundled SQLite build, migrations, atomic commits, pruning and job leases. Media3 extractor and muxer assembling **real H.264/AAC fixture sections**, checked by the independent Python verifier. The render graph shared by preview and export. The Export Rescue screen | All tests pass with fixtures required. Coverage ratchets: `:data` 80 % lines, `:media` 42 %, `:app` 11 % (measured 81.5 %, 42.9 % and 11.8 %; Room-generated code excluded) |
| Fixture and protocol | `Fixture, verifier and host rescue protocol` | The verifier rejects duplicated, dropped and swapped frames, drift beyond one frame, truncation and profile mismatches. The host rescue proof and its failure cases | All self-tests pass |
| Build | `Lint and builds` | Android lint with warnings as errors, debug, preview and release builds, and a scan proving release and preview APKs contain no failure-injection code | No lint errors, all variants build, scan passes |
| Instrumented | `Instrumented tests (API 29 / 36)` | Connected tests on the oldest and newest supported Android releases | All pass |
| End to end | `End-to-end export on emulator (API 29 / 36)` | A standard export and a rescued export of the Dhaka Diaries fixture with the production coordinator and the emulator's real codecs. A failure is injected at frame 1,020, eight sections are reused and the result is published once. Every exported frame, join and click is decoded and checked by `verify.py` | Both exports pass the verifier |
| Workflow lint | `Workflow lint` | actionlint and shellcheck over every workflow | Clean |
| Supply chain | `Dependency review`, CodeQL | Vulnerable dependencies in pull requests; static analysis of Python and workflows (Kotlin is waiting for CodeQL to support Kotlin 2.5, issue #43) | No moderate or higher advisories |

The nightly workflow repeats the host proof at full 1080 × 1920 with both AVC and 4K HEVC fixtures, and runs the emulator export at 720p. Results are attached as artifacts.

Emulators supplement the physical-device matrix in [quality-and-release.md](quality-and-release.md). They cannot replace it: emulator codecs are software implementations.

### What "coverage" means here

`:domain` holds every rule that decides whether a saved edit, a reused section or a published file is correct. It is fully covered by line, and CI fails on a single unexecuted line (demonstrated in the commit that added the gate). Android-facing code (`:data`, `:media`, `:app`) is covered by Robolectric, instrumented and end-to-end tests. Its JVM line coverage is gated as a ratchet at the measured level, not at 100 %, because codec, surface, service and most UI paths only execute on a device. There, the emulator end-to-end job runs them against the real media stack.

CI retries a Gradle command only when its log shows a repository error, such as HTTP 429 from Maven Central ([gradle_retry.sh](../tools/ci/gradle_retry.sh)). Test and compile failures fail immediately.

## Android 17 (API 37) emulator

Testers run Android 17, so CI runs **Device tests on emulator (API 37)** on every pull request: the app smoke test, editor preview playback, and trim then undo. Before it became required, it passed 10 of 10 runs.

Video **exports are not tested on the Android 17 emulator**. That is an emulator defect, not an app one, established over 13 CI experiments (issue #56):

- `google_apis` 37.0 cannot install apps: `system_server` drops the install (`Broken pipe`, `User 0 is not ready`). `google_atd` and `default` install and run.
- Every export then fails on every image and GPU mode (`swiftshader_indirect`, `guest`, `angle_indirect`). The emulator's graphics mapper aborts the encoder process when it reads a GPU colour buffer:
  `mapper.ranchu: Assertion failed: !rcEnc->featureInfo()->hasReadColorBufferDma` → `Codec2 component "c2.android.avc.encoder" died`. Hosts without the `ReadColorBufferDma` feature, such as GitHub's Linux runners, hit this. Other projects report the same abort.
- Encoding without the GPU (raw `MediaCodec` with byte buffers) passes. Real phones use their vendor's mapper, not `mapper.ranchu`.

Exports are frame-verified on API 29 and 36 instead. The nightly **Full device suite on Android 17** job runs every end-to-end test there and lists each result. When its exports pass, promote them to the required job.

Two lessons now apply to every emulator job:

- `tools/ci/wait_for_device.sh` waits for three consecutive healthy checks (current user, user storage unlocked, package manager), not just `sys.boot_completed`.
- `tools/ci/assert_tests_ran.py` fails a job in which no test ran. Gradle reports success when the APK never installed (#77).

## Screenshot tests

`app/src/test/kotlin/app/rakho/ScreenshotTest.kt` draws every screen and key state with
[Roborazzi](https://github.com/takahirom/roborazzi) on Robolectric's native graphics (issue #58):
Welcome, Studio (empty and with projects), Projects, Exports, Settings, export in progress, export
failed with Rescue, the editor timeline (nothing, a clip and a caption selected), the caption
editor on the preview, Trim, the export sheet (normal and with an unsupported quality), and the
volume and music sheets. Each is taken four ways: a typical phone (411 dp), **200 % text**,
**Bangla**, and a **narrow 360 dp** phone, 68 screenshots in all. Data and the clock are fixed, so a
golden changes only when the UI does.

The goldens are the PNGs in `app/src/test/screenshots/`. The Robolectric job runs with
`-Proborazzi.test.verify=true`, so any changed pixel fails the build. The job summary then lists
the changed screenshots, and the **screenshot-diffs** artifact holds `<name>_compare.png` for each:
golden, diff and new picture side by side. A 4 dp padding change on the Studio screen fails the 8
Studio screenshots and nothing else.

**Updating goldens** after an intended UI change:

1. On your branch, run **Actions → Record screenshots → Run workflow** (or
   `gh workflow run screenshots.yml --ref <branch>`). It records on the same runner image that
   verifies, and commits the changed PNGs to the branch. It refuses to run on `main`.
2. Look at the changed PNGs in the pull request's file view before merging.
3. Commits made by the workflow's token do not start CI, so push any commit (or re-run CI) to
   verify the new goldens.

Locally: `./gradlew :app:recordRoborazziDebug --tests 'app.rakho.ScreenshotTest'` records, and
`./gradlew :app:testDebugUnitTest -Proborazzi.test.verify=true` compares. Pictures recorded on
another OS may differ slightly in text anti-aliasing; the workflow's are the reference.

## Code scanning

CodeQL, the lint SARIF upload and dependency review need a public repository, or GitHub Code Security on a private one. Dependency review also needs **Settings → Advanced Security → Dependency graph** turned on, or it fails with `Forbidden`. For a private repository with Code Security, set the repository variable `CODE_SCANNING` to `true` under **Settings → Secrets and variables → Actions → Variables**. Until then they are skipped. Lint still fails the build on any error.

## Branch protection

`main` must only change through pull requests whose checks all passed. A repository admin applies this once, and again after any CI matrix change (for example a new emulator API level):

1. **Settings → Advanced Security → Dependency graph**: turn it on. Without it, `Dependency review` fails with `Forbidden`.
2. Preview the rule, then apply it:

   ```bash
   tools/ci/protect_main.sh --with-dependency-review --dry-run
   ```

   ```bash
   tools/ci/protect_main.sh --with-dependency-review
   ```

The script requires every job of the newest green **CI** and **CodeQL** runs on `main` (the names always match the workflows, matrix included), plus `Dependency review`. It also requires an up-to-date branch, linear history (squash or rebase merges) and resolved conversations. It blocks force pushes and deletion, and applies to admins too. Reviews are not required while there is one maintainer. Preview APK builds are not required checks: they run only after a push.

## Preview APK for testers

Every push to `main` or a `claude/**` branch runs **Preview APK**. Branch builds stop after step 3, so the release only ever holds merged code. The workflow:

1. Builds the `preview` variant: release code with R8 shrinking, application ID `app.rakho.preview`, installable beside a future Play build.
2. Scans it for test hooks.
3. Attaches it to the workflow run as an artifact.
4. On `main` only, publishes it to the rolling **preview** prerelease. The newest build of merged code is always at:

   `https://github.com/<owner>/<repo>/releases/download/preview/rakho-preview.apk`


**Stable signing (recommended).** Without these repository secrets, previews are signed with the runner's debug key, so each new preview must be installed after uninstalling the last. Create a separate preview key (never the Play upload key):

```sh
keytool -genkeypair -v -keystore preview.jks -alias preview -keyalg RSA -keysize 4096 -validity 9125
base64 -w0 preview.jks
```

Add `RAKHO_PREVIEW_KEYSTORE_BASE64`, `RAKHO_PREVIEW_STORE_PASSWORD`, `RAKHO_PREVIEW_KEY_ALIAS` and `RAKHO_PREVIEW_KEY_PASSWORD` under **Settings → Secrets and variables → Actions**.

**Feedback.** Testers use the **Preview feedback** issue form, which asks for the preview version, phone, Android version, area and severity, and reminds them to keep private footage out.

## Release

Pushing a tag `vX.Y.Z` runs **Release** in the protected `play-release` environment. Add required reviewers to that environment and keep the upload key secrets there, not in repository secrets. The job:

- runs lint and the tests;
- builds a signed bundle and APK, and verifies both signatures;
- scans for test hooks;
- records SHA-256 digests and a build provenance attestation;
- keeps R8 mappings as a private artifact;
- drafts a GitHub release.

Optionally, `workflow_dispatch` with a Play track uploads a **draft** to Google Play using `PLAY_SERVICE_ACCOUNT_JSON`. Publishing stays a manual decision recorded in the release issue.

## Running the checks locally

```sh
./gradlew :domain:test :domain:koverVerify
python3 tools/fixture/generate.py --out fixtures/dhaka-diaries-small --width 270 --height 480
python3 tools/fixture/rescue_proof.py --fixture fixtures/dhaka-diaries-small --work fixtures/dhaka-diaries-small/rescue
./gradlew -Prakho.requireFixtures=true testDebugUnitTest lint assembleDebug assemblePreview
python3 -m unittest discover -s tools/fixture
```

With an emulator or device attached:

```sh
python3 tools/fixture/generate.py --out fixtures/e2e --width 360 --height 640 --no-reference
bash tools/ci/emulator_export.sh fixtures/e2e evidence
python3 tools/fixture/verify.py evidence/rescued.mp4
```
