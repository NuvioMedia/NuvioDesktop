# Test report: decode HTML entities in add-on metadata text

Branch: `fix/decode-html-entities-addon-meta` (uncommitted working tree). Date: 2026-12-07.

## Verdict

**Pass on every platform that can run here.** The change works as the spec describes on the JVM. All 54 tests in the
three target classes pass on desktop JVM, including 19 edge-case tests added during this review. The full desktop
suite (2,273 tests) has 6 failures. None of them come from this change: 5 also fail on their own on this Windows host,
and 1 depends on test order and passes when run alone. Static review found no bugs in the production code.

Not verified here: Android host tests (no Android SDK on this machine) and iOS (needs macOS). See "Not verified".

## Environment

| Item | Value |
|---|---|
| OS | Windows 11 Home, build 26300 (amd64) |
| JDK | Oracle JDK 27.0.1.1 (`JAVA_HOME=C:\Program Files\Java\jdk-27.0.1.1`), used as both launcher and daemon JVM |
| Gradle | 9.4.1 wrapper (Kotlin DSL 2.3.0). It ran on JDK 27 without problems, so no toolchain or foojay provisioning was needed |
| Android SDK | **None installed** (no `ANDROID_HOME`, no `%LOCALAPPDATA%\Android\Sdk`) |
| Windows player bridge inputs | WebView2 headers and libs are missing, so `buildWindowsPlayerBridge` fails. It is not needed by these tests and was excluded with `-x` |

### Workarounds (nothing installed, no tracked file changed)

1. `--configure-on-demand`. Without it, configuring `:androidApp` fails with "SDK location not found".
2. A temporary, **empty** `local.properties` (the file is gitignored). `:composeApp:generateRuntimeConfigs` declares
   it as a required input file even though it reads it as optional. The file was **deleted after the runs**.
3. `-x :composeApp:buildWindowsPlayerBridge` (native DLL for the video player, which needs WebView2).

## Commands

All commands ran in PowerShell from the repo root, after `$env:JAVA_HOME='C:\Program Files\Java\jdk-27.0.1.1'`.

```powershell
.\gradlew.bat :composeApp:tasks --all --console=plain --configure-on-demand
.\gradlew.bat :composeApp:compileCommonMainKotlinMetadata --console=plain --configure-on-demand
.\gradlew.bat :composeApp:desktopTest --tests "com.nuvio.app.core.format.HtmlEntitiesTest" --tests "com.nuvio.app.features.details.MetaDetailsParserTest" --tests "com.nuvio.app.features.home.HomeCatalogParserTest" -x :composeApp:buildWindowsPlayerBridge --console=plain --configure-on-demand
.\gradlew.bat :composeApp:desktopTest -x :composeApp:buildWindowsPlayerBridge --console=plain --configure-on-demand --continue
.\gradlew.bat :composeApp:desktopTest --tests "com.nuvio.app.features.servers.ServerCatalogTest" --tests "*NativePlayerControllerTeardownTest" --tests "*DesktopCacheTest" --tests "*LinuxUpdateInstallTest" -x :composeApp:buildWindowsPlayerBridge --console=plain --configure-on-demand --continue
.\gradlew.bat :composeApp:testAndroidHostTest --tests "com.nuvio.app.core.format.HtmlEntitiesTest" --tests "com.nuvio.app.features.details.MetaDetailsParserTest" --tests "com.nuvio.app.features.home.HomeCatalogParserTest" --console=plain --configure-on-demand
```

Confirmed task names: `desktopTest`, `testAndroidHostTest` (plus the `testAndroid` aggregate), `iosSimulatorArm64Test`,
`allTests`, `compileCommonMainKotlinMetadata`, `compileKotlinIosSimulatorArm64`, `compileTestKotlinDesktop`.

## Results per platform

Counts come from `composeApp/build/test-results/desktopTest/*.xml`.

| Platform | Task | Tests | Passed | Failed | Skipped | Duration | Result |
|---|---|---|---|---|---|---|---|
| Common metadata (closest to iOS on Windows) | `compileCommonMainKotlinMetadata` | n/a | n/a | n/a | n/a | ~40 s | **Fails before this change too**: 18 errors in unrelated files, none in the changed files (details below) |
| Desktop JVM (Windows/macOS/Linux share one target), target classes | `desktopTest --tests …` | 54 (HtmlEntitiesTest 18, MetaDetailsParserTest 27, HomeCatalogParserTest 9) | 54 | 0 | 0 | 26 s build, about 0.1 s of tests | **PASS** |
| Desktop JVM, full suite | `desktopTest` | 2,273 (314 classes) | 2,252 | 6 | 15 | 44 s build, about 41 s of tests | 6 failures, none caused by this change (details below) |
| Android host (Robolectric) | `testAndroidHostTest` | 0 | n/a | n/a | n/a | <1 s | **BLOCKED**: `Could not determine the dependencies of task ':composeApp:testAndroidHostTest'. > SDK location not found. Define a valid SDK location with an ANDROID_HOME environment variable or by setting the sdk.dir path in your project's local properties file` |
| iOS simulator (Kotlin/Native) | `iosSimulatorArm64Test` | n/a | n/a | n/a | n/a | n/a | **Not runnable on Windows.** The task exists, but Gradle prints "Build on a compatible host platform for this target/cinterop combination" |

### commonMain metadata compilation

`compileCommonMainKotlinMetadata` fails with 18 errors. All of them are in files this change does not touch:
`ControllerFocusEngine.kt`, `ControllerModels.kt`, `PlatformVirtualKeyboard.kt`, `ControllerSoundPlayer.kt`,
`ComposePopupFocus.kt`, `MpvErrorLog.kt` and `PlayerControllerBridge.kt`. The errors are unresolved `System`,
`Volatile` and `synchronized`, plus the deprecated `Synchronized` annotation, all JVM-only APIs. There are **no
diagnostics for `HtmlEntities.kt`, `MetaDetailsParser.kt` or `HomeCatalogParser.kt`**. K2 reports every error across
the whole compilation, so the new code did resolve against the common stdlib. Treat this as strong evidence only, not a
proof that it compiles on iOS. The helper has no imports and uses only common stdlib: `indexOf`, `substring`,
`StringBuilder.appendRange`, `Char(Int)`, `Char.digitToIntOrNull(radix)`, `CharArray.concatToString`, `minOf` and `mapOf`.

### Full desktop suite failures (none caused by this change)

| Test | Failure | Reproduces alone? | Why it is unrelated |
|---|---|---|---|
| `DesktopCacheTest.jar_resources_are_installed_once_per_entry_version` | `FileSystemException … second.jar: The process cannot access the file because it is being used by another process` | Yes | Windows file locking on a JAR in `%TEMP%` |
| `NativePlayerControllerTeardownTest.sourceGapsDisposeSuccessfulSupersededCreatesBeforeReplacementPublication` | `Expected value to be true` | Yes | Desktop native player teardown, which does not touch the parsers |
| `LinuxUpdateInstallTest` (3 tests) | `expected:<[xdg-open, /tmp/updates/Nuvio.rpm]> but was:<[xdg-open, C:\tmp\updates\Nuvio.rpm]>` and similar | Yes | Linux-only paths built with `java.io.File` on a Windows host |
| `ServerCatalogTest.catalogDetailsSettingUsesCompatibleIdsOnly` | `expected:<[tmdb:278, …]> but was:<[tt0111161, …]>` | **No, passes alone** (11/11) | Depends on test order through shared singleton state, and it compares ids, which this change does not decode. `ServerCatalog` does not use either parser. Only `MetaDetailsRepository`, `CatalogData` and the tests reference the changed code |

None of these test files import or exercise `decodeHtmlEntities`, `MetaDetailsParser` or `HomeCatalogParser`.

## Static review

- **Correctness and single pass:** the loop copies text between references and resumes scanning after the `;`, so
  decoded output is never scanned again. `&amp;apos;` becomes `&apos;` and `&amp;#39;` becomes `&#39;`. After a failed
  reference, scanning resumes at `& + 1`, so `&&amp;` becomes `&&` and `&amp&lt;` becomes `&amp<`.
- **Fast path:** `indexOf('&') < 0` returns `this`. When there is an `&` but no valid reference, it also returns
  `this` without allocating.
- **Bounds:** `referenceEnd` scans at most 33 characters past `&` and stops at the first character that is not
  `[A-Za-z0-9]` (`#` is allowed only right after `&`). A trailing `&` cannot cause an index error. Numeric references
  are limited to 7 decimal or 6 hex digits, so the `Int` cannot overflow (9,999,999 and 0xFFFFFF).
- **Code-point validation:** values must be 1..0x10FFFF and outside 0xD800..0xDFFF. Supplementary code points are
  written as a manual surrogate pair, and both 0x10000 and 0x10FFFF were checked.
- **Ids and URLs stay raw:** `id`, `type`, `imdb_id`, `poster`, `background`, `logo`, `website`, links
  `category`/`url`, video `id`/`thumbnail`/`released`, trailer `key`/`id`/`site`/`type`, cast `photo` and embedded
  streams all still use `string()`. Tests now cover each of these.
- **Decoding before dedupe:** `stringList`, `stringListOrCsv`, `people()` and `links()` decode at read time, so
  `mergePeople` and `.distinct()` see decoded names. The CSV forms decode after `split(',')`.
- **Common stdlib only:** no `java.*`, `String.format`, `appendCodePoint` or `Character.*`.

### Deviations and observations (not bugs against the approved spec)

1. **`decodeHtmlEntitiesOrNull()` from spec section 4.1 was not added.** Nothing needs it, because `text()` uses
   `?.decodeHtmlEntities()`. This is harmless, but the spec and code differ.
2. **`HomeCatalogParser` genres are still raw** (`HomeCatalogParser.kt:60-62`). The spec limits this parser to
   `name`/`description`, so this matches the spec. However, `MetaPreview.genres` is displayed in
   `HomeHeroMetaRows.kt:53` and `HomePosterHoverPreview.kt:529` when details are missing (`HomeHeroMetaRepository.kt:118`).
   A catalog genre such as `Action &amp; Adventure` would still show raw there, while the details screen decodes it.
   Consider extending scope.
3. **Behaviour change:** a catalog item whose `name` decodes to blank (for example `"&nbsp;"`) is now skipped, as are
   cast or genre entries that decode to whitespace. This is reasonable, and the new tests pin it down.
4. Numeric references with more than 7 decimal or 6 hex digits, including zero-padded ones like `&#00000039;`, stay raw.
   The spec chose this, while browsers would decode them. It is unlikely to matter.

## Tests added during this review

**`commonTest/.../core/format/HtmlEntitiesTest.kt`** (+10)
- `references at the very start and end of the text are decoded`: `&lt;b&gt;`, a string that is a single entity, and `&nbsp;` alone.
- `adjacent references are all decoded`: `&lt;&gt;`, `&#39;&#x27;`, `&&amp;`, `&amp&lt;`.
- `a trailing or incomplete ampersand is left untouched`: `&`, `R&`, `&#`, `&#x`, `&#x;`, `&#x1F600` (no `;`), `& amp;`, `&#-1;`, `&#+39;`, `&#3 9;`.
- `the highest valid code point is decoded and the next one is not`: `&#1114111;`, `&#x10FFFF;`, lowercase hex, `&#x10000;`, `&#xFFFF;`, `&#1114112;`, `&#x110000;`.
- `surrogate code points are left untouched`: `&#xDFFF;`, decimal surrogates, an encoded surrogate pair, and the neighbours `&#xD7FF;`/`&#xE000;`, which decode.
- `numeric references are capped at seven decimal or six hex digits`: the boundaries at 7/8 and 6/7 digits, and `&#xFFFFFFFF;`.
- `named entities are case sensitive`: `&AMP;`, `&Apos;`, `&LT;`, `&NBSP;`, `&EACUTE;` stay raw; `&Eacute;` decodes.
- `a name longer than the scan bound is left untouched and later references still decode`.
- `an encoded numeric reference is decoded only once`: `&amp;#39;` becomes `&#39;`, and `&amp;lt;` becomes `&lt;`.
- `text with an ampersand but no valid reference keeps its content`.

**`commonTest/.../features/details/MetaDetailsParserTest.kt`** (+7)
- `parse does not split a comma separated cast on an encoded comma`: `&#44;`/`&#x2C;` in the CSV forms of cast and writer.
- `parse drops names that decode to whitespace only`: `&nbsp;` in genres, top-level cast, CSV director, and `app_extras` name and character.
- `parse decodes app extras directors and string cast and de-duplicates them with links`: `app_extras.directors`/`writers`/string cast plus links categories `Directors`/`Actor`.
- `parse keeps ids urls and machine values raw`: id, imdb_id, logo, website, releaseInfo, runtime, link category and url, video id/thumbnail/released, trailer key/id/site/type.
- `parse leaves embedded stream text raw`: pins the out-of-scope stream `name`/`description`/`url`.
- `parse decodes the episode name fallback and description fallback`.
- `parse decodes awards and language`.

**`commonTest/.../features/home/HomeCatalogParserTest.kt`** (+2)
- `parse catalog response keeps a name made only of entities and drops one that decodes to blank`.
- `parse catalog response keeps ids and image urls raw`: id, banner, logo, landscapePoster, releaseInfo.

Spec test plan items 1-16 were already covered by the original tests. The additions cover the edge cases above.

## Not verified, and how to verify

1. **Android host tests.** On a machine with the Android SDK (or after setting `sdk.dir`), run
   `gradlew :composeApp:testAndroidHostTest --tests "com.nuvio.app.core.format.HtmlEntitiesTest" --tests "com.nuvio.app.features.details.MetaDetailsParserTest" --tests "com.nuvio.app.features.home.HomeCatalogParserTest"`,
   then the full `testAndroidHostTest`. Android CI uses JDK 17.
2. **iOS.** On a Mac with Xcode, run `./gradlew :composeApp:iosSimulatorArm64Test`. This is the only real check of
   Kotlin/Native compile and run. `.github/workflows/ios-test-build.yml` is `workflow_dispatch` only and runs
   `scripts/build-ios-ipa.sh` (xcodebuild of an unsigned IPA). It **does not run any tests**, so it would show only that
   commonMain, including the helper, compiles for iOS. It would not exercise commonTest.
3. **Windows toolchain.** These runs used JDK 27. Desktop CI uses JDK 25, so re-run `desktopTest` there if needed.
4. **Manual UI check** (spec section 6). Turn TMDB enrichment off (Settings > TMDB) and open a title whose add-on meta
   has `&apos;` in the cast. The cast card should read "Ed O'Neill" with the initials "EO". Also check a catalog card
   with `&amp;` in the title. Spot-check Android, iOS and one desktop OS.
