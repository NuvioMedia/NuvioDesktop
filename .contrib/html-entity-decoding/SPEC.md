# Spec: decode HTML entities in add-on metadata text

Status: **draft, awaiting approval**. No source files have been changed.

## 1. Summary

Add-on (Stremio) meta payloads sometimes ship HTML-escaped text, e.g. `"Ed O&apos;Neill"`. Nuvio stores those strings
exactly as received, so the escape sequence reaches the UI. The fix adds one small, pure-Kotlin `decodeHtmlEntities()`
helper in `commonMain` and applies it in the two add-on JSON parsers, to display-text fields only. URLs and ids are
not touched.

**Symptom:** Details screen > Cast row shows a card with a plain initials avatar "EO" (no photo). The name under it
reads "Ed O&apos;…", cut off by the one-line ellipsis. It should read "Ed O'Neill".

## 2. Root cause

### Data flow (paths relative to `composeApp/src/commonMain/kotlin/com/nuvio/app/`)

1. `features/details/MetaDetailsRepository.kt:295` calls `MetaDetailsParser.parse(payload)` on the add-on's `/meta` JSON.
2. `features/details/MetaDetailsParser.kt:68`: every field goes through
   `private fun JsonObject.string(name) = this[name]?.jsonPrimitive?.contentOrNull`, which returns the raw value.
   The list readers `stringList` (L74) and `stringListOrCsv` (L77) are just as raw.
3. Cast is built in `cast()` (L148-163) from three sources, all raw:
   `app_extras.cast` via `people()` (L184-214, reads `name`/`character`), the top-level `"cast"` string list, and
   `links` with category cast/actor/actors (`links()` L90-97, `MetaLink(name = …)`). Only the `app_extras` form can
   carry a `photo`. `mergePeople()` (L216-235) dedupes on `name.trim().lowercase()`.
4. `features/details/MetaDetailsRepository.kt:297`: `TmdbMetadataService.enrichMeta(...)` runs inside
   `withTimeoutOrNull(TMDB_ENRICH_TIMEOUT_MS)`. In `features/tmdb/TmdbMetadataService.kt:807` (`applyEnrichment`),
   L849 does `cast = enrichment.people.ifEmpty { updated.cast }`, so the add-on cast survives whenever TMDB returns nothing.
5. `features/details/MetaDetailsScreen.kt:2667-2668` passes `meta.cast` into `DetailCastSection`.
   In `features/details/components/DetailCastSection.kt`, `CastItem` shows the photo if `person.photo != null`
   (L184), otherwise `person.name.initials()` (L193, defined at L267-274). The name `Text` is at L200-208
   (`maxLines = 1`, ellipsis) and the role `Text` at L211-220.

### Why only some titles/people

- TMDB cast always has photos. A card with initials only means `photo == null`, so the person came from the add-on
  list (top-level `"cast"` or `links`). The add-on value is shown only when TMDB enrichment does not replace it:
  TMDB credits off, no TMDB match, an empty credits list, or a timeout.
- Only add-ons that scrape or forward HTML (IMDb-derived sources, for example) send escaped text. Even then, only
  names that contain `'`, `&`, `"`, accents and similar characters change. "Ed O'Neill" is affected and "Tom Hanks" is not.

### "Encoding" vs. HTML-entity escaping

The bytes are valid UTF-8 and Ktor/kotlinx.serialization decode them correctly. The JSON string really holds the
nine ASCII characters `&apos;`, an HTML/XML escape applied upstream. This is not a charset problem (it would look like
`Ã©` or `�`), so changing response charsets would not help. The text has to be HTML-entity-decoded after JSON parsing.

## 3. Scope

**In scope.** Decode these fields:

| Parser | Fields |
|---|---|
| `MetaDetailsParser` | `name`, `description`, `genres`, `country`, `awards`, `language`; `director` and `writer` (all forms); cast `name` + `character`/role (all forms); `links[].name`; `videos[].title`/`name`, `videos[].overview`/`description`; `trailers[].name`, `trailers[].displayName` |
| `HomeCatalogParser` (`features/home/HomeCatalogParser.kt`) | preview `name` (L40), `description` (L55) |

**Out of scope. Must NOT be decoded:**
- Ids and keys: `id`, `type`, `imdb_id`, `defaultVideoId`, trailer `key`/`source`/`ytId`, `links[].category`.
- URLs: `poster`, `background`, `landscapePoster`, `logo`, `banner`, `thumbnail`, `seasonPoster`, cast `photo`,
  `links[].url`, `website`, and all stream fields (`url`, `externalUrl`, `infoHash`, headers). In a URL, `&amp;` may
  be meaningful, so the value has to stay byte-exact.
- Machine values: `releaseInfo`, `released`, `imdbRating`, `runtime`, `status`, `posterShape`, trailer `site`/`type`.
- Embedded stream `name`/`description` (L340-376). These are display text, but they belong to the stream UI, so they
  are left for a follow-up (see open questions).
- Media-server mappers (Plex, Jellyfin/Emby, Silo). These are JSON APIs that do not escape HTML.
- Subtitle parsers: `features/player/PlayerSubtitleCueParser.kt:325` `normalizeCueText` and
  `features/autosync/AutoSyncSubtitleCueParser.kt:830` `normalizeCueTextFast`. They are unchanged here. A later fix
  could reuse the helper: the first one replaces `&amp;` before `&lt;`, so it double-decodes `&amp;lt;` to `<`.

## 4. Fix design

### 4.1 Helper: `core/format/HtmlEntities.kt` (new)

The `core/format/` package exists (`LocalDateTimeDisplay.kt`, `ReleaseDateDisplay.kt`) and uses top-level functions in
`package com.nuvio.app.core.format`. The new file follows the same pattern:

```kotlin
package com.nuvio.app.core.format

/** Decodes HTML character references in display text. Single pass; unknown or malformed references are kept as-is. */
fun String.decodeHtmlEntities(): String
fun String?.decodeHtmlEntitiesOrNull(): String? = this?.decodeHtmlEntities()   // convenience for nullable reads
```

Behaviour:
- **Fast path.** If there is no `'&'` (`indexOf('&') < 0`), return `this`, the same instance with no allocation.
  This is the common case for every field.
- **Single pass, left to right,** into a `StringBuilder`. Decoded output is never scanned again, so
  `"&amp;apos;"` becomes `"&apos;"` and not `"'"`.
- **Named entities** (case-sensitive, as in HTML): `amp` `lt` `gt` `quot` `apos` `nbsp`, plus a short typographic and
  Latin-1 set that IMDb/HTML sources actually emit: `ndash` `mdash` `hellip` `lsquo` `rsquo` `ldquo` `rdquo` `laquo`
  `raquo` `middot` `bull` `copy` `reg` `trade` `deg` `eacute` `egrave` `aacute` `agrave` `iacute` `oacute` `uacute`
  `ntilde` `ccedil` `ouml` `uuml` `auml` (and capitalised forms of the accented letters). That is about 40 entries in
  a `Map<String, String>`. The full HTML5 table (about 2,200 entries) is not worth the binary size. Numeric forms
  already cover anything else.
- **`&nbsp;` becomes a regular space (U+0020).** All decoded fields are display text in one-line labels. `initials()`
  splits on `" "`, and `mergePeople` dedupes on the name. With U+00A0, `"Ed&nbsp;O'Neill"` would produce the initials
  "ED" and would not dedupe against `"Ed O'Neill"`. This also matches the existing subtitle parsers.
- **Numeric:** decimal `&#39;` and hex `&#x27;` / `&#X27;`. The value must be in 1..0x10FFFF and outside the
  surrogate range 0xD800..0xDFFF, otherwise the reference stays untouched. Digits are capped (at most 7 decimal or
  6 hex) so huge inputs cannot overflow.
- **Malformed references stay untouched:** unknown names, missing `;` (`"Tom &amp Jerry"`), empty names (`"&;"`, `"&#;"`),
  and a lone `&` (`"Fast & Furious"`). The name scan is bounded (about 32 chars) so a stray `&` in a long description
  is never scanned to the end.

**Multiplatform constraint.** The code uses only common Kotlin stdlib (`String`, `Char`, `StringBuilder`, `Map`,
`Char(code)`, `digitToIntOrNull`). It does not use `java.*`, `String.format`, `Character.toChars`, `appendCodePoint`
or `ksoup`/`Entities.unescape`. ksoup is a dependency only of `desktopMain`, Android `full` and iOS `full`, not of
`commonMain` or the store flavors. A supplementary code point is written as a manual surrogate pair:

```kotlin
if (cp < 0x10000) sb.append(Char(cp)) else {
    val v = cp - 0x10000
    sb.append(Char(0xD800 + (v shr 10))); sb.append(Char(0xDC00 + (v and 0x3FF)))
}
```

### 4.2 Apply in `MetaDetailsParser`

Add a decoding accessor and keep `string()` raw for ids and URLs:

```diff
     private fun JsonObject.string(name: String): String? =
         this[name]?.jsonPrimitive?.contentOrNull
+    /** Display text: HTML entities decoded. Never use for ids/URLs. */
+    private fun JsonObject.text(name: String): String? = string(name)?.decodeHtmlEntities()

-            name = meta.requiredString("name"),
+            name = meta.requiredString("name").decodeHtmlEntities(),
-            description = meta.string("description"),
+            description = meta.text("description"),
             poster = meta.string("poster"),                 // unchanged: URL
             ...country / awards / language -> text(...)
```

- `stringList` and `stringListOrCsv` decode each item. These lists are only used for display (`genres`, `director`,
  `writer`, `cast`). In the CSV branch, decoding happens **after** `split(',')`, so `&#44;` cannot split a name.
- `people()`: `name` and `character` use `text()`, and the bare-string branches decode too. `photo` stays `string()`.
- `links()`: `name = link.text("name")`, while `category` and `url` stay raw.
- `videos()`: `title`/`name` and `overview`/`description` use `text()`. `trailers()`: `name` and `displayName` use `text()`.
- Decoding happens at read time, so `mergePeople` and `.distinct()` see decoded names, and `"Ed O'Neill"` (TMDB or
  another source) and `"Ed O&apos;Neill"` collapse into one entry.

### 4.3 Apply in `HomeCatalogParser`

The same `text()` accessor is used for `name` (L40) and `description` (L55). `id`, `type`, `poster`, `banner`,
`logo` and other fields stay raw. This covers poster cards, hero and catalog rows on every platform.

### 4.4 UI

No change. `CastItem` computes `initials()` from the decoded name, so the card reads "EO" / "Ed O'Neill".

## 5. Platform coverage (Android phone/TV, iOS, Windows, macOS, Linux)

- The helper (`core/format`), both parsers, `MetaPerson`, `DetailCastSection` and `MetaDetailsScreen` all live in
  **`commonMain`**, which every target compiles (Android, `iosArm64`/`iosSimulatorArm64`, `jvm("desktop")`).
- I grepped every platform source set (`androidMain`, `iosMain`, `desktopMain`, `windowsDesktopMain`,
  `nonWindowsDesktopMain`, `fullCommonMain`, `androidFull`, `iosFull`, `androidPlaystore`, `iosAppStore`) for
  `MetaPerson`, `MetaDetailsParser`, `HomeCatalogParser`, `"cast"`, `.cast`, `cast =`, `CastItem`,
  `DetailCastSection`, `initials(` and `unescape`/`Entities`. **No Kotlin matches.** The only hits were binary
  strings inside bundled macOS/Windows libmpv/ffmpeg libraries under `desktopMain/native/`, which are irrelevant.
- `iosApp` Swift: the only match is `unsafeBitCast` in `iosApp/Player/MPVPlayerBridge.swift`, which is player code.
  iOS has no native cast UI or meta parsing, so iOS renders the shared Compose `DetailCastSection`.
- No platform-specific path bypasses the shared parsers, so one `commonMain` change fixes all five platforms.

## 6. Test plan

### Unit tests (all in `commonTest`, kotlin.test, backtick sentence names, matching the existing style)

**New `commonTest/kotlin/com/nuvio/app/core/format/HtmlEntitiesTest.kt`**
1. Each basic named entity: `&amp; &lt; &gt; &quot; &apos;` → `& < > " '`.
2. `&nbsp;` → U+0020. A typographic sample: `&rsquo; &mdash; &hellip; &eacute;` → `’ — … é`.
3. Decimal `&#39;`, hex `&#x27;`, uppercase `&#X27;`, and `&#233;` → `é`.
4. Supplementary: `&#x1F600;` and `&#128512;` → `"😀"`.
5. No double decode: `&amp;apos;` → `&apos;`, and `&amp;amp;` → `&amp;`.
6. Left untouched: `&bogus;`, `&amp` (no `;`), `&;`, `&#;`, `&#xZZ;`, `&#0;`, `&#xD800;`, `&#x110000;`, `&#99999999999;`, and `"Fast & Furious"`.
7. Fast path: `"Ed O'Neill"` returns the same instance (`assertSame`). Plain Unicode (`"Amélie 東京"`) is unchanged.
8. Mixed: `"Tom &amp; Jerry&#8217;s"` → `"Tom & Jerry’s"`.

**`features/details/MetaDetailsParserTest.kt` (new cases)**
9. Top-level `"cast": ["Ed O&apos;Neill"]` → `cast[0].name == "Ed O'Neill"`, `photo == null`.
10. `"cast": "Ed O&apos;Neill, Sof&iacute;a Vergara"` (CSV form) → two decoded names.
11. `links` with `{"name":"Ed O&#39;Neill","category":"Cast","url":"stremio:///search?q=Ed%20O&amp;x=1"}` → the
    person and `links[0].name` are decoded, and `links[0].url` stays byte-exact (still contains `&amp;`).
12. `app_extras.cast` object with `"character":"Jay &quot;Pritchett&quot;"` and `photo` with `&amp;` → name and role
    decoded, photo raw.
13. Dedupe: `app_extras.cast` `"Ed O'Neill"` (with photo) plus top-level `"Ed O&apos;Neill"` → one person, photo kept.
14. `director`/`writer` lists and `links` with category Director/Writer → decoded and de-duplicated.
15. `name`, `description`, `genres`, episode `title`/`overview`, and trailer `name` → decoded. `poster`/`background`
    URLs containing `&amp;` stay raw.

**`features/home/HomeCatalogParserTest.kt` (new cases)**
16. Preview `name: "Tom &amp; Jerry"`, `description` with `&quot;` → decoded. `poster` with `&amp;` stays raw.

### Running per platform

The shared tests run on each target. Exact task names come from the KMP + `androidKotlinMultiplatformLibrary` plugin
conventions (`jvm("desktop")`, `withHostTest`, `iosSimulatorArm64`). I could **not** confirm them by running Gradle
here: `gradlew.bat` failed with `JAVA_HOME is not set`. Before relying on the names, confirm with
`gradlew.bat :composeApp:tasks --group verification`.

| Target | Task | Runs on this Windows PC? |
|---|---|---|
| JVM / desktop (Windows, macOS, Linux share one JVM target) | `:composeApp:desktopTest` | Yes |
| Android host (Robolectric, phone + TV share code) | `:composeApp:testAndroidHostTest` | Yes |
| iOS simulator (Kotlin/Native) | `:composeApp:iosSimulatorArm64Test` | **No.** Needs macOS + Xcode. Run on a Mac or in CI (`.github/workflows/ios-test-build.yml` runs on macOS) |

Windows commands (set `JAVA_HOME` to a JDK first):

```bat
gradlew.bat :composeApp:desktopTest --tests "com.nuvio.app.core.format.HtmlEntitiesTest" --tests "com.nuvio.app.features.details.MetaDetailsParserTest" --tests "com.nuvio.app.features.home.HomeCatalogParserTest"
gradlew.bat :composeApp:testAndroidHostTest --tests "com.nuvio.app.core.format.HtmlEntitiesTest"
```

On a Mac: `./gradlew :composeApp:iosSimulatorArm64Test`. This is the only check that proves the helper compiles and
runs on Kotlin/Native, which the no-`java.*` rule depends on.

**Manual check:** open a title whose add-on meta has `&apos;` in the cast with TMDB enrichment off
(Settings > TMDB). The cast card should read "Ed O'Neill" with initials "EO". Spot-check Android, iOS and one desktop OS.

## 7. Risks and edge cases

- **Literal "&" text.** A bare `&` ("Fast & Furious", "R&D") is never followed by a valid `name;`, so it is left
  alone. A false positive needs text that literally contains something like `&copy;`, which is very unlikely in a
  title or description.
- **A title literally meant to show "&amp;"** (for example a show about HTML) would now display "&". This is accepted
  because the source cannot be told apart from escaped text.
- **Double-encoded data** (`&amp;apos;`) decodes once to `&apos;` and stays visible. This is intentional, since
  decoding repeatedly is unsafe. If a common add-on turns out to double-encode, that is a separate decision.
- **Performance:** the `indexOf('&')` fast path costs about one scan per field and allocates nothing. Large catalogs
  (hundreds of previews) add negligible overhead.
- **Dedupe changes:** decoded names now merge with their plain forms. This is the intended behaviour, and the cast
  list may get shorter.
- **TMDB/MDBList data** is not decoded. TMDB returns plain UTF-8 and is out of scope.

## 8. Files to change

| File (under `composeApp/src/`) | Change |
|---|---|
| `commonMain/kotlin/com/nuvio/app/core/format/HtmlEntities.kt` | **New.** `String.decodeHtmlEntities()` (+ nullable variant) |
| `commonMain/kotlin/com/nuvio/app/features/details/MetaDetailsParser.kt` | Add `text()`. Decode display fields, list items, `people()`, `links()` name, videos and trailers. URLs and ids stay raw |
| `commonMain/kotlin/com/nuvio/app/features/home/HomeCatalogParser.kt` | Decode `name`, `description` |
| `commonTest/kotlin/com/nuvio/app/core/format/HtmlEntitiesTest.kt` | **New.** Helper tests 1-8 |
| `commonTest/kotlin/com/nuvio/app/features/details/MetaDetailsParserTest.kt` | Parser tests 9-15 |
| `commonTest/kotlin/com/nuvio/app/features/home/HomeCatalogParserTest.kt` | Test 16 |

No UI, platform source set, Swift or build-script changes.

## 9. Open questions

1. **`&nbsp;`:** should it decode to a regular space (recommended, for initials and dedupe) or keep a true U+00A0?
2. **Named-entity list:** is the short list of about 40 entries (basic five, nbsp, typographic and common accented
   letters) enough, or do you want the full HTML5 table?
3. **Embedded stream `name`/`description`** in meta `videos[].streams`: decode them in this fix, or leave them for a
   follow-up?
4. **Media-server mappers** (Plex/Jellyfin/Emby/Silo): keep them out of scope (recommended), or apply the helper defensively?
5. **Subtitle parsers:** switch them to the new helper in a follow-up PR (this would fix `&apos;`, numeric entities and
   the `&amp;lt;` double-decode there), or leave them as they are?
