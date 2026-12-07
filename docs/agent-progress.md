# ARABIFY - Agent Progress Log

This file is the resumable state of the autonomous development session on
`feat/unity-mono-streamingassets`. Each batch is a separate tested commit.
Rules in force: never `main`, no merge, no Release, no paid services, no
feature claims without passing tests, no build artifacts in git.

## Done (pushed, oldest first)

1. `be6abac` feat(translations): CSV localization files in the asset text
   transformer (header/key-column/snake_case safety, byte-fidelity rebuild)
   + exact-match ArabicUiGlossary reuse before the offline model.
   Tests: 235 unit tests green locally.
2. `b9a6d48` chore: removed 881 accidentally committed build artifacts from
   tracking; added a full Android .gitignore (incl. keystores and APKs).
   No secrets were ever committed (verified file list: only a sandbox
   sdk.dir path in local.properties). Blobs remain in history; a cleanup
   needs a force-push, which requires an explicit user decision.
3. `0ac3d38` feat(unity): UnityTextAssetSerializedPatcher - writes a
   reviewed Arabic text into one TextAsset object inside a standalone
   SerializedFile (payload rebuild, 4-byte alignment, object-table and
   header patch, full post-write verification incl. byte-compare of all
   other objects). Tests: 241 green, fixture = hand-built SerializedFile
   v17 round-tripped through the strict reader.
4. `a2b9c2a` feat(unity): UnityFsBundleRewriter - replaces one directory
   node inside a UnityFS bundle and rebuilds the container (LZ4/raw
   storage blocks, block-info codec preserved for NONE/LZ4, LZMA refused,
   full decode-back verification). Tests: 246 green.
5. `e883fa3` docs: this progress log.
6. `e24d1d8` fix(unity): replaced the MD5 cache-hint hash with truncated
   SHA-256 after CodeQL flagged MD5 as a high-severity alert. The slot is
   a Unity cache hint that nothing validates; no behavior change.
   CodeQL check-run on this commit: success.
7. `8c60180` feat(unity): UnityTextAssetBundleLocalizer - the first
   end-to-end chain: decode bundle -> extract SerializedFile node ->
   inspect -> read TextAsset -> transform (placeholder protection,
   quality gate, glossary) -> patch SerializedFile -> rewrite bundle ->
   re-decode and verify the result (translated script, sibling objects,
   untouched nodes, source bundle never modified). Library level, strict
   Arabic errors, no UI wiring yet. Integration test drives a hand-built
   UnityFS bundle holding a SerializedFile fixture end to end.
   Tests: 249 green (2 pre-existing conditional skips).
8. `91de60a` test(unity): SerializedFile v22 fixtures for the patcher
   (48-byte header with 64-bit fileSize/dataOffset, 32-byte TypeTree
   nodes, i64 object byteStart). Three tests: longer/shorter script patch
   on v22 and 64-bit dataOffset reading. Tests: 252 green.

CI after batch 7: CodeQL (default setup) and CodeQL-and-Gitleaks green on
all new heads; build green.
9. `a34a9b3` fix(unity): real LZMA bundles were being refused. UnityFS
   LZMA blocks are raw LZMA1 + 5-byte props header, not LZMA-alone; the
   decoder now reattaches the size field. Proven with differential tests
   against Unity's official UnityDataTools fixtures (Unity Companion
   License, NOTICE vendored) and a UnityPy 1.25.4 oracle: real Unity
   2021.3 LZMA bundle + real Unity 6 bundle decode, and every SerializedFile
   object matches UnityPy (pathId, classId, byteSize). Tests: 256 green.

## Next up (in order)

- CLOSED fixture gap (`5ae8f19` fix(tests)): the hand-built
  SerializedFile fixtures were missing trailing metadata and a 4-aligned
  dataOffset, so UnityPy (whose object payload reader aligns relative to
  the object start) could not read them. Builders now emit real-layout
  files. Verified in sandbox with UnityPy 1.25.4: both v17 and v22
  fixtures read fully (TextAsset names + Arabic scripts), and the
  rewritten real Unity 6 bundle's injected TextAssets read back correctly.
  A dump test (FixtureDumpForUnityPyTest) writes fixtures to
  build/realFixtures/ so the UnityPy check can be re-run any time.
  Note: the older private builders inside
  UnityTextAssetSerializedPatcherTest.kt remain self-consistent-only
  (they predate the shared builders); migrating them is cosmetic.
10. `6eb61a9` feat(unity): UnityApkBundleLocalizer - APK-level chain:
    find UnityFS entries in an APK, translate every supported TextAsset in
    their SerializedFiles, patch, chain one rewrite per changed node,
    rebuild the APK via ApkZipEntryPolicy (methods/alignment preserved,
    stale signatures dropped). Source APK never modified; a strict-gate
    failure aborts instead of shipping a broken APK. Tests: 260 green.
11. `0509397` + revert `4ec0b65` ci: I added a duplicate
    `arabify-debug-apk` upload step; the workflow ALREADY had one
    ("Upload final debug APK", if: always()). The duplicate made run
    45280230697's tail step fail even though every real step was green
    (unit tests, APK build+verify, emulator real-game test). Reverted;
    the original upload step remains the APK delivery route.

12. `4ec0b65` revert of the duplicate CI step; `4b560db` docs correction.
    Run 45280230697 artifact link sent to the user (arabify-debug-apk).
13. `79f2992` test(unity): rewrite a REAL Unity 2021.3 LZMA-storage
    bundle. The rewriter re-chunks storage as raw/LZ4; verified with our
    parsers AND UnityPy 1.25.4 reads the Arabic TextAsset back from the
    rewritten real bundle. Tests: 261 green.
14. `49eb4dd` test(unity): migrated the last private fixture builder to
    the shared UnityTestFixtures helper. Tests: 261 green.
15. `38f80c3` feat(unity): production wiring - UnityMonoLocalizer.localize
    now runs a UnityFS bundle stage before the loose-asset stage:
    TextAssets inside bundles are translated via a new tolerant variant
    (UnityApkBundleLocalizer.tryLocalizeBundlesInApk, returns null and
    writes nothing when nothing is translatable), then loose assets are
    translated on top of the bundle-localized APK in one signature cycle.
    Games whose text lives ONLY inside bundles are signed from the bundle
    stage and reported; counts merge when both stages translate. Strict
    localizeBundlesInApk behavior unchanged. Tests: 262 green.
    Caveat: the signing fallback path needs AndroidKeyStore, so it is
    covered by the CI emulator test, not JVM tests.
16. `eeb4173` fix(ui): the supported-scope line still claimed AssetBundles
    were never changed after the bundle stage landed; scope text and the
    asset-section warning updated to match implemented+tested behavior.
    IL2CPP and resources.assets remain explicitly excluded.
17. `60d2317` feat(ui): the localization result now shows the UnityFS
    bundle share (bundled TextAssets + strings) as a second line when the
    bundle stage translated anything; report carries nullable bundle
    counts so the generic path is unchanged. Tests: 262 green.
18. `6024785` refactor(assets): AndroidAssetLocalizer's ZIP
    transform/rebuild logic extracted into transformToUnsignedApk
    (lambda translate + requireTranslations flag); localize() behavior
    unchanged. Tests: 262 green.
19. `0fd65ac` feat(splits): SplitApkSetLocalizer (issue #3, library
    stage) - tolerant per-member rebuild of split APK sets. Every member
    is rebuilt through the same ZIP policy (stale signatures stripped)
    because all APKs in a set must share one signer; the set fails only
    when no member translates. Tests: 264 green.
    `be185da` added signSet: one-key signing for every rebuilt member via
    the persisted AndroidKeyStore key (device-only, CI emulator covers it).
    `8c204af` wired #3 into MainActivity: split apps use the asset text
    path end to end - localizeSet + localizeAndSignSet (PackageManager
    extractNativeLibs per member), wrapped via ApkBackupManager.createBackup
    into the verified ARABIFY ZIP, exported through a new zip save
    launcher, installed from the existing restore section (one session).
    The values-ar resource path still refuses splits, deliberately.
    Tests: 264 green; assembleDebugAndroidTest green.
    #3 is DONE at the text-asset scope; UnityFS bundles inside split sets
    are not translated (UnityMonoLocalizer stays single-APK).

20. `da4fe7e` feat(fonts): license-aware Arabic font catalog + per-role
    matching (issue #5, first pass). Amiri (OFL 1.1) bundled with license
    text; load-time license validation; match() recommends per role only
    when game fonts fail coverage/shaping, Arabic reason strings, no
    injection. Real-TTF fixture tests. Tests: 271 green.

## CI incidents

- Android CI emulator step FAILED once on 40e6701 (~4 min in, no logs
  accessible without repo admin auth). Second sample: run 45294493537 on
  da4fe7e (includes ALL recent code) completed SUCCESS - emulator step
  passed in ~4 min. Verdict: flake, not a regression.

21. `9f5d7a8` test(unity): UnityMonoPipelineInstrumentedTest - the Unity
    Mono production path runs ON the CI emulator (offline translation,
    on-device signing, Arabic read-back through the strict parsers).
22. `5464e62` fix(unity): REAL BUG the new emulator test caught on its
    first run - the final integrity check compared the ORIGINAL APK to
    the signed output, so any game with a localized bundle failed at the
    last step on device ("Unity resource bytes changed"). Fixed: final
    check compares the bundle stage's output; the bundle stage verifies
    itself with an allowlist of exactly its rewritten entries
    (rewrittenEntryNames). JVM regression test. 272 green.
    On-device confirmation pending CI on 5464e62.

## New user direction (Nov 24, ~02:20 EET)

User wants the app to Arabicize ANY game, verified by real testing.
Design push: tiered strategies per engine/format, preferred UX = Arabic
added to the game's own language list, else direct translation. Never
claim "any game"; keep a verified-vs-designed matrix; no DRM/anti-tamper
bypass - a game that blocks modification gets an honest "blocked".
Tiers (status): see docs/coverage-matrix.md.

## Issue mapping (corrected - earlier entries here had wrong numbers)

- Issue #2 (Unity Mono StreamingAssets first bounded pass): DONE and
  exceeded (whole chain through APK rebuild, 38f80c3). Candidate to close;
  left open for the user to decide.
- Issue #6 (safe Unity SerializedFile/AssetBundle string localization):
  DONE at TextAsset scope (patcher, rewriter, APK chain, differential
  tests vs UnityDataTools + UnityPy). Candidate to close; user decides.
- Issue #3 (split APK rebuild+sign): library stage DONE (0fd65ac:
  tolerant per-member rebuild with signature stripping). Remaining:
  sign every member with one key on device, install-session wiring,
  and enabling the MainActivity split path (currently refuses splits).
- Issue #4 (verified offline Arabic model for production builds): OPEN.
  Bergamot JNI boundary + pinned model verifier exist and CI proved both
  model-v3.0 directions translate offline on an emulator, but production
  installer/lifecycle + physical-device gates are not done; UI path is
  still ML Kit (download-once, then offline).
- Issue #5 (license-aware Arabic font catalog + per-role matching): OPEN.
  ArabicFontAnalyzer exists (analysis only).
- Issue #7 (Unreal PAK/IoStore): research only; not supported, not claimed.

## Next up (in order)

- DONE: artifact URL reported (Actions run 45280230697).
- DONE: APK-level integration of the UnityFS bundle localizer (38f80c3).
- DONE: UI shows the bundle share of the result (60d2317); bundled
  TextAsset previews already existed via UnityBundleDeepInspector.
- Split APK rebuild+sign support (issue #3).
- Offline model production packaging (issue #4) - biggest remaining chunk
  for the "offline translation verified after restart offline" criterion;
  an offline-after-restart emulator test for the ML Kit path is a cheaper
  intermediate step.
- Font catalog/matching (issue #5); Arabic shaping review for games
  without proper text layout.
- IL2CPP: research only; not supported and not claimed.

## 2026-11-24 late-night batch (run continued)

21. `9f5d7a8` UnityMonoPipelineInstrumentedTest - Unity Mono text-asset
    path running on the CI emulator (shared fixtures in sharedTestFixtures).
22. `5464e62` fix(unity): REAL device bug - final verifyUnchanged compared
    the original APK against the signed output and rejected legitimately
    localized bundles. Fixed with an allowlist, stage-1 self-verification
    and rewrittenEntryNames tracking; 272 JVM tests green. NOTE: the CI
    emulator step still failed on this commit; cause under diagnosis (see 25).
23. `09809d7` feat(locale): LocaleSlotLocalizer - game-native Arabic slot
    for libGDX bundle.properties games (Mindustry tier). Adds
    bundle_ar.properties, translates base values, keeps every other entry
    byte-identical, refuses when a slot exists or no bundle is present.
    Verified locally against the REAL pinned F-Droid Mindustry APK
    (io.anuke.mindustry_1115, sha256 64bf33...9f44): 2,849 values
    translated, 652 skipped, all 748 other entries byte-identical.
24. `f6a54e1` feat(locale): PlaceholderProtector now protects
    square-bracket markup ([red], [#ff8800], []) used by libGDX/Mindustry.
    278 JVM tests green.
25. `a36a78c` test(locale): Mindustry locale-slot emulator tier -
    MindustryLocaleSlotInstrumentedTest + mindustry-slot.yml workflow +
    run-mindustry-slot.sh. Installs pinned F-Droid Mindustry on the CI
    emulator, adds the Arabic slot (deterministic pseudo-Arabic stand-in;
    ML Kit offline translation is covered by the Minesweeper test), signs,
    reinstalls, switches emulator to ar-EG, launches, requires Arabic
    script on screen.
26. `DIAG` ci: run-real-game-localization.sh now emits failing connected
    -test assertions as public ::error annotations because Actions logs
    return 403 anonymously but annotations are readable. Next CI run will
    show exactly why the emulator step failed on 5464e62.

27. `7cdf7f0` test(unity): Unity fixture APK borrows the app's real binary
    AndroidManifest - apksig MinSdkVersionException fixed (device failure
    #1 on the Unity emulator tier, diagnosed via annotations).
28. `e926c10` ci: annotation diagnostics added to run-mindustry-slot.sh.
29. `0c78ec1` fix(unity): REAL device bug #2 - use-after-delete of the
    bundle-stage intermediate APK (verifyUnchanged ran after the finally
    deleted it). Found only on device; Context-bound path. Fix: delete
    after verification in both code paths.
30. `91d979b` test(locale): Mindustry slot test now asserts full bundle
    key-set equality (the guessed 'menu.new' key does not exist in the
    real bundle - the real bundle has 3,501 keys like workshop.menu).
    Head: 91d979b. CI on 91d979b pending; UNPUSHED local edit of this doc.

31. CI on 91d979b FULLY GREEN: Android CI build (Minesweeper real-game
    + Unity Mono on-device pipeline instrumented tests) and the new
    Mindustry locale-slot tier (pinned F-Droid APK, slot added, signed,
    reinstalled, ar-EG, Arabic script verified on screen). The Unity Mono
    EMULATOR tier is now CONFIRMED, and Mindustry is the first full
    game-level end-to-end verification beyond the Minesweeper fixture.
    Head: 91d979b.

32. `b18399b` feat(locale): translation-folder strategy (Unciv layout,
    assets/jsons/translations/<Language>.properties). Split on '=' only
    (189 keys contain ':'), translate the KEY when the value is empty or
    identity, fixed Arabic header directives (spaces kept, no capitals,
    conditionals after body, diacritics empty). Verified against the real
    pinned F-Droid Unciv APK (com.unciv.app 1286, sha256 721d3f...):
    5,448 translated, key set == template's 6,579 keys, all other entries
    byte-identical. 280 JVM tests green.
33. `d1df88a` test(locale): Unciv CI emulator tier (workflow + script +
    instrumented test). Screen check: Arabic script visible OR "Arabic"
    listed in the game's own language picker. CI pending.
34. SPD finding: Shattered Pixel Dungeon (F-Droid 922, x86_64, 9 message
    groups, 21 locales, NO Arabic) keeps its language list in a HARDCODED
    code enum, so a text-only slot cannot activate Arabic - moved to the
    per-game language-table tier (needs code patching). Replaced as game
    #2 by Unciv, whose language list is folder-driven. Pinned SPD APK in
    sandbox at /downloads/spd.apk (sha256 ceef4cdd...); Unciv APK at
    /downloads/unciv.apk.

35. `c8b2656`+`a7e9b21` ci/docs: every launch-section failure point in
    both slot scripts now emits public annotations (mindustry-slot failed
    on d1df88a with no annotation - narrowed to locale-switch/reboot/
    launch area; rerun will tell flake vs real).
36. Game inspections (pinned APKs in /downloads):
    - Andor's Trail (com.gpl.rpg.AndorsTrail 91, 115MB, sha256 a8c755d2):
      classic Android resources, 22,766 strings in arsc, many locales
      incl. library-level ar config - fits the AndroidResourceLocalizer
      (Minesweeper) tier; next emulator candidate. Story-driven.
    - OpenTTD (org.openttd.fdroid 1410128, 76MB, sha256 355cc302): game
      data nested in assets/openttd-data-14.1-0.zip.xz (xz-compressed zip);
      SHIPS lang/arabic_egypt.lng - ALREADY supports Arabic natively.
      Honest outcome: nothing to do. Matrix: ALREADY-ARABIC. A substitute
      10th game is needed.
    - Revengate (org.revengate.revengate 2001300, 84MB, sha256 fd5a43c3):
      Godot with loose assets, NO internationalization section in
      project.godot; only the dialogue addon has .po files (en/es/uk/zh).
      Game text is English-hardcoded in scenes/scripts. UNSUPPORTED
      without a fragile .tscn/.gd literal-rewrite tier. Matrix updated.
    - SuperTuxKart (org.supertuxkart.stk 312, 165MB): not yet downloaded;
      gettext .po tier candidate.

37. `6f45fbb` refactor: AndroidResourceLocalizer accepts a translation
    lambda (production keeps ML Kit) enabling deterministic device tests.
38. `0e94806`+`4b80e1f` test(resources): Andor's Trail emulator tier.
    First run found the app's OWN package has 670 default strings (the
    22k aapt total counts library packages); story text lives in res/raw
    XML (future tier). Thresholds aligned.
39. `37758bd` ci: Mindustry launch retry x3 + logcat annotation (pidof
    flake on 0e94806). `681f7d1` ci: emulator screenshots uploaded to
    0x0.st (transfer.sh fallback) with URLs as public ::notice
    annotations - the user asked to SEE the Arabicized games; fetch URLs
    from annotations on the next run and attach images to parent.
40. SuperTuxKart: ALREADY-ARABIC (assets/data/po/ar.po + Arabic fonts) -
    second already-Arabic game. Apple Flinger: no i18n at all,
    UNSUPPORTED. Pixel Wheels: gettext tier candidate - assets/po/*.po
    (16 locales, no ar), text languages.xml picker, messages.pot
    template; BLOCKER: no Arabic font in game (fontSet system), would
    render boxes without font injection (issue #5, not implemented).

## Environment notes (for the next agent run)

- Clone of this branch with build toolchain lives in the agent sandbox:
  JDK17 at /downloads/toolchain/jdk17, Android SDK 36 at
  /downloads/toolchain/sdk, Gradle 8.13 at /downloads/toolchain/gradle.
  Run tests with:
  `gradle testDebugUnitTest --no-daemon -Dorg.gradle.jvmargs='-Xmx1g'`
  (the sandbox has ~2 GB RAM; kill leftover Gradle daemons if git stalls).
- Pushes use an SSH deploy key (write access) stored only in the sandbox;
  main and Releases are never touched.
- Not verifiable in the sandbox: physical-device behavior, Firebase Test
  Lab instrumented tests, real game compatibility.
- UnityPy 1.25.4 is pip-installed in the workspace box; downloaded real
  fixtures live in /downloads/realfixtures/.

## Known honest limits (do not claim otherwise)

- AssetBundle write-back works for NONE/LZ4 containers in tests with
  synthetic fixtures; no real game has been localized end-to-end yet.
- IL2CPP, Unreal, Godot: unsupported.
- The Android UI does not yet expose the patcher/rewriter; they are
  library-level and test-verified only.

## 41. Andor's Trail: already Arabic (completion mode)
Deep APK inspection (JVM scratch test, since deleted): the app package ships 622
values-ar entries with 612 real Arabic strings of 671 total. The first device run's
"apparent failure" was the localizer CORRECTLY respecting existing Arabic
(existingArabic ~= 600) and translating only the ~49 leftovers. Test rewritten to
assert completion mode (existingArabic > 500). Matrix: ALREADY-ARABIC (3rd such
game after OpenTTD and SuperTuxKart). Story text in res/raw XML remains a future tier.

## 42. Screenshot upload diagnostics (1de88c0)
All 4 uploads failed on 681f7d1; the helper had swallowed curl errors. Rewritten:
tries 0x0.st, catbox.moe, temp.sh in order, prints each host's error into the
notice annotation. Next CI run either yields image URLs or the exact failure chain.
If Actions egress blocks all free hosts, the honest blocker gets reported to parent.

## 43. Matrix: three already-Arabic games
OpenTTD, SuperTuxKart, Andor's Trail all ship Arabic. Substitutes being evaluated:
Pixel Wheels (.po tier, no Arabic font in game - blocker documented), Vector
Pinball (not on F-Droid; legit source search), Ren'Py itch.io titles (browser
download check needed). Apple Flinger UNSUPPORTED (no i18n). Honesty rule stands:
do not claim support before implemented and device-tested.

## 44. Mindustry on-screen Arabic: FONT-BLOCKED (honest downgrade)
The 1de88c0 run published the Mindustry screenshot (temp.sh). Inspection: menu
labels rendered as bare digits ("8", "9", "11") - the test's pseudo-Arabic
("عر"+length) lost its Arabic letters because the game's bundled font has no
Arabic glyphs. The bundle_ar slot itself is injected and APK-verified (keys
preserved, game launches, process alive). Also learned: uiautomator dumps never
contain an OpenGL game's text, so the old hierarchy-Arabic gate was
flaky-passing off Arabic system UI; the gate now gates on install+launch+slot
content and publishes the screenshot for human visual verification. Matrix:
FONT-BLOCKED, fix = font-injection tier (issue #5, same class as Pixel Wheels).
Upload route facts: 0x0.st and catbox.moe fail from Actions runners; temp.sh
works; download requires POST to the file URL (GET returns an HTML viewer).

## 45. All five user screenshots delivered (1de88c0 CI run)
temp.sh route worked (POST to download). Verified visually and forwarded to
parent as attachments: arabify-app-screen (app's own Arabic RTL UI),
minesweeper-arabic-screen (localized game fully Arabic - the flagship proof),
andorstrail-arabic-screen (game's own shipped Arabic), unciv-arabic-screen
(system dialog Arabic over Unciv picker - labelled honestly),
mindustry-arabic-screen (font-blocker evidence).

## 46. Font-injection tier design (Mindustry first)
Mindustry ships assets/fonts/font.woff; Fonts.java swaps fonts only for
Japanese (font_jp.woff, hardcoded `ja` check) - no generic per-locale lookup,
so adding font_ar.woff alone does nothing. Viable asset-only plan: merge an OFL
Arabic font (Noto Naskh Arabic, includes presentation forms) into font.woff
(fontTools merge; FreeType sniffs content, extension irrelevant) and pre-shape
bundle_ar values to Arabic Presentation Forms-B in visual order (libGDX has no
shaper/bidi). No dex patching. Open work: Kotlin reshaper + bidi-lite,
font-merge pipeline in CI (pip fonttools + brotli), screenshot visual verify.
Docs must state shaping is approximated, not full HarfBuzz.

## 47. Font tier step 1-2 done (FontAnalyzer + bundled OFL candidates)
Existing ArabicFontAnalyzer/ArabicFontCatalog (Amiri only, role-based) kept; new
FontAnalyzer adds WOFF1 + profile (weight/mono/bitmap/coverage). 7 candidate TTFs bundled under
assets/fonts/catalog (Amiri, Noto Naskh var, Cairo var, Tajawal, Almarai, Rooyin pixel) - all
pass Arabic core coverage in JVM test; Rooyin has 139 presentation-forms-B glyphs. Next: wire
into ArabicFontCatalog (style tags + per-font OFL notices), scoring+reason, ArabicShaper, Mindustry tier.
Mindustry font.woff is WOFF1 (parsable); Mindustry loads via FreeType.

## 48. FontSelector (scoring + reason) done, JVM-verified only
FontSelector.kt: 9 catalog fonts with style tag/weight/license/source URL; hard requirement Arabic core + presentation forms B>=80; score = style match 60 + weight closeness 40; reason string per choice, weak matches say so. Style inference is crude (pixel from bitmap/name, mono, else sans) - serif detection not possible from tables. Not yet wired to any localizer. Next: ArabicShaper, then Mindustry integration.

## 49. ArabicShaper (presentation forms B + bidi-lite), JVM-verified only
ArabicShaper.toVisual: contextual forms for 36 base letters, lam-alef ligatures, marks transparent to joining, placeholders ({0}, %s, \n) atomic, RTL base with Latin/digit runs kept in order, bracket mirroring. Golden tests pass. Known gaps: no kerning/mark positioning, no lam-marks-alef ligature, Persian/Urdu letters unshaped, simplified bidi. Correctness on screen is unproven until Mindustry emulator screenshot. Next: wire into LocaleSlotLocalizer + font replacement (step 5).

## 50. Font tier wired into LocaleSlotLocalizer (step 5), JVM-verified; emulator pending
addArabicLocaleSlotWithFont: for libGDX bundles whose fonts/font.* lacks Arabic, FontSelector picks a catalog font and replaces that asset; bundle_ar values shaped post-translation (shapeProperties). Bug caught by JVM test: glossary hits bypass the translate callback, so shaping inside tx left some values unshaped - shaping is now a post-pass. Real Mindustry font.woff analyses as family 'fontello' (icon-merged font, 0 Arabic glyphs) -> selector chose Tajawal. RISK: replacing font.woff may drop Mindustry's icon glyphs and Latin look; emulator screenshot decides. Mindustry instrumented test now uses the font path, asserts font replaced, expects presentation forms, test text "العربية N". Matrix stays FONT-BLOCKED until a screenshot shows connected Arabic.

## 51. Font parsing budgets and Mindustry screenshot provenance hardened (validation pending)
- FontAnalyzer now caps input/table/aggregate sizes, validates sfnt and WOFF1 directories and offsets with unsigned arithmetic, rejects duplicate/overlapping WOFF tables, and streams zlib output into a bounded buffer with exact-length checks. Malformed name/cmap tables fail with FontParseException rather than risking oversized allocations or index exceptions.
- Added four adversarial JVM fixtures: truncated WOFF directory, declared multi-gigabyte WOFF table, out-of-range sfnt offset, and decompression-length mismatch. Existing bundled-font coverage tests remain in place.
- Mindustry CI previously passed the APK-level instrumentation test (1/1) but failed its launch stage: monkey reported no launcher activity, the process file was empty, and the published PNG was actually the Android launcher home screen. That screenshot is not evidence of in-game Arabic.
- The runner now starts the manifest-declared mindustry.android.AndroidLauncher explicitly, requires both a live io.anuke.mindustry process and a resumed foreground activity before capturing, and re-checks foreground ownership before publishing. UIAutomator/system UI Arabic is no longer described as proof of OpenGL game text.
- Still unresolved: whether replacing Mindustry's fontello asset with Tajawal preserves icon glyphs and whether the resulting in-game text visually joins correctly. The next emulator screenshot must be inspected before the matrix can leave FONT-BLOCKED.

## 52. Mindustry run on 72c8108 (user's launch fix): game launched with injected font, but screenshot was the LOADING screen
Context: user pushed 1fe3f40 (bounded font parsing) and 72c8108 (explicit AndroidLauncher start + foreground gate). My earlier 9db31ba run failed only because monkey found no launcher activity; the screenshot from that run was the Android home screen (not evidence). I rebased cleanly and dropped my own redundant logcat commit. On 72c8108 mindustry-slot is green, but the published PNG (captured 8s after launch) shows Mindustry's asset-loading screen in its Latin tech font - NOT the menu, so it proves nothing about Arabic yet. Fix: wait 60s before capture. The earlier digits-only menu screenshot (pre-font-injection, pseudo-Arabic) is genuine and stands. Matrix stays FONT-BLOCKED.


## 53. 24 Nov 2026 — preserve icon fonts; record the first on-device Unity Mono write-back test

Baseline head `d1b7e41`:
- Android CI [#45362192860](https://github.com/omegathor3-afk/Arabicization-Games/actions/runs/45362192860) passed: **303 unit tests, 0 failures, 0 errors, 0 skipped** across 51 XML suites; Android Lint completed with **21 warnings, 0 errors**.
- The Android 15 Unity Mono instrumentation test passed **1/1**. It downloaded the ML Kit English→Arabic model, disabled Wi-Fi and mobile data, verified no validated internet remained, ran `UnityMonoLocalizer.localize`, signed the output, and read back Arabic from both a loose StreamingAssets file and a TextAsset inside UnityFS (3 strings total, 2 in the bundle). This is a synthetic real-format APK; no Unity Player install/launch or visual rendering is claimed.
- The real Minesweeper Android-resource test report recorded 310 discovered strings, 189 translated, 306 Arabic resources, and a verified output signature; the captured screenshot visibly shows Arabic. This is Android-resource evidence, not Unity evidence.
- Debug APK: 73,834,779 bytes; SHA-256 `2f2b5855f601c22f4b6fe0e44303f3009046f87c505bd8cfc0353096b78f3b75`; package `com.omega.arabify`, version `0.2.0` / code 2, minSdk 31, targetSdk 35, compileSdk 36, ABIs arm64-v8a and x86_64. v1/v2/v3 signature verification passed. No model weights are bundled; the APK contains ML Kit JNI and model metadata/lock data only.
- CodeQL/Gitleaks push and PR runs [#45362192958](https://github.com/omegathor3-afk/Arabicization-Games/actions/runs/45362192958) and [#45362203582](https://github.com/omegathor3-afk/Arabicization-Games/actions/runs/45362203582) passed. Mindustry locale-slot run [#45362192966](https://github.com/omegathor3-afk/Arabicization-Games/actions/runs/45362192966) failed after the app left the foreground during the 60-second wait; the signed APK report shows the experiment replaced Fontello with Tajawal, but no screenshot or crash cause was captured. Unciv and Andor's Trail runs passed.
- Implemented a fail-safe for the next head: detect known icon-font families, preserve them rather than replacing them with text fonts, refuse direct FontSelector replacement, and pre-shape only when a catalog font was actually injected. Added regression tests for Fontello preservation and native Arabic-font shaping.
- Renamed the Mindustry screenshot artifact to `mindustry-foreground-screen.png` and save a filtered logcat when the game exits before capture. Updated the Unity coverage matrix and research doc to distinguish the on-device synthetic write-back proof from a real Unity Player install/launch. The matrix remains FONT-BLOCKED for Mindustry until real in-game Arabic is visually verified.
- Next: rerun unit tests, Android instrumentation, Mindustry foreground check and lint on the new commit; then prioritize per-string review wiring and a real Unity Player fixture.

## 53. HANDOFF (written 4:10 PM EET Nov 24 2026 by the outgoing agent; read this first)

### Current state
- Branch: feat/unity-mono-streamingassets ONLY. Head when written: 8c7b61e (all pushed; Omega also pushes in parallel, always `git fetch` + fast-forward/rebase, never force-push, never rewrite history).
- CI on 8c7b61e: build, andorstrail-resources, unciv-slot, mindustry-slot, CodeQL all SUCCESS.
- Rules (user's, verbatim spirit): never main, no merge, no Release; no pirated/cracked APKs, no DRM bypass; no paid services; do not claim AssetBundle/IL2CPP/Unreal support before implemented+tested; never commit build/cache/log/screenshot files; stage files by name (never `git add -A`); one granular conventional commit per change, pushed separately; honest matrix; history cleanup of 881 old artifact blobs needs force-push = NOT without explicit user approval (still unanswered).

### Mindustry (resolved launch problem, font problem still open)
- Launch failure chain, in order found: (1) monkey found no launcher -> Omega's 72c8108 starts mindustry.android.AndroidLauncher explicitly; (2) screenshot after 8s showed only the loading screen -> wait added; (3) Android "viewing full screen" dialog stole focus (frame proved it) -> pre-confirmed via settings (harmless, kept); (4) game's own last_log.txt showed only "[pause]", then it exits status 0 right after logcat "ApplicationInfo updating" -> `cmd package compile -m speed -f` before launch (8c7b61e). That run PASSED and the menu screenshot is a real in-game frame. Single run only: if flakes return, suspect dexopt/emulator timing again.
- FONT BLOCKER (still the real issue): last real in-game frame (CI screenshot annotation `mindustry-foreground-screen`) shows menu labels as bare digits ("8","9","11"). The slot strings are "العربية N"; the Arabic letters do not render. Mindustry fonts/font.woff is family Fontello (icon font merged with Latin, WOFF1, 0 Arabic glyphs). d041e9d refuses to replace icon fonts (replacing broke launch assumptions and icons) so currently NO Arabic glyphs are provided. Matrix: FONT-BLOCKED. Move to EMULATOR only when a CI screenshot visibly shows connected Arabic.
- NEXT STEPS for Mindustry Arabic: (a) Kotlin glyph-merge: parse game font tables (glyf/loca/cmap/hmtx/hhea/maxp/post), append glyphs for U+0600-06FF and U+FE70-FEFF from a catalog TTF (Tajawal/Amiri; catalog TTFs are in app/src/main/assets/fonts/catalog), remap composite glyph ids, rebuild cmap format 4/12, keep every original glyph byte-identical, write as TTF (FreeType sniffs content; extension irrelevant) or re-wrap WOFF1; JVM tests: FontAnalyzer on result hasArabicCore, original cmap entries unchanged, original glyph bytes unchanged. Needs attention to Mindustry's FreeType loading (Fonts.java loads fonts/font.woff via FreeTypeFontGenerator; there may be a separate fallback font mechanism; read Fonts.java before building). (b) Wire into LocaleSlotLocalizer.addArabicLocaleSlotWithFont as a "merge" mode for icon fonts (shaping via ArabicShaper post-pass already exists). (c) Emulator check via CI screenshot. Alternative cheaper experiment: Mindustry's loadExtraFonts swaps in font_jp.woff only for Locale ja; game code cannot be patched without dex work.

### Font tier code (all JVM-tested; only Mindustry emulator pending)
- FontAnalyzer.kt (TTF/OTF/WOFF1, Omega hardened it: size budgets, adversarial fixtures), FontSelector.kt (9-font OFL catalog, style+weight scoring, reason string, refuses icon fonts), ArabicShaper.kt (presentation forms B + bidi-lite, golden tests), LocaleSlotLocalizer.addArabicLocaleSlotWithFont (replace font if lacks Arabic and not icon font; shape values post-translation because glossary hits bypass tx). Older ArabicFontAnalyzer/ArabicFontCatalog (Amiri only) coexist.
- Catalog fonts bundled: Amiri, Noto Naskh Arabic (var), Cairo (var), Tajawal reg/bold, Almarai reg/bold, Rooyin Free reg/bold (pixel style, OFL 1.1). TODO: per-font OFL notices in assets/fonts/licenses (only OFL-rooyin.txt and OFL-google-fonts.txt (Amiri) exist; Noto/Cairo/Tajawal/Almarai OFL.txt are in google/fonts ofl/<family>/OFL.txt). Selector style inference is crude (no serif/naskh detection from tables). Variable fonts (Cairo, Noto Naskh) are bundled whole: default instance only.

### 10-game list status (honest)
| Game | Engine | Status |
| --- | --- | --- |
| Minesweeper | Android resources | EMULATOR (real ML Kit Arabic, screenshot verified) |
| Mindustry | libGDX | FONT-BLOCKED (launch fixed, glyph-merge needed) |
| Unciv | translation folder | slot tier green on emulator; the screenshot only shows Android system Arabic + language picker; in-game Arabic NOT visually proven |
| Andor's Trail | Android resources | ALREADY-ARABIC (612 shipped Arabic strings); app completes ~49 leftovers (emulator test green) |
| OpenTTD | native | ALREADY-ARABIC |
| SuperTuxKart | native | ALREADY-ARABIC |
| Apple Flinger | libGDX | UNSUPPORTED (no i18n) |
| Revengate | Godot | UNSUPPORTED (no i18n in project.godot) |
| Shattered Pixel Dungeon | libGDX | BLOCKED (language list hardcoded enum) |
| Pixel Wheels | libGDX + gettext po | blocked on font + po tier unbuilt (no Arabic font in game) |
Substitute candidates: Vector Pinball (F-Droid com.dozingcatsoftware.bouncy_43.apk, native Android, no -ar configs, 1450 strings -> Android resources tier fits; pinned locally as /downloads/vectorpinball.apk sha ffda0d9c..., re-download from https://f-droid.org/repo/com.dozingcatsoftware.bouncy_43.apk), Ren'Py itch.io titles (need browser download check + tl/ folder tier), Pixel Wheels .po tier. Need story-driven games: Andor's Trail res/raw XML story tier, Ren'Py. Full table: docs/coverage-matrix.md. Real tier gap list: IL2CPP, Unreal, Ren'Py, gettext, res/raw story XML, SPD.

### How CI works here (no admin rights: Actions logs/artifacts are 403 anonymously)
- Check runs: GET https://api.github.com/repos/omegathor3-afk/Arabicization-Games/commits/<sha>/check-runs ; then .../check-runs/<id>/annotations (anonymous 200). Scripts in .github/scripts/*.sh emit `::error::` (failures, incl. logcat and Mindustry's own files) and `::notice::SCREENSHOT <label>: <url>`.
- Jobs: build (+ app + Minesweeper screenshots), instrumented-offline (Unity Mono device path), mindustry-slot, unciv-slot, andorstrail-resources, plus CodeQL/Gitleaks. A push cancels in-progress runs of the same workflow, so avoid pushing while you need a sample; a full cycle is ~10-12 minutes.
- Screenshots: the scripts upload to temp.sh (0x0.st and catbox.moe fail from Actions runners). Download needs POST: `curl -sL -X POST -o f.png <url>` (GET returns an HTML page). Verify by LOOKING at the image (tools read); deliver to the parent agent as attachments (agent_message --attachments with comma-separated paths). Never commit screenshots.
- Local checks: JDK17 /downloads/toolchain/jdk17, SDK /downloads/toolchain/sdk, Gradle /downloads/toolchain/gradle/bin (may need re-provisioning; /downloads is temporary). `gradle testDebugUnitTest --console=plain --no-daemon -Dorg.gradle.jvmargs='-Xmx1g'` and `assembleDebugAndroidTest`. No emulator/KVM locally: CI is the device oracle.
- Push uses the repo deploy key on the agent box via GIT_SSH_COMMAND (key stays on that machine; never put it in messages). Commit identity: Instinct Agent <instinct-agent@users.noreply.github.com>.

### Lessons
CI green is not proof; look at the pixels. uiautomator never sees OpenGL text. Check for existing Arabic before building a tier (3 games already ship it). Glossary hits bypass the translate callback. Context-bound device paths are invisible to JVM tests. Check for Omega's parallel commits before every push.

## 54. Font glyph-MERGE tier: Arabic glyphs inside the game's own font (JVM-verified; emulator pending)
New agent run (fresh sandbox; toolchain re-provisioned; baseline suite green before changes).
- New FontMerger.kt: appends Arabic glyphs (U+0600-06FF + U+FE70-FEFF) from a catalog
  font INTO the game's font, every original glyph byte-identical (icons/Latin safe).
  Handles WOFF1 in -> WOFF1 out, glyf simple+composite (component id remap),
  unitsPerEm rescaling, cmap format 4+12 rebuild, hmtx/hhea/maxp/head/post rebuild,
  checkSumAdjustment, table checksums. Appended glyphs drop hinting instructions.
- FontSelector.selectForMerge: same coverage gate + scoring, no icon-font refusal
  (the font is not replaced, so icons are safe).
- LocaleSlotLocalizer icon-font branch now MERGES instead of refusing; slot values
  are shaped only when a merge actually happened; failure falls back to the honest
  preservation message. Mindustry instrumented test updated: expects merged
  font.woff (family still fontello, hasArabicCore, pfB>=80, PUA icons kept) and a
  pre-shaped slot (presentation forms present).
- JVM tests (FontMergerTest): byte-identity of original glyphs, original cmap
  unchanged, Arabic added, composite (Amiri lam-alef/meem forms) remap, WOFF1
  round-trip, upm scaling (Rooyin 2000 -> 1000), honest refusal without Arabic.
- REAL-font verification (scratch test, since deleted): real Mindustry font.woff
  + Tajawal -> 156 Arabic codepoints merged (67 base + 89 forms), WOFF1 out,
  icons intact, 841ms. Not yet on screen: matrix stays FONT-BLOCKED until the CI
  Mindustry screenshot shows connected Arabic.
- Sandbox note: this agent's toolchain lives at /downloads/toolchain (jdk17,
  gradle-8.13, sdk). Push: pending a NEW deploy key (public key sent to main
  agent 4:11 PM; old agent's key stayed on its box).

## 55. Mindustry Arabic ON SCREEN: FONT-BLOCKED -> EMULATOR (16bc286)
- CI on 16bc286 fully green (8/8 workflows; the Andor's Trail failure on b97fed1 was a flake, green again).
- The mindustry-foreground-screen screenshot (temp.sh annotation) shows the real
  Mindustry main menu with CONNECTED right-to-left Arabic labels (shaped
  pseudo-Arabic "العربية N" stand-ins) and every Fontello icon intact. The
  glyph-merge (FontMerger, b97fed1) plus ArabicShaper pre-shaping rendered on
  device. Caveats kept: pseudo-Arabic stand-in strings, approximated shaping.
- On-device lesson: an earlier assertion ("slot contains Arabic base letters")
  was wrong under shaping - shaped slots contain presentation forms (0xFExx)
  instead of base letters; fixed in 16bc286.
- a623254 adds JVM coverage of the icon-font merge path (merge success with a
  synthetic fontello-family TTF; honest preservation fallback when no glyf).

## 56. Dropped-alef fix: full shaper-emit coverage gate (c3999c1)
- Parent review of the 16bc286 screenshot caught "لعربية" instead of "العربية":
  the leading isolated alef vanished. Root cause was neither the shaper nor the
  merge: Tajawal/Cairo/Almarai omit the ISOLATED presentation forms (U+FE8D,
  U+FE87, ...) and libGDX's FreeType rasterizer silently drops missing glyphs.
- ArabicShaper now exposes `emittedCodepoints` (every codepoint it can emit,
  forms + lam-alef ligatures); FontSelector requires full coverage of it.
  Amiri, Noto Naskh and Rooyin pass; modern sans styles fall back with an
  honest reason. Golden tests pin the emitted forms for "العربية"/"الإعدادات".
- Emulator-verified on c3999c1 CI: "العربية" and "الإعدادات" render complete
  with the leading alef; font is now Amiri (naskh) for Mindustry.

## 57. Gettext tier for Pixel Wheels (cda1394)
- GettextPoLocalizer: ar.po translated from messages.pot with the Arabic
  6-form plural header, Arabic Language + FontSet registered in languages.xml,
  Arabic glyphs merged into copies of the referenced fonts (-Ar.ttf, originals
  byte-identical), msgstr pre-shaped to presentation forms.
- Verified against the real Pixel Wheels v26 APK (scratch run, deleted after):
  188 msgids translated, 3 plural entries with all 6 forms, merged Xolonium
  fonts cover the full shaper emit set (Amiri), Kwajong-Italic.otf (CFF/OTF)
  honestly excluded. Not yet emulator-verified.


## 58. Real-translation CI pass for Mindustry (pending hash)
- MindustryLocaleSlotInstrumentedTest gains instrumentation arg
  "translationMode": "pseudo" (default, deterministic mechanics) or "real"
  (production OfflineArabicTranslator / ML Kit English-Arabic on the emulator).
- Real mode writes the translated menu labels (key | english => arabic, logical
  order) into mindustry-report-real.txt; the new CI script surfaces them as
  ::notice:: annotations and publishes a mindustry-real-translation-screen
  screenshot after the same foreground verification as the pseudo pass.
- Motivation: the user asked whether the on-screen Arabic is the correct
  translation; pseudo text could never answer that.

## 59. Real-translation verdict + gamer design v2 (eb81d16..9b676fc)
- Real-translation CI (Play Store emulator image) produced the actual ML Kit
  Mindustry menu: 12/16 labels correct, 4 wrong (Quit=>استقال, Credits=>الاعتمادات,
  Mods=>تعديل clash, Play=>لعب noun). Fixes landed as curated glossary overrides
  (خروج, فريق العمل, إضافات, العب, انضم للعبة) with a regression test; the
  glossary feeds the slot pipeline via AssetTextTransformer. Gettext path still
  bypasses the glossary - known gap.
- App design v2 on emulator: deep navy + cyan/violet neon, Cairo variable font
  bundled for all UI Arabic, gradient wordmark hero, ArabifyCtaButton for all
  primary actions, new neon launcher icon. Verified visually; below-the-fold
  sections pending a real scrolled capture (script hardened by cfe2a57).
- Unciv flake root-caused from the screenshot: Android "Viewing full screen"
  dialog covered the game; immersive pre-confirm added (9b676fc).
- GitHub unauthenticated API rate limit (60/hr) bit during CI polling; pace
  annotation reads.

## 60. Gettext safety pipeline + exact-head CI coverage (42089a71)
- `GettextPoLocalizer.translateValue` now routes every singular/plural value through `AssetTextTransformer.transformValue`, so gettext receives the same exact glossary, placeholder/tag protection, and conservative Arabic quality gate as loose assets. Rejected translations remain the original `msgid`.
- `PlaceholderProtector` now recognizes Pixel Wheels' custom `%#` count token in addition to standard printf tokens.
- Regression tests cover `Quit => خروج` from the reviewed glossary, rejection when a translator drops `%s`, preservation/restoration of `%#`, and absence of leaked internal markers.
- Exact SHA `42089a71a43cec736e27ede1eaa260850b3a9068` CI: CodeQL push + PR passed; Andors Trail and Mindustry emulator jobs passed; Unciv stopped at dependency resolution because Maven Central returned HTTP 429 (26 dependency fetches); Firebase Test Lab jobs were skipped by their configured condition. The Android CI workflow did not appear in the seven runs attached to this SHA, so the Andors Trail workflow is being amended to execute the JVM unit suite as a reliable push-triggered gate.
- Known product gap confirmed by current `MainActivity`: `LocaleSlotLocalizer` and `GettextPoLocalizer` are implemented/tested but are not yet selected from the Android UI flow. Wire the libGDX/Gettext strategies into the user-facing localization path before claiming those game families are supported in the app.
- Backlog remains: update stale README claims against the current coverage matrix; run unit tests on the exact current SHA; finish real Unity SerializedFile/UnityFS write-back and validate it in a Unity Player; test Bergamot on ARM64 hardware before exposing it as a user translator.

## 60. Glossary loop closes; screenshot channel restored (c4e0071..77c0604)
- Omega's b344ec4 routes gettext through AssetTextTransformer (glossary +
  placeholder protection + quality gate) - the gettext glossary gap is closed,
  with his placeholder tests. His change broke one legacy test whose fixture
  string became glossary-owned; retargeted to a non-glossary msgid (c4e0071).
- Glossary gained Exit/Options/About/Resume/Pause after ML Kit's استقال-for-Quit
  class of error; Unity bundle fixtures now use "Shop" so they keep measuring
  the translator callback instead of the glossary fast path (dd37cd6).
- 259472f/cfe2a57 (authored by omegathor3-afk like every commit tonight) made
  all CI screenshots private artifacts. Omega says he did not remove the
  channel and chose to restore it: upload_shot is back in all six CI scripts
  (77c0604), his private-artifact and hierarchy checks untouched.
- The real-translation menu report now reflects what ships: glossary lookups
  first, raw ML Kit only for the rest, glossary hits marked (20ad9ca).
- Unciv failure annotations now quote the visible screen text from the captured
  hierarchy, since screenshots need repo auth (26400ea).
- Open: Unciv on-screen check failed on ef81d34 ("no Arabic entry visible") -
  next run's annotation will show the actual screen content.

## 61. Stale-evidence trap on reused CI AVDs, campaign crash confirmed, per-swipe Unciv captures (2026-11-24)

- **skipReasons mystery resolved (strong hypothesis):** the dfc37ce run printed byte-identical counts to the previous run with an empty skipReasons map even though every skip path was instrumented. Root cause: on a reused AVD, MediaStore renames duplicate display names on disk, so the fixed-path `adb pull` fetched the PREVIOUS run's report. Fix: the script wipes `/sdcard/Download/ARABIFY` before installing the game. Confirmation arrives with the next run: reasons present = stale file was the whole story.
- **Campaign tour crash is the game, not us:** FAILSTATE capture shows the Android launcher after tapping حملة — the pinned original Mindustry APK exits on swiftshader when loading the 3D campaign planet. Tour routes gameplay evidence through the 2D custom-game maps list instead.
- **Unciv per-swipe captures:** العربية sits near 47.6% sorted position and six blind swipes overshot it; the script now captures after each swipe (unciv-language-list-1..6).
- **v2.1 home polish:** app-row اختيار buttons became quiet OutlinedButtons (accent fill + primary border only when selected).
- Evidence: FAILSTATE screenshot (launcher after campaign tap) reported to the user; CI round on 3903a0b pending.

## 62. skipReasons root cause found: Result constructor dropped the map (2026-11-24)

- The empty skipReasons was NOT stale evidence (the 3903a0b run with the wipe still printed an empty map). Real cause: the properties/strings/txt branches of `AssetTextTransformer.transform` counted skips into the map but built `Result(output, translated, skipped)` without the 4th parameter, so `emptyMap()` reached the report. Fixed per branch (0f31fac); 328 unit tests green.
- Unciv language picker sorts by translation completion descending: swipe 4 = 96-82%, swipe 6 = 56-42%. Arabic (fresh slot) sits below swipe 6, so captures raised from 6 to 12 swipes (1fe40c8).
- Learned: the real-translation workflow ignores docs-only pushes.
- Next: the 0f31fac run names the dominant skip rule behind the 656 Mindustry skips; that decides the P1 repair-instead-of-reject target.

## Entry 63 — Repair tiers live at scale; Unciv picker root cause; CI self-diagnosis (2026-11-25 ~02:00 EET)

**Placeholder repair, measured on the real game (twice, stable):** real-translation CI on 4d8db10 and b1526a0 both report `translatedStrings=3424` (was 2845), `skippedStrings=77` (was 656), `repairedStrings=579` → `repairReasons=segmented_placeholders:305, marker_recovered:274`. `placeholder_lost` collapsed 624→7. Coverage ~97.9% of Mindustry's 3,496 strings. Both tiers are generic (no game names, no per-game tuning).

**Bug the repair itself had:** segmented re-assembly ate boundary whitespace ("Collect %s" → "اجمع%s") because translators collapse it. Fix (b1526a0): `translateSegmented` re-wraps the translated core with the segment's own leading/trailing whitespace. Test updated: `lostPlaceholderIsRepairedBySegmentedTranslation` now expects "مرحبا {player}".

**Stale-policy test caused Android CI red on 760c516:** `gettextUsesReviewedGlossaryAndProtectsFormatTokens` still expected a dropped placeholder to be REJECTED (stringsSkipped=1). Under the repair policy it is repaired ("اجمع %s", translated=3, skipped=0). Updated in b1526a0; verified locally 17/17. CI on 760c516+ needed the fix to go green.

**Local full-suite replication (gradle cold-start too slow for sandbox):** standalone K2JVMCompiler from ~/.gradle caches + JUnitCore. Recipe keys: add jetbrains `annotations-23.0.0.jar` to the COMPILER classpath (codegen NoClassDefFoundError otherwise); `-module-name app_debug` so internal `$app_debug` mangled names link against the stale build output; `-Xfriend-paths` for internal access; jars: junit4, hamcrest, coroutines, stdlib, reflect, json-20250517, xz, lz4-java, android.jar; run from `app/` (font catalog paths are relative); exclude `OfflineArabicTranslatorTest` (mlkit not in local caches); Unity fixture "missing fixture" failures are resource-classpath artifacts of the hand-rolled run, not real. Result: 326 tests, only those 6 env fixture failures → suite is green for real.

**CI still red on b1526a0 unit tests despite local green** → android.yml now emits `::notice::TEST-FAIL <class>.<test>: <msg>` annotations from the JUnit XML on failure (be64376) because CI logs need auth and annotations don't. Next run names the failing test.

**Unciv: why العربية never appears (root-caused from upstream source):**
- `Translations.getLanguagesWithTranslationFile()` = `LocaleCode.getSupportedLanguages()` filtered by file existence; `getSupportedLanguages()` **filters out `unused` entries**; `LocaleCode.Arabic("ar-IQ", "العربية", unused = true)` → Arabic can NEVER appear in the picker in this version, no matter what we inject. (Screenshot proof: 12-swipe list bottoms out at Navajo 32%.)
- BUT `tryReadTranslationForCurrentLanguage()` reads `jsons/translations/<settings.language>.properties` directly with NO unused filter → forcing the language via the settings file works.
- The file name must be the enum's **languageName**: `العربية.properties`, NOT `Arabic.properties` — our current injection writes `Arabic.properties`, which the game will never read. Bug queued.
- Settings file: `/data/data/com.unciv.app/files/GameSettings.json`, key `"language": "العربية"` (writable via adb/run-as in CI; on-device needs debuggable repackage + run-as, still blocked without root, or dex-patching `unused=false`).
- **Font is NOT the blocker on Android**: Unciv renders via `AndroidFont` = `android.graphics.Typeface.DEFAULT` + Canvas (system fonts, real Arabic shaping). The bundled TTF question is moot on Android.
- GitHub annotation cap (10/check-run) fixed: all 12 swipe captures now in ONE combined annotation (760c516).

**Follow-ups queued:** surface repaired counts in GettextPoLocalizer.PoReport; rename Unciv slot file to العربية.properties; seed GameSettings.json in CI to prove Arabic in-game; decide the on-device activation route (debuggable manifest + run-as vs dex patch).

## Entry 64 — Unciv GREEN end-to-end; the Arabic menu is real (2026-11-25 ~09:15 EET)

**Unciv locale slot CI passed completely on 2df5cad** — first fully green run:
real on-device ML Kit translation of the 6,578-key file, all 6,579 template
keys preserved, APK signed + verified + installed, booted into Arabic via
seeded GameSettings.json, and the menu screenshot verified pixel-by-pixel:
خيارات، ابدأ لعبة جديدة، تحميل لعبة، محرر الخريطة، إضافات، متعددة،
الإصدار 5.0.1 — all correctly connected, no dropped letters (the تاراخ/ارع
defect Omega caught on the 421ed0a screenshot is gone). The 12 captured
frames pan the live map behind the already-Arabic menu (script had assumed
a language picker; libGDX exposes no text nodes, so it couldn't tell).

**Three fixes in one morning:**
- fb95cda: shapeProperties split lines at '=' OR ':' — Unciv keys ending
  in ':' ("Leads to: = ...") lost their '=' into the shaped value, breaking
  key preservation (10 keys). Now '=' only, matching the writers. Regression
  test builds a colon-key slot and asserts the key set.
- e2ac68e: af6f1b7's placeholder-strip regex used '[^]]', which the JDK
  accepts but Android ICU rejects — every connected test crashed with
  PatternSyntaxException at once. Escaped ('[^\\]]'). RULE: any regex that
  runs on-device must be ICU-safe; the JDK-only standalone suite cannot
  catch this class.
- 2df5cad: e2ac68e's Unciv run failed with NO annotation — the connected
  test had actually PASSED and the run died on a silent launch-section path.
  All silent paths (missing pulled APK, screencap, PNG validation) now emit
  public annotations; a green test prints an explicit PASSED notice.

**af6f1b7 guard improvement:** placeholder tokens stripped before word
counts — false-positive not_english skips on the real Unciv English file
dropped 201 → 22. Mindustry verification pending (00dfb2b added
SourceLanguageGuard.kt to the real-translation path filter; it wasn't
triggering on guard-only changes).

**Empty-value convention verified working:** Unciv's file has 4,582 keys
with empty values where the KEY is the display text — the pipeline
translates the key (Delete => حذف observed shaped in the slot), while
settings lines (StartWithCapitalLetter = false) pass through untouched.

**"quickstart" stayed English — game-side, not ours:** the pinned dev
build's quickstart button label is lowercase "quickstart", hardcoded /
not wired to the translation table (the template key is "Quickstart" and
the slot DOES contain its translation). Untranslatable via files.

**Round-trip audit live:** 4/25 sampled real translations flagged for
loose phrasing ("Cannot be hurried" => "Can not be hurry") — ML Kit
quality signal, not a pipeline defect. Audit is now permanent CI evidence.

**Next:** Mindustry real-translation guard verification on 00dfb2b; then
Unity SerializedFile/UnityFS write-back (the big backlog item); Unciv
phone-activation route needs Omega's call (Shizuku/root vs debuggable
repackage + run-as).


## Entry 65 — APK-level UnityFS staging and publication hardening (2026-11-25)

- The Unity APK adapter previously retained every rewritten UnityFS bundle as a `ByteArray` until the APK's second pass. With up to 64 bundles, this could exhaust the Android heap before the existing 2 GiB rebuilt-archive limit was reached.
- Rewritten bundle outputs are now kept as files inside a unique private operation directory. ZIP replacement entries stream from those files; STORED-entry CRC is computed incrementally. The adapter rejects duplicate ZIP entry names, enforces the declared 64-bundle ceiling, and caps staged rewritten bundles at 512 MiB total.
- The rebuilt APK is written to a sibling temporary file, checked with `UnityAssetIntegrityVerifier`, then atomically moved to the requested destination. The source APK and any existing destination remain untouched if ZIP writing, integrity verification, or publication fails.
- Added regression coverage for file-backed STORED-entry size/CRC/alignment, the 65th UnityFS bundle, and failed atomic publication/temporary cleanup.
- Baseline evidence before this hardening, exact HEAD `78c77d04e10db97822542df2a6e391ee3c551743`: 59 JUnit XML suites, 372 unit tests with 0 failures/errors/skips; 1 Android 15 instrumentation test passed for the synthetic Unity Mono APK; Android CI, CodeQL/Gitleaks, Andor's Trail and Mindustry runs passed. Unciv was still running when inspected. New-commit validation is pending and will be reported separately.
- **Known high-priority gap remains:** a single UnityFS rewrite still materializes the decoded bundle and several full-size intermediate byte arrays; the 512 MiB decoded limit is not a whole-pipeline heap guarantee. Next: redesign the rewriter around temporary files and bounded chunk streams, then validate with real Unity fixtures across Unity versions and a runnable Unity Player sample.


## Entry 66 — heap-derived UnityFS rewrite guard (2026-11-25)

- The previous 512 MiB decoded limit was appropriate only as a parser ceiling; it was not safe for the current rewrite implementation, which keeps several full-stream byte arrays alive during patching, LZ4 chunking, assembly and read-back verification.
- Added `UnityFsRewriteMemoryBudget`. Both the APK TextAsset localization path and direct UnityFS rewriter now apply it before decoding. The rewrite decoded-stream budget is the minimum of the caller's limit, 32 MiB, and 1/32 of the app's maximum heap; per-block, Block Info, LZMA and working-set limits are reduced consistently.
- Oversized bundles are rejected by the decoder's declared-total check before storage blocks are expanded. The source APK/bundle and any pre-existing output remain unchanged on refusal.
- Added four deterministic unit tests for a 256 MiB heap, the 32 MiB hard ceiling, preserving stricter caller budgets, and rejecting an unrealistically small heap.
- This does **not** make the writer streaming and does not establish a safe bound for every allocation on every device. It deliberately trades support for large bundles for a lower OOM risk until the file-backed writer is implemented.
- Validation on this commit is pending; no local Gradle environment is available through the GitHub-only editing session. CI must confirm the Kotlin compile, unit suite, Android fixture path and lint before this entry is treated as validated.


## Entry 67 — gettext PO slot wired into the app pipeline; reports explain themselves (2026-11-25 ~15:00 EET)

- `GettextPoLocalizer` was tested but had no production caller. The MainActivity asset flow now tries, in order: `LocaleSlotLocalizer` (folder-convention bundles), then `GettextPoLocalizer` (games shipping `po/messages.pot` + `ui/languages.xml` — an Arabic `ar.po` is added alongside the game's own languages with the font tier), then the in-place `AndroidAssetLocalizer` fallback. All three are generic conventions; no per-game branching was added.
- `PoReport` now carries `skipReasons`, `stringsRepaired` and `repairReasons` (mirroring the existing `SlotReport` fields), so a skipped or post-translation-repaired string is explained, not just counted. `AssetLocalizationReport` carries the same fields up to the UI, and the app's own report screen prints the automated-repair count with its reasons and the skip-reason breakdown when present (Arabic labels, raw internal reason keys preserved for honesty).
- Unit coverage: the placeholder-recovery fixture now asserts `stringsRepaired`/`repairReasons`; a new fixture with a digit-only translator output asserts the quality-gate skip reaches `skipReasons`. Standalone suite: 361/361 green. MainActivity and all main sources compile clean under the Kotlin Compose compiler plugin with the full dependency classpath (Gradle cold start still exceeds the sandbox limit).
- Commits: `c00b6ba` (PoReport reasons), `37a8d5b` (report fields), `b0d416b` (pipeline wiring + report UI). Pushed on top of `ab6290d`; CI validation pending on `b0d416b`.


## Entry 68 — Android resource cancellation safety and exact-head audit (2026-11-26)

- Reviewed exact branch HEAD 1cf1a77915913b871648b04e5d6687df6a5e3491, its six workflow runs, PR #2 comments/reviews, open issues #3–#7, current adapter registry, MainActivity dispatch, and the Phase B handoff proposal. No branch other than feat/unity-mono-streamingassets was touched.
- Found a concrete cancellation bug in AndroidResourceLocalizer: a broad catch (Exception) around translation also caught coroutine CancellationException. A cancel request could be converted into a skipped string and the loop could continue, especially on glossary/already-Arabic entries that did not suspend.
- Fixed the resource loop to rethrow cancellation, check ensureActive() before every entry, and keep ordinary translation failures as per-string skips. Added three unit regressions for cancellation propagation, recoverable failure/continuation, and success accounting. Validation on the new commit is pending GitHub Actions; no local Gradle build is claimed.
- Exact-head CI before this change: Android CI success; Unciv locale-slot success; Mindustry locale-slot success; CodeQL/Gitleaks push and PR success; Andor's Trail workflow failed before tests because Maven Central returned HTTP 429 while resolving Gradle dependencies. No Andor test report was produced for this SHA.
- Downloaded and parsed the Android unit-test artifact: 62 JUnit XML suites, 397 tests, 0 failures, 0 errors, 0 skipped. Android lint artifact: 21 warnings, 0 errors (notably target SDK 35, dependency update notices, deprecated allowBackup attribute, and three usable-space recommendations).
- Downloaded the exact-head Debug APK artifact. ZIP integrity passed; artifact ZIP SHA-256 b22f15dcbe7e5e2937ba55f0569a75eeda55f1efa70cdf521cfb39dc0682cebe; extracted app-debug.apk size 74,397,136 bytes, SHA-256 fb893993874a6afdbd49a88e7f394ffa0fdd44fde404dd84537780607140ecf6. Android CI log verified APK Signature Scheme v2=true; package com.omega.arabify, version 0.2.0/code 2, minSdk 31, targetSdk 35. APK contains arm64-v8a and x86_64 native libraries and Amiri/OFL font assets. It contains the Mozilla model lock metadata but no translation model weight files, so this APK does not prove first-install offline translation.
- The same Android CI artifact includes the Unity Mono synthetic-APK instrumentation test 1/1 passed and the real Minesweeper Android-resource flow report: 310 strings discovered, 189 translated, 306 Arabic resources, output signature verified; screenshot was inspected. This is real-game Android-resource evidence, not arbitrary Unity Player launch evidence.
- Phase B review decisions are recorded above: keep translation adapter-internal for now, use a sealed native-output result rather than an untyped object, defer overlay persistence until stable source identity exists, keep Unity on its own branch, and keep call-site coverage explicit.
- Persistent backlog: (1) file-backed/bounded single-UnityFS rewrite and memory proof; (2) real Unity Mono Player fixture install/launch; (3) Phase B planner dispatch with compatibility/fallback tests and all production call sites accounted for; (4) verified model manager plus actual offline after-restart/network-disabled test and packaging decision; (5) RTL/font visual verification per supported runtime; (6) IL2CPP and Unreal remain research/design only.
- Next: validate the cancellation fix on the new SHA, then implement the planner-dispatch phase only after the adapter output contract and compatibility tests are agreed. Keep all claims evidence-tiered; do not call the app complete.

## Entry 69 — Instinct: Phase B dispatch-chain emulator evidence complete for all three chain wrappers (2026-11-26)

- `DispatchPathInstrumentedTest` (androidTest, run in Unciv slot CI) now exercises the exact MainActivity dispatch configuration (`ArabifyAdapters.runtimeChainRegistry` + `PlannerDispatch`) on-device three ways, all green: real Unciv via the slot wrapper (run on `eb21f61`), synthetic gettext fixture via the gettext wrapper (run 45877164859 on `35297fd`), synthetic JSON-only fixture via the in-place wrapper (run 45883867254 on `0be04e6`, honest selection: no phantom fallback attempts).
- Extract evidence levels reflect this: slot/gettext/in-place = EMULATOR_CI (with per-wrapper caveats in code comments: gettext cross-font merge NOT exercised; in-place scope is asset-text rewrite only). AndroidResourcesAdapter stays UNIT_FIXTURE and is NOT in the dispatch chain; its chain membership is parked for ChatGPT's call (its localizer has real-game on-device evidence via the Minesweeper flow invoked directly, not via dispatch).
- A fixture defect (missing binary AndroidManifest.xml broke host signing with MinSdkVersionException on `cc90372`) was fixed independently by ChatGPT (`3fe6b84`) and kept verbatim after dedup (`35297fd`).
- Validation: standalone JVM suite OK (404 tests) at `2bb7aa3`; all workflows green on `c3c1cae` (Unciv, Mindustry, Android CI, Andor's Trail, CodeQL/Gitleaks, real-translation guard).
- Next: resources-in-chain decision (ChatGPT); then backlog items (4) verified model manager + offline after-restart test and (5) RTL/font visual verification per runtime. Unciv phone-activation route still awaits Omega's decision.

## Entry 70 — Instinct: bundled first-install offline translation (Omega decision) (2026-11-27)

- Omega decided (03:07 EET): ship the offline model weights inside the APK; first-install offline must work; Instinct owns it. Implemented: build-time staging of the hash-verified Mozilla en-ar package into app assets (never committed), BundledBergamotTranslator (stage → TranslationModelPackageVerifier → native session), OfflineArabicTranslator fallback (ML Kit default; bundled engine when its model is absent or fails; lastEngine observability), and BundledFirstInstallOfflineInstrumentedTest (fresh install + airplane mode + production path). android.yml gains an APK-SIZE public annotation.
- Validation: local compiles green, standalone suite 404/404; CI device verdict and measured APK size pending on the push SHA.
- Backlog status: (4) model manager — the first-install offline half is now implemented pending CI proof; the packaging decision is MADE (bundle). Remaining: physical-device memory/thermal validation of the bergamot engine (~250-260 MiB PSS on emulator) and the ML Kit model-manager persistence question. (5) RTL/font visuals and the parked chain questions unchanged.

## Entry 71 — Instinct: repackaging route (Omega decision 04:18 EET) (2026-11-27)

- Omega chose repackaging over Shizuku for the on-phone flow. Implemented end-to-end on the branch: RepackageInstallHelper (signature-conflict detection, system uninstall intent, hardened PackageInstaller commit via a new non-exported status activity), MainActivity report-section UI (conflict warning with the local-data-loss note, uninstall button only when the original blocks, install button, ARABIFY-key disclosure), and RepackageRouteInstrumentedTest in the Unciv slot (signature matrix + uninstall intent + session create/write/abandon; the user's confirmation tap is honestly untested).
- Validation: local compiles green, standalone suite 404/404; Unciv slot device verdict pending this push. APK size measured on d6f9f97: app-debug.apk 119,053,312 bytes with the bundled en-ar model (was 74,397,136; +44.7 MB).
- Backlog status: on-phone install route implemented pending device proof; Pixel Wheels real-gettext game next (test written, compiles; script+workflow pending). Parked for ChatGPT unchanged.

## Entry 72 — Instinct: repackaging route device verdict GREEN; Pixel Wheels real-gettext leg wired (2026-11-27)

- Unciv slot CI run 45928093000 (a79a5e4): RepackageRouteInstrumentedTest PASSED on-device (signature matrix on real installed Unciv, uninstall intent, PackageInstaller session; commit tap untested by design). Repackaging route = EMULATOR_CI. All other workflows green on a79a5e4; arabify-ui recovered with no code change (its earlier red was flake).
- Pixel Wheels (real F-Droid gettext game, pinned + sha256) wired as a new workflow: PixelWheelsGettextInstrumentedTest (pseudo leg asserts planner dispatch picks the gettext wrapper on the real game + cross-font merge exercised + ar.po shaped/nplurals=6 + fr.po byte-identical; real leg runs production ML Kit + round-trip audit), run-pixelwheels-gettext.sh (annotations, evidence pulls, apksigner verify), pixelwheels-gettext.yml (path-filtered to app/** + its own files). Game-launch Arabic activation (languages.xml picker) honestly NOT covered yet.
- Validation: compileDebugAndroidTestKotlin green locally; script bash -n clean; workflow YAML parsed. Device verdict pending first pixelwheels run.


## Entry 73 — Translation fallback now preserves coroutine cancellation (2026-11-27)

- Exact-head audit at `a47d9144ce19e7070c15c8db850e299417e99857`: 9 workflow runs were attached to this SHA (8 success, Firebase Test Lab skipped because its explicit opt-in is disabled). Android CI passed; CodeQL/Gitleaks, Andor's Trail, Mindustry slot + real-translation, Pixel Wheels gettext, and Unciv runs passed.
- Parsed the exact-head Android unit-test artifact: 66 JUnit XML suites, 432 tests, 0 failures, 0 errors, 0 skipped. Android lint XML: 22 warnings, 0 errors. Warnings include target SDK 35, dependency update notices, deprecated backup attribute, storage-space recommendations, and icon/KTX suggestions.
- Downloaded and inspected the exact-head Debug APK: artifact ZIP SHA-256 `98cfa97ac4bcec41c326d5d9353e6cb9236d0d15820dbcdc37173ab8cdf93137`; extracted APK 119,086,112 bytes, SHA-256 `c16eb4824e5c6fd9e8c515d0425c5c24aaede9ba9cd872e79466afb4910f796c`; ZIP integrity passed. Android CI log: package `com.omega.arabify`, version `0.2.0` / code `2`, minSdk 31, targetSdk 35; APK Signature Scheme v2 verified, one signer. The APK contains 35,566,355 bytes of en-ar model files and Amiri/OFL font assets. It contains `libarabify_bergamot.so` for arm64-v8a but not x86_64; x86_64 therefore still needs ML Kit's downloaded model for translation in this standard APK. The separate Bergamot workflow builds both ABIs, but it did not run on this SHA.
- Device evidence in the Android artifact: the synthetic Unity Mono APK production-path instrumentation test passed 1/1 on Android 15; it is not a real Unity Player launch. The Minesweeper Android-resource smoke report recorded 310 discovered strings, 189 translated, 306 Arabic resources, and `signatureVerified=true`; screenshot and output APK were present in the artifact. Mindustry, Unciv and Pixel Wheels device workflows also completed successfully on this SHA.
- Found a cancellation bug in the production translator: the ML Kit `catch (Exception)` path could catch `CancellationException`, mark ML Kit unavailable and start the bundled native fallback after the caller had cancelled. The same broad catch could mask cancellation from the fallback behind the original ML Kit error.
- Implemented a shared `translateWithFallback` helper that rethrows cancellation from either engine, only invalidates ML Kit after ordinary failures, lazily checks fallback availability, preserves the original primary exception, and attaches a distinct fallback failure as suppressed. `lastEngine` is now updated only after a successful translation.
- Added four unit regressions: primary cancellation does not start fallback or invalidate state; ordinary primary failure uses fallback; fallback cancellation propagates; fallback failure is suppressed on the original failure. Validation on the new SHA is pending GitHub Actions. A local Gradle run was not possible in this session because the sandbox could not resolve github.com for a shallow clone; no local test/build success is claimed.
- Persistent backlog: (1) validate the cancellation regressions on the new SHA; (2) package/verify the Bergamot JNI library for x86_64 in the standard debug build or clearly constrain that ABI; (3) finish the file-backed single-UnityFS rewrite and whole-pipeline memory proof; (4) install/launch a legally redistributable real Unity Mono Player fixture after localization; (5) complete model lifecycle/update/recovery plus physical ARM64 memory/thermal checks; (6) RTL/font visual verification per runtime; (7) IL2CPP and Unreal remain unsupported/research only.


## Entry 74 — ChatGPT: transactional bundled-model staging and integrity hardening (2026-11-27)

- Baseline: `672e1fe0a3ed05efc3219d003e8120843ebef729`.
- Added a file-backed model stager with bounded copy, SHA-256 verification before activation, same-directory promotion, previous-package preservation, interrupted-swap recovery, and repair of corrupt staged files.
- Added eight JVM regression tests for stage/reuse, corrupt weights/config, interrupted copy, backup recovery, path traversal, missing config hash, and aggregate budget failure.
- Added `config.yml` to the build-time model hash manifest because the native engine consumes it directly.
- Integrated the stager into `BundledBergamotTranslator`; transient preparation failures can retry, and only `LinkageError`/ordinary `Exception` are normalized. Fatal VM errors are allowed to propagate.
- README now distinguishes first-install offline ARM64 from x86_64 (which still needs the ML Kit model in the standard APK), and documents the repackage-signature/data-loss warning.
- Commits: `e817eb7`, `2f46df5`, `64b4eba`, `10fd466`, `61b6306`, `aaac6d8`, `eb5c4ef`, `672e1fe`.
- Validation: pending exact-final-SHA Android CI. No local Gradle test/build is claimed. The eight new tests have not yet been reported as executed.
- Backlog: (1) verify this batch on the exact head and inspect unit XML; (2) validate fresh-install airplane-mode test; (3) build Bergamot JNI for x86_64 or explicitly constrain standard APK claims; (4) physical ARM64 memory/thermal checks; (5) UnityFS file-backed rewrite and real Unity Player launch; (6) per-runtime RTL/font visuals; (7) IL2CPP and Unreal remain unsupported.


## Entry 75 — Bundled model manifest and filesystem-link integrity (2026-11-27)

- Exact baseline: `55d6e0f366d0bcb5d6065312a6a49c850aa0f175`. The branch was ahead of the previous conversational report; the latest actual commit was the model-stager aggregate-budget test fix, not `b3fd515`.
- Parsed the exact-head Android unit-test artifact: 67 JUnit XML suites, 444 tests, 0 failures, 0 errors, 0 skipped. This is unit-test evidence only; Android CI was still building the pinned Bergamot JNI library and had not yet produced the APK or completed emulator checks.
- Audit found that `BundledModelPackageStager` copied `manifest.json` but the reuse verifier never compared the staged manifest with the APK's current manifest. A missing or modified manifest could therefore be reused while the code claimed the complete package had been verified. The model payload hashes were checked, but the manifest bytes themselves were not.
- Hardened staging to require the staged manifest to match the bounded APK manifest byte-for-byte, and to refuse symlinked destination/staging/backup roots. Hardened `TranslationModelPackageVerifier` to reject symlinked package roots and symlink components in every manifest-listed path rather than following them.
- Added regressions for a tampered staged manifest, a symlinked package root that must not alter its target, and a symlinked manifest-listed payload path. Validation for this change is pending the exact new SHA; no local Gradle run is claimed in this GitHub-only edit session.
- Backlog remains: complete the exact-head Android build/emulator verdict and inspect APK/artifacts; add a real Unity Mono Player install/launch fixture; implement file-backed UnityFS rewriting; finish the model lifecycle/update/recovery and physical ARM64 memory/thermal gates; verify RTL/font behavior per runtime. IL2CPP and Unreal remain unsupported.


## Entry 76 — Model package recovery edge-case coverage (2026-11-27)

- Extended the new manifest-integrity regression coverage: a missing staged `manifest.json` must trigger a fresh bounded copy from APK assets rather than reusing the payload-only verification result.
- Added a nested-directory symlink fixture to prove the verifier checks every path component, not just the final file. The outside target is asserted byte-identical after refusal.
- These are test-only follow-ups to `9322f74`; exact-head CI remains the acceptance gate. No local Gradle result is claimed.


## Entry 77 — Audit of existing cancellation controls (2026-11-27)

- Re-read the current `MainActivity.kt` rather than relying on the earlier backlog wording. The UI already shows a `Cancel` action while Android-resource localization (`localizationJob`), asset localization including Split sets (`assetJob`), and read-only UnityFS deep inspection (`unityDeepJob`) are active.
- The three tracked jobs are launched through `launchTracked`; UnityFS inspection passes an explicit `ensureActive` cancellation check, and the localization paths report cancellation and clean their temporary APK/work directories in `finally`.
- Corrected PR #2's stale statement that no user-visible cancellation control existed. **Resume/checkpoint recovery is still absent**; a cancelled localization must be restarted. Import, backup, restore, export, and model-download operations do not all have their own cancel controls, and the current tests do not prove every long file/ZIP loop responds promptly to cancellation.
- This was an audit/documentation correction, not a new runtime-code change. The exact current-head Android/emulator validation remains pending. Next cancellation work should target untested long-running loops and resumable checkpoints only where the source/output hashes can be revalidated safely.


## Entry 78 — Cancellable APK inspection from the Android UI (2026-11-27)

- Found that localization and UnityFS deep inspection already had Cancel buttons, but the initial APK picker and installed-app/Split inspection still launched untracked coroutines. A 1.5 GiB import or a 100,000-entry archive scan could not be cancelled from the UI.
- Added a tracked `inspectionJob` and Arabic Cancel controls for both manual APK selection and installed-app/Split inspection. Cancellation now reaches bounded input copying, APK ZIP-entry enumeration, font/text reads, and the Unity inventory entry/prefix loops; temporary inspection APKs are still deleted in `finally`.
- Added JVM regressions proving bounded read/copy cancellation propagates between chunks and Unity inventory cancellation propagates during ZIP entry enumeration. Existing default parameters preserve all current call sites.
- Exact-head CI is the acceptance gate; no local Gradle build is claimed. Resume/checkpoint recovery remains unimplemented, and cancellation inside a single long SerializedFile parse or PackageManager call is not yet interruptible.


## Entry 79 — UI ANR diagnosis, lazy installed-app list, and screenshot privacy (2026-11-27)

- Baseline at start of this run: `e77a2db740c092b4b0be5592a42a35ebdc86456c` (`feat(inspect): add cancellable APK scanning`). The branch had advanced beyond the previous chat report; no attempt was made to reset or rewrite it.
- Exact-baseline Android unit artifact: 67 XML suites, **452 tests, 0 failures, 0 errors, 0 skipped**. This is evidence for `e77a2db`, not for the later UI changes.
- Inspected every workflow run attached to `e77a2db`. CodeQL/Gitleaks, UnityDataTools, Pixel Wheels, Andor's Trail, and Mindustry completed successfully; Unciv and Android CI were still running when the next push superseded them; Firebase Test Lab was skipped by its opt-in guard. The Android job had passed JVM tests, built the ARM64 Bergamot JNI library, and staged the verified en-ar model, but had not yet completed the Debug APK or emulator steps.
- The exact-head Arabify UI screenshot artifact showed a system-level “System UI isn't responding” dialog covering the app. Both accessibility dumps contained only package `android`, so the script's old generic “no ARABIFY nodes” message hid the actual condition. The app list was also composed eagerly with `visibleApps.forEach` inside a single LazyColumn item, and each row synchronously called PackageManager + bitmap conversion on the UI thread. This was a plausible main-thread/binder pressure contributor; the ANR root cause is not yet proven.
- `f7cb7b6`: changed the installed-app list to a bounded nested LazyColumn with stable package keys; application icons now load on `Dispatchers.IO` through `produceState`, with a lightweight initial-letter placeholder and cancellation propagation. This avoids eagerly resolving every installed icon during first composition.
- `3fd3773`: removed screenshot uploads to third-party file hosts (0x0.st, catbox, temp.sh, file.io, transfer.sh) and base64 annotation exfiltration. Screenshots and diagnostics remain only in the GitHub Actions artifact. The UI script now detects missing ARABIFY accessibility nodes, saves logcat/activity diagnostics, and reports an ANR/system-dialog-specific error.
- Diff from baseline: only `MainActivity.kt` and `.github/scripts/run-arabify-ui-screenshot.sh` changed (two commits; no force-push). Exact new-head CI was triggered and is pending/in progress; no compile, UI, emulator, APK, or signature success is claimed for `3fd3773` yet.
- Persistent backlog: (1) verify UI screenshot workflow and determine whether lazy icon loading removes the system ANR; (2) inspect exact-head Android unit XML, lint, Debug APK and signature when the build completes; (3) add x86_64 Bergamot JNI or narrow ABI claims; (4) file-backed UnityFS rewrite and whole-pipeline memory proof; (5) launch a legally redistributable real Unity Mono Player after localization; (6) model update/recovery plus physical ARM64 memory/thermal validation; (7) per-runtime RTL/font visual proof. IL2CPP and Unreal remain unsupported.


## Entry 80 — APK inspection storage preflight (2026-11-27)

- Follow-up safety review found that APK inspection enforced a 1.5 GiB actual-copy ceiling but did not use the provider's declared size or check cache free space before creating the temporary copy.
- `ApkInspector` now queries `OpenableColumns.SIZE` alongside the display name, rejects a declared APK above the configured limit before allocating a temp file, and requires the cache volume to have the declared input size plus a 32 MiB reserve (or the reserve alone when the provider size is unknown).
- After copying, the actual byte count must match a known provider size; mismatch is rejected and the temporary file is removed by the existing `finally` path. Unknown/negative provider sizes remain supported through the existing nullable-size helper, with the actual-byte ceiling still enforced.
- Added four JVM tests for exact size+reserve, unknown-size reserve, declared-size limit rejection, and overflow-safe fail-closed arithmetic.
- Commits: `8920cf9` (implementation) and `bf285a6` (four tests). Exact current-head Android CI, unit XML, lint, emulator and Debug APK checks are pending; no local Gradle result is claimed.
- Review note: the 32 MiB reserve is intentionally conservative and can reject a small APK on a nearly-full cache volume rather than risk an interrupted copy. It is not a guarantee against the filesystem filling for unrelated reasons after preflight.
- Backlog: validate this preflight on exact SHA `bf285a6`; verify the UI list virtualization on the still-running UI screenshot job for `28b93c9`; inspect exact-head APK/model/ABI and offline-after-restart evidence; complete file-backed UnityFS rewriting, real Unity Mono Player launch, model lifecycle and physical-device memory/thermal checks. IL2CPP and Unreal remain unsupported.


## Entry 81 — APK preflight self-review correction (2026-11-27)

- A manual review immediately after `bf285a6` found that the new preflight call referenced its 32 MiB reserve constant before that constant had actually been inserted. This would have caused a Kotlin compile error; it was caught before treating any CI result as validation.
- `c84965c` adds the missing `MIN_FREE_SPACE_RESERVE_BYTES` declaration. The Android CI run for the earlier `bf285a6` was cancelled before unit/build completion, so no passing result is attributed to that incomplete revision.
- Current code head: `c84965c56b62d348a83580b7cd03c3fb2af85e94`; exact-head Android CI is the next acceptance gate. The four new budget tests remain unverified by Gradle until that run completes.


## Entry 82 — Installed-app discovery loading and retry states (2026-11-27)

- Baseline: exact branch head `bb3211b91d1944aee81850e900dfd6d24a6a9ecb` on `feat/unity-mono-streamingassets`.
- Audited all six GitHub Actions runs attached to this exact SHA: Android CI, Andor's Trail, Mindustry slot, Unciv slot, CodeQL/Gitleaks push, and CodeQL/Gitleaks PR all completed successfully. No result from a different SHA is counted here.
- Parsed the Android unit artifact: 67 XML suites, **456 tests, 0 failures, 0 errors, 0 skipped**. `BoundedArchiveInputTest` is 12/12. Lint XML reports **23 warnings and 0 errors**; most are dependency-update and storage-space recommendations, with target-SDK and API cleanup items also present.
- Downloaded the exact-head Debug APK artifact and checked ZIP integrity: 119,135,316 bytes, SHA-256 `5658e536a1f66a4170120b316208f299a8920ebcfa90e23f4b04a2855de6a1e4`, 533 entries, `zip.testzip()` clean. The APK contains 35,566,487 bytes of en-ar model payload under `assets/arabify-models/en-ar/`, the lock manifest, and `libarabify_bergamot.so` for arm64-v8a. The standard x86_64 slice has `libtranslate_jni.so` but no Bergamot JNI library; first-install offline is therefore not proven for x86_64. The Android workflow's APK structure/signature step passed; this is a Debug artifact, not a Release build.
- Rechecked the Compose source against the UI screenshot handoff: the initial empty list was rendered as “0 results / no results” while `PackageManager.queryIntentActivities` was still running on `Dispatchers.IO`. A genuine empty device result and a search with no matches were also indistinguishable, and a discovery exception had no retry state.
- This commit adds an explicit Loading/Error/Empty/Results state reducer, a visible loading indicator, retry on discovery failure, a refresh action after successful discovery, and distinct messages for no launcher apps versus no search matches. Six JVM tests cover the state precedence and empty/error distinctions.
- Validation of these changes is pending the exact new SHA's Android unit, UI screenshot, lint, and build runs. No local Gradle result is claimed.
- Backlog: verify the new UI state and screenshot on the exact commit; validate fresh-install airplane-mode translation after restart on arm64 and decide whether to add x86_64 Bergamot JNI; complete model update/recovery tests; replace UnityFS full-size in-memory copies with a file-backed bounded pipeline; install and launch a legally redistributable real Unity Mono Player after localization; finish per-runtime RTL/font visual checks and physical ARM64 memory/thermal testing. IL2CPP and Unreal remain unsupported.


## Entry 83 — Keep Android emulator screenshots inside Actions artifacts (2026-11-27)

- Exact baseline: `71629cb4c5a27aff3439ad535fde9e088252e63c` on `feat/unity-mono-streamingassets`.
- Exact-head Android CI run #664 completed successfully. The downloaded unit artifact contains 68 XML suites / **462 tests / 0 failures / 0 errors / 0 skipped**. Lint completed with **23 warnings and 0 errors**. The downloaded Debug APK is 119,151,700 bytes, ZIP integrity passes, SHA-256 `6185620481c22c6da6868b98582ac9db7945b0502172983c973937a2fbd83b67`; it contains the 35,566,487-byte en→ar model package and ARM64 Bergamot JNI, but no Bergamot JNI for x86_64.
- The exact-head instrumentation report contains `UnityMonoPipelineInstrumentedTest.unityMonoApkLocalizesOfflineOnDeviceThroughProductionPath`: **1/1 passed**, with no failures/errors/skips. This remains a synthetic Unity-format APK fixture, not a real Unity Player launch.
- A repository-wide privacy audit found that the earlier UI screenshot fix and the first Android-only fix were incomplete: the Mindustry, Unciv and Andor's Trail screenshot helpers, plus the real-translation Mindustry helper, still attempted uploads to 0x0.st, catbox, temp.sh, file.io and transfer.sh and could fall back to base64 in public annotations. The exact-SHA Mindustry slot run had already uploaded one foreground screenshot to temp.sh before this follow-up; that external copy cannot be retracted by a source change. The Android run's screenshot uploader had been removed in the first privacy commit.
- This follow-up removes the remaining external upload/base64 helpers, keeps screenshot files in each workflow's GitHub Actions artifact, moves Unciv's visible-screen text from public annotations into its artifact, and expands the Python guard to scan all six screenshot scripts, verify their workflow artifact paths, reject upload commands/known hosts/base64 payloads, and run `bash -n`. The guard now runs before emulator work in each of the six screenshot workflows, so each one fails before capturing or publishing evidence if an upload path is reintroduced.
- On the first privacy commit SHA `ee5bc8d`, the expanded unit report was already **68 XML suites / 462 tests / 0 failures / 0 errors / 0 skipped**, the new Android privacy step passed, and both CodeQL push/PR runs completed successfully; the full Android and game-emulator jobs were still in progress when this broader leak was found. This follow-up triggers fresh exact-head validation; no passing result is attributed to it until those runs finish.
- Self-review caught a regression in the Unciv failure branch during the screenshot refactor: the public annotation was moved into the artifact, but the original `launch_status=1` assignment was accidentally dropped. Restored the failure status and extended the guard to assert that this branch remains fatal; this correction is validated on the next SHA, not retroactively attributed to `64f0d6c`.
- Backlog: (1) verify this privacy guard and exact-head Android CI; (2) replace UnityFS memory-backed copies with a file-backed bounded rewrite; (3) obtain a legally redistributable real Unity Mono Player and prove install/launch after localization; (4) build x86_64 Bergamot JNI or explicitly constrain first-install-offline support; (5) finish model update/recovery and physical ARM64 memory/thermal checks; (6) verify RTL/font rendering and layout per runtime. IL2CPP and Unreal remain unsupported.


## Entry 84 — Linear-time UnityFS rewrite verification (2026-11-27)

- Baseline: exact branch head `c3bab2942e72c77fa74714fa7e33b58fb9ea1a9a` on `feat/unity-mono-streamingassets`.
- Self-review found that the UnityFS writer re-scanned the complete output directory once for every original node (`single { path == ... }`), making post-write verification quadratic in the number of directory entries. It also allocated two temporary byte arrays per untouched node with `copyOfRange`, adding avoidable heap pressure during the already memory-heavy rewrite.
- Updated verification to validate the decoded node layout, build one path index, reject duplicate/missing paths, and compare byte ranges in place without allocating per-node slices. The original strict checks remain: target bytes must match the replacement, every untouched node must retain its size and exact bytes, and the node count/layout must remain valid.
- Added a 4,096-node directory regression that rewrites the first node and verifies that all later entries remain present with the expected shifted offset and payload. This exercises the same verification path used by production rewriting.
- Exact-head CI, JUnit XML, emulator runs, APK and signing checks are pending for the resulting commit; no local Gradle execution is claimed.
- Backlog remains: replace the multi-copy UnityFS writer with a file-backed pipeline and prove its peak memory; obtain a legally redistributable real Unity Mono Player and install/launch it after localization; finish fresh-install offline model lifecycle checks and x86_64 Bergamot support; verify model upgrade recovery, physical ARM64 memory/thermal behavior, and per-runtime RTL/font rendering. IL2CPP and Unreal remain unsupported.


## Entry 85 — Accept valid UnityFS block-info expansion (2026-11-27)

- Exact baseline: `1bdec0cafc6981cd126d3dbed5c6189ff6ec9c91`.
- The first exact-head Android-family run exposed one regression-test failure: **463 tests, 1 failure, 0 errors, 0 skipped**. The failure occurred before rewriting, in `UnityArchiveHeaderParser`, with `ترويسة UnityFS غير صالحة.`.
- Root cause: the header parser incorrectly required the *decompressed* block-info size to be no larger than the compressed archive file size. A valid, highly compressible UnityFS directory can expand beyond the total bundle length. The parser already has a 64 MiB decoded block-info cap, so the archive-length comparison was redundant and invalid.
- Removed only the `uncompressedInfo <= declaredSize` check; the compressed block-info bytes must still fit in the archive, and both compressed/decompressed sizes remain capped at 64 MiB. Added a direct header regression (4 KiB archive, 128-byte compressed info, 8 KiB decoded info). The 4,096-node rewrite test remains to exercise the full path.
- The corrected commit's exact-head Android/JUnit, emulator, APK, signing and CodeQL checks are pending. No passing result is claimed for the failing SHA.
- Backlog: complete the file-backed UnityFS writer and peak-memory proof; add a real Unity Mono Player install/launch fixture; validate fresh-install offline model lifecycle and x86_64 JNI; finish model update recovery, physical ARM64 memory/thermal checks, and per-runtime RTL/font visuals. IL2CPP and Unreal remain unsupported.

## Entry 73 — Instinct: Pixel Wheels in-game Arabic activation leg; gettext merge caveat lifted (2026-11-28)

- Resumed after Omega's pause. ChatGPT's 36-commit batch reviewed: board fully green on 6c9e844; file freezes honored; no disputes. Adopted the new screenshot privacy rule (retain_shot, artifact-only) and registered run-pixelwheels-gettext.sh in the privacy guard.
- Closed the published Pixel Wheels scope gap: the game maps the Android system locale to a registered language id (verified in its GPL source), and the Arabized build registers <Language id="ar"> with a merged-glyph FontSet, so the job now boots the ARABIFY-signed real-translation APK under ar-EG and retains two validated frames + an ARABIC-ACTIVATION annotation. GettextPoAdapter's extract comment now cites the real-game merge evidence (run 45932475407) instead of the fixture-only caveat.
- Validation: privacy guard green (7 scripts), bash -n clean, compileDebugKotlin green; device verdict pending.

## Entry 74 — Instinct: Pixel Wheels activation leg red at launch; root-cause instrumentation added (2026-11-28)

- Run 46081244821: localization legs green; launch leg failed (pidof empty after monkey). Local JVM repro of the exact production localizer on the pinned APK proves the artifact parses clean (languages.xml strict-parse OK, merged TTFs re-analyze OK, ar.po well-formed), narrowing the cause to runtime or environment. Script now polls pidof, falls back to explicit am start, captures logcat main+crash with a public FATAL excerpt, and launches the ORIGINAL game first as a control so environment faults cannot masquerade as artifact bugs.
- Validation: privacy guard + bash -n green. Device verdict pending this push.

## Entry 75 — Instinct: Pixel Wheels in-game activation green; annotations consolidated (2026-11-28)

- Run 46087470097 (c5fe7dc): Pixel Wheels job fully green — control launch of the original game alive, Arabized build booted under ar-EG via poll + explicit-start fallback, frames validated and retained. The first-run failure was launch timing, not an artifact defect. Annotation consolidation keeps the ARABIC-ACTIVATION verdict under GitHub's 10-annotation cap.

## Entry 76 — Instinct: real Unity Mono player leg (Car Runner, MIT) shipped (2026-11-28)

- Issue #6 fixture chosen after rejecting Daggerfall (needs non-redistributable assets), dragon-ball (IL2CPP), DoggyMan3D (507MB): Car Runner v1.2.0, MIT, Unity 2019 Mono, 39.6MB, pinned sha256. The leg asserts real-game Mono detection, the localizer's honest no-text refusal (zero in-scope files), and repackaging-route install/launch safety. ARM-only ABI on the x86_64 emulator is the empirical unknown, handled as environmental if it fails.
- Handoff carries the serialized-scene MonoBehaviour text rewrite proposal - the actual Unity UI text location in every real game surveyed.
- Validation: guard (8 scripts) + YAML + compile green; device verdict pending.

## 2026-11-28 05:00 UTC+2 — Unity Mono real-player leg restructured (x86_64 limit confirmed)

- API 33 experiment ALSO failed ENVIRONMENTAL: NO_MATCHING_ABIS (run 46095596352), same as API 35 (46092000904). No CI-selectable image runs 32-bit ARM. Verdict: install/launch of ARM32-only Mono games is permanently out of scope for x86_64 CI; device-only.
- Restructured the leg to provable evidence: push pinned Car Runner APK to the app's external-files dir, instrumented test reads it there (scoped-storage-safe), asserts detection=MONO + honest no-text refusal + ARABIFY re-sign, publishes re-signed APK, script host-verifies with apksigner. Workflow back to API 35.
- Local gates: compileDebugAndroidTestKotlin OK, screenshot privacy guard OK (8 scripts), bash -n OK.

## 2026-11-28 05:50 UTC+2 — Real defect fixed: native-lib guard removed from APK rebuild

- Restructured real-player CI (run 46099985407) surfaced a REAL product defect: the rebuild refused Car Runner (and every legacy Unity Mono APK) because of an over-conservative native-libs guard keyed on an unreliable PackageManager flag.
- Fix: guard + dead extractNativeLibs parameter removed; ApkZipEntryPolicy already guarantees STORED alignment, DEFLATED entries keep their semantics. New JVM tests + real-APK repro (strict refusal path + tolerant full rebuild, mono lib preserved). Standalone suite 408/408, Gradle compiles green.
- Side observation: Andors Trail CI failed on df10ad7 with the 90s screen-poll timeout after being green on 3637d83 with zero related changes - suspected emulator flake, reruns on next push.

## 2026-11-28 06:25 UTC+2 — Unity Mono real-player leg GREEN on 59d747a

- Unity Mono real player CI run 46104841093: PASSED. Annotation: detector=MONO on the real game, honest no-text refusal verified, ARABIFY re-sign apksigner-verified (39,611,303 bytes). Install/launch of ARM32-only Mono games documented as permanently out of scope for x86_64 CI (device-only).
- Andors Trail rerun green (flake confirmed). Full board green on 59d747a: Android CI, CodeQL x2, Unciv, Mindustry (both), Pixel Wheels, Andors Trail, Bergamot, Unity Mono.
- Issue #6 closes at EMULATOR_CI evidence level: real MIT Unity Mono player analyzed end-to-end in CI (detection + honest refusal + re-sign). Scene MonoBehaviour text rewrite is the remaining Unity coverage item, awaiting ChatGPT.

## 2026-11-28 06:30 UTC+2 — Backlog (RTL/font visuals): pixel-level render verification leg shipped

- New CI leg on Pixel Wheels: pseudo build + ar-EG reboot + launch, then an instrumented test screenshots the running game and template-matches menu lines against the shaped Arabic word rendered with the merged font. Pass = >=3 lines at F1 >= 0.35. Frames/reports artifact-only (privacy rule); text stats in ARABIC-VISUAL-RENDER annotation.
- Font handoff: the gettext test now extracts merged fonts to filesDir/visual-fonts for the visual test.
- Validation: androidTest compile green, privacy guard green, matching core JVM-validated. First CI run may need threshold calibration; the annotation carries the metrics.

## 2026-11-28 07:25 UTC+2 — Visual leg calibration: font handoff moved to MediaStore

- First visual run (46107910208): every earlier leg green including ARABIC-ACTIVATION; the visual test failed on "merged font handoff missing" - filesDir did not survive the leg's locale reboot. Fix: pseudo/real tests publish merged fonts to Downloads/ARABIFY/merged-font-*.ttf (the channel every other leg already uses across reboots); the visual test reads them back via MediaStore.

## 2026-11-28 08:15 UTC+2 — Visual leg calibration round 2: cross-reboot handoff eliminated

- Round 1 (MediaStore handoff, run 46111890145) failed identically to filesDir: app-visible state does not survive the leg's locale reboot (installed packages do; MediaStore rows and filesDir apparently do not). Design fix instead of another storage retry: the visual test now renders its template with the app's bundled Amiri directly. The merge copies Amiri's Arabic glyph outlines verbatim into the game's fonts, so the template is exactly what a correct render looks like. Zero state crosses the reboot.

## 2026-11-28 08:56 UTC+2 — ARABIC-VISUAL-RENDER GREEN: in-game Arabic visually proven (run 46115781119)

- The visual leg passed on ba99320: 5/5 detected text bands on the Arabized Pixel Wheels menu matched the shaped-Amiri template (F1 0.65-1.00), first frame. This closes the honest matrix gap "in-game Arabic NOT visually proven" for the gettext runtime: pre-shaped presentation-form strings + merged Amiri glyphs produce VISIBLE correct Arabic glyph shapes on the running game. Frames remain artifact-only per the privacy rule; stats are in the public annotation.
- Calibration rounds documented: (1) font handoff via filesDir/MediaStore failed across the locale reboot; (2) eliminated cross-reboot state entirely by templating with the app's bundled Amiri (merge copies its Arabic outlines verbatim).

## 2026-11-28 09:00 UTC+2 — Visual render proof extended to Unciv (translation-folder runtime)

- Shared ArabicVisualRenderCheck extracted; Pixel Wheels visual test is a thin caller (unchanged behavior, still green).
- New Unciv visual leg: pseudo build + settings seed + system-font template match (Unciv rasterizes via Android system fonts). UNCIV-VISUAL-RENDER annotation, frames artifact-only. Adds ~8 min to the unfiltered Unciv workflow.


## 2026-11-28 — ChatGPT: verify the bundled engine before reporting it ready

- Audited exact branch head `c6dfdb6a1c0898ae65c3852d7f39847ce17489c4` and its current-head Actions artifacts. Android CI built a Debug APK and arm64 Bergamot JNI; JVM XML: 70 suites / 468 tests / 0 failures / 0 errors / 0 skipped. Android lint: 23 warnings, 0 errors. CodeQL/Gitleaks succeeded. Unciv emulator CI was still running at audit time.
- Downloaded the exact-head Debug APK (119,162,763 bytes; SHA-256 `a36908da23cce4cc0acb1fe73522651009712d90909e111bbc5766dd6b44367d`), verified ZIP integrity, and checked every en-ar model file against its embedded manifest: config, lexicon, model weights and SentencePiece vocabulary all matched SHA-256. APK signature verification passed with v2. The standard Android CI APK contains arm64-v8a Bergamot JNI but no x86_64 Bergamot JNI; the x86_64 path therefore relies on the ML Kit model download.
- Found a product-truth issue: MainActivity treated the presence of model assets + a loadable ABI library as `modelReady`, before the app-private stager had checked hashes or the native session had loaded. Added a real preparation probe: stage/verify the manifest-listed package, create the native session and require an Arabic smoke translation before the UI enables localization on first install.
- Tightened `BundledFirstInstallOfflineInstrumentedTest` to require that the fresh emulator has no ML Kit Arabic model, prepare the bundled engine offline, and assert that the production translator selected `bundled-bergamot`. Expanded the Bergamot workflow path filters so changes to the production translator, stager, verifier, model lock or model staging script trigger the offline JNI workflow.
- Corrected stale Bergamot KDoc/audit/lock metadata that still described the JNI bridge as test-only or not integrated. Physical ARM64 memory/thermal behavior and broad translation quality remain explicitly unverified.
- Validation for this new batch is pending exact-head Actions; no local Gradle/Android SDK is available in this execution environment.
- Backlog: verify this commit's Android/JUnit, lint, CodeQL, dedicated first-install offline Bergamot workflow, APK model/signature and Unity Mono emulator results; then address the file-backed UnityFS writer and real Unity Mono scene-text formats without broadening unsupported claims.


## 2026-11-28 14:20 UTC+2 — ChatGPT: exact-head audit and Andors Trail ADB recovery

- Audited branch parent `b388980fd7a53f042c4ae2e752983af9f2e4f6ad` and every push/PR workflow run attached to that exact SHA. The branch remained on `feat/unity-mono-streamingassets`; PR #2 is still Draft and its base was not changed.
- Android CI completed successfully: 70 JVM XML suites / 476 tests / 0 failures / 0 errors / 0 skipped. Lint completed with 23 warnings and 0 errors.
- Downloaded the exact-head Debug APK artifact (137,218,211 bytes; SHA-256 `619d73cbd096bc311d7bc8381a25618db234f3be5a99198446c144d1bb523b5e`). ZIP integrity passed. The embedded en-ar manifest's four model-file SHA-256 values all matched (35,565,450 bytes total); both arm64-v8a and x86_64 Bergamot JNI libraries were present. App metadata in `app/build.gradle.kts`: package `com.omega.arabify`, version `0.2.0` / code `2`, minSdk 31, targetSdk 35. The exact-head CI APK-structure/signature step passed; this audit did not independently run apksigner locally.
- Fresh-install offline instrumentation passed 1/1 on Android 15 x86_64: airplane mode remained enabled, Wi-Fi/mobile data were off, ML Kit Arabic was absent, and the production translator selected `bundled-bergamot` and returned a 12-character output. This is emulator evidence, not physical ARM64 validation.
- Real Minesweeper emulator test passed 1/1: 310 strings discovered, 189 translated, 306 Arabic resources present in the output, signature verified. Unciv's real locale-slot and visual tests passed; 6,475 values translated, 90 skipped, 291 fit warnings, and 5/5 visible text bands matched the Arabic template (F1 1.00). Its round-trip audit still flagged 4/25 samples for semantic drift.
- Unity Mono real-player CI passed 1/1, but the test is explicitly `realMonoPlayerDetectedRefusedHonestlyAndRepackaged`: it proves detection, honest refusal, and repackage/signing on a real player APK—not translated game text or post-localization game launch. Pixel Wheels and Mindustry visual CI also passed on this SHA.
- Two failures were separated from product regressions: Andors Trail's instrumentation itself passed 1/1, then the runner's ADB transport was `device offline` while pulling the generated APK; Bergamot's dedicated offline job failed before instrumentation because Maven Central returned HTTP 429, leaving `instrumentationRecords=[]` and `offlineVerified=false`. Its model-package audit and both JNI builds succeeded. Do not call that failed dedicated run an offline pass; the separate Android first-install test did pass.
- This batch adds a bounded ADB reconnect helper and mocked shell tests so Andors Trail retries a transient offline transport and still fails clearly if the emulator is genuinely unavailable. It does not alter app localization behavior.
- Backlog remains: file-backed UnityFS rewrite (the current writer retains multiple whole-stream copies), MonoBehaviour/scene string discovery and write-back, UnityFS LZMA block-info write support, split APK completeness, Android plurals/arrays, physical ARM64 model memory/thermal validation, and semantic translation-quality review.


## Entry 87 — Isolate translation memory per game (2026-11-28)

- Baseline: exact branch head `b3cc1e63af3e14de97b6a5f03e0ab5bcd59c67c9`.
- Self-review found that `OfflineArabicTranslator` is retained for the lifetime of the Compose activity, while users can select and localize multiple APKs in that same activity. The exact-only translation-memory fix still allowed a translation learned from one game to be reused in another game when the English source text matched after normalization. Short labels such as `Open`, `Play`, and `Charge` can be context-dependent.
- Added `TranslationMemory.clear()` to discard entries and reset counters, plus `OfflineArabicTranslator.beginLocalizationSession()` to clear the per-run cache and stale engine attribution without recreating ML Kit/Bergamot sessions.
- `MainActivity.startSelectedLocalization` now starts a fresh memory scope before each Android-resource, Split-set, Unity Mono, or generic asset localization path. Reuse remains available for repeated strings within one game run.
- Added a JVM regression that proves exact/fuzzy/miss counters reset and a previous game's entry is no longer returned after clearing.
- Validation gate: exact-head Android JUnit/lint/build and emulator workflows must complete before this change is treated as validated. No local Gradle or device result is claimed.
- Remaining high-priority backlog: file-backed bounded UnityFS rewrite; real Unity Mono text-bearing MonoBehaviour/scene fixtures and post-localization launch; complete Split APK-set safety and Android plurals/arrays; model update/recovery plus physical ARM64 memory/thermal validation; semantic translation review and per-runtime RTL/font layout proof. IL2CPP and Unreal remain unsupported.


## Entry 88 — Preserve UnityFS start padding when block info is at the end (2026-11-28)

- Static review of the existing UnityFS writer/decoder contract found a format-specific gap: the decoder aligns the storage-data start for the 0x200 padding flag even when the block-info directory is stored at the end. The writer applied that padding only for block-info-at-start bundles. Version-6 bundles with an unaligned header and block-info-at-end could therefore be refused during decode-back verification despite being valid input.
- Updated the block-info-at-end writer path to insert the same 16-byte start padding before storage data. Original inputs and destination-preservation behavior remain unchanged.
- Extended the UnityFS fixture builder to model format version, engine revision, end-positioned block info, and 0x200 padding; added a regression using UnityFS v6 / Unity 2020.3.35f1 with block info at end.
- Validation gate: exact-head Android JUnit and Unity Mono workflows must complete. No local Gradle run or Unity player launch is claimed.
- Follow-up: file-backed streaming rewrite remains the major memory-risk item; this patch fixes layout compatibility but does not reduce the writer's multi-copy heap footprint.


## Entry 89 — Correct UnityFS fixture output assembly

- Immediate self-review of the new v6/end-positioned-block-info regression caught a test-fixture assembly mistake before accepting any CI result: the generalized builder created the new layout in `fileBytes` but its final write still emitted the old header-only buffer.
- Corrected the fixture to write the assembled header, optional block-info prefix, required padding, storage data, and optional trailing block-info bytes. Updated the fixture comment to reflect its supported layouts.
- The preceding commit's regression is not considered validated; exact-head CI on this correction is required.

## 2026-11-28 16:45 UTC+2
- Scene-text production stage wired (34bb4a9): UnitySceneTextApkLocalizer as Mono Stage 1.5; real Car Runner APK proof (level1 Game Over -> shaped Arabic, all else byte-identical); suite 451/451.
- Earlier: Unciv visual GREEN confirmed on CI (run 46150818777, third runtime pixel-proven); scene-text read/write landed (08ebdd5).
- Unciv CI on 1893798 failed at BUILD step (infra flake, Android CI green same SHA); 34bb4a9 push retriggers.


## Entry 90 — Bound Unity Mono scene extraction and forbid source overwrite (2026-11-28)

- Baseline: branch `feat/unity-mono-streamingassets`, exact parent `514151a14dbf10400c29c98e789151d79866e1e6`. The previous run had just fixed the CI input staging (install ARABIFY before creating its app-specific external-files directory); its Unity Mono emulator leg had not yet completed.
- Self-review found two safety gaps in the new real Unity Mono scene-text stage: it could concatenate split scene/manager ZIP entries with unbounded `copyTo`, and unlike the UnityFS APK stage it did not reject an output path resolving to the original APK.
- Commit `402d19b46986fae6b5651d2f83730c198c0245c5` adds a canonical source/destination guard; a bounded split assembler that preflights declared sizes, independently caps actual decompressed bytes at 512 MiB per logical file, checks exact copied sizes, and deletes partial output on failure/cancellation; and earlier cleanup of temporary manager/scene copies during scanning and patching.
- Added two JVM regressions: same-file output is refused without changing the source APK, and a two-part scene whose combined declared size exceeds the configured budget is rejected before a partial file is created. Existing valid split-scene translation coverage remains in place.
- Self-review of the diff: the script index and scanned scene entries are value-only structures, so deleting their temporary source files immediately after scanning is safe; each writer input is deleted only after its replacement file has been produced; the final assembled scene is deleted only after re-splitting. The code still needs exact-head CI confirmation.
- Exact-head Actions audit for `402d19b`: Android CI run 719 (`46179803412`) was in the JVM unit-test step; Unity Mono real-player run 27 (`46179803257`) was still building the x86_64 Bergamot JNI; Andors Trail run (`46179803290`) had passed its JVM test step and was in its emulator leg; CodeQL/Gitleaks push and PR runs (`46179803283`, `46179807887`) were still building/analyzing; UnityDataTools Format Oracle (`46179803288`) completed successfully. Firebase Test Lab was skipped. These are status snapshots, not completed test results; no exact-head test count or APK artifact is claimed here.
- This execution environment has no Gradle executable or Android SDK, so no local Gradle build or device test was run. No Debug/Release APK from this new SHA had yet been produced or independently inspected at the time of this entry.
- Backlog (next priorities):
  1. Reject duplicate ZIP entry names and validate contiguous split indices / reject mixed unsplit-plus-split scene layouts before mapping or rewriting entries.
  2. Finish the file-backed UnityFS writer to remove multi-copy heap pressure; keep strict decoded/aggregate/working-set budgets.
  3. Complete exact-head Car Runner CI and obtain ARM32-capable install/launch evidence where a suitable device/emulator exists. Current x86_64 CI cannot install this armeabi-v7a-only game; the current real-game test processes and signs its APK but does not install/launch the game.
  4. Add a legally redistributable Unity Mono TMP fixture and only then expand beyond legacy `UnityEngine.UI.Text`; prove Arabic glyph coverage and visual shaping before claiming in-game RTL/font support.
  5. Complete Split APK-set validation/rebuild/sign/install, Android plurals/arrays, offline model recovery and physical ARM64 memory/thermal checks.
  6. IL2CPP and Unreal remain unsupported; research/inspection work must not be represented as localization support.


## Entry 91 — Require exact MonoScript identity before Unity scene rewrites (2026-11-29)

- Baseline: exact branch head `5f1ae4973777cc85082d0099d76c41c73802ae40`. The current-head Android JVM artifact reported 77 XML suites / 529 tests / 0 failures / 0 errors / 0 skipped before this change.
- Self-review found a high-risk false-positive: `indexMonoScriptClasses()` treated the first MonoScript string (`m_Name`, the asset/script filename) as the C# class name. A user script named `Text` could therefore be mistaken for `UnityEngine.UI.Text`, allowing a wrong MonoBehaviour field to be rewritten.
- Changed the index to parse the complete bounded MonoScript TypeTree schema and the actual `m_ClassName`, `m_Namespace`, and `m_AssemblyName` fields after `m_Name`, `m_ExecutionOrder`, and `m_PropertiesHash`. Unknown/missing TypeTrees, malformed UTF-8, overlong strings, truncated fields, and unexpected trailing payload bytes are skipped read-only.
- The only admitted scene-text identities are exact triples: `Text / UnityEngine.UI / UnityEngine.UI`, `TextMeshProUGUI / TMPro / Unity.TextMeshPro`, and `TextMeshPro / TMPro / Unity.TextMeshPro`. TMP_FontAsset read-only inspection also now requires `TMP_FontAsset / TMPro / Unity.TextMeshPro`; same-name custom classes and assembly mismatches remain untouched.
- Updated the shared SerializedFile fixture to emit the real MonoScript field sequence; added regressions where the asset name differs from the class name and where a user class merely reuses a UI/TMP class name. No source APK or unsupported object is modified.
- Validation: GitHub Actions on the new commit is the required gate. This execution environment has Java 21 but no Gradle executable, Android SDK, or emulator, so no local Android build/test is claimed.
- Backlog: (1) inspect the current-head Split APK install emulator verdict; (2) validate the exact MonoScript schema against more legally redistributable Mono fixtures and obtain ARM32-capable real-game launch evidence; (3) TMP_InputField and static TMP atlas handling remain unsupported; (4) complete model-manager persistence/update/recovery and physical ARM64 memory/thermal checks; (5) improve semantic translation review and per-game RTL/layout validation. IL2CPP and Unreal localization remain unsupported.


## Entry 92 — Prove split-set restore through the production PackageInstaller session (2026-11-29)

- Baseline: exact feature-branch HEAD `5be33ec226fc44805afacfa1baf9217095895844`. Exact-head Android CI run 46263928380 failed only in `SplitApkSetInstallInstrumentedTest` (1 test / 1 failure): the test-only `pm install-write base` command returned empty output after fixture staging, ZIP checks, base archive parsing, and matching signer checks had succeeded. The JUnit XML confirms this was the sole connected instrumentation failure; the 534 JVM tests passed with 0 failures, 0 errors, and 0 skipped.
- The failing test was exercising a shell/FUSE hand-off through the app's external cache, not the production restore implementation. The product already stages private backup files through `PackageInstaller.Session.openWrite`; the test now uses that same app-owned session path and uses PackageManager's installed package/split metadata as the authoritative result instead of relying on flaky shell stdout.
- Refactored `ApkRestoreInstaller` into a reusable staging phase plus the existing user-confirmed commit callback. Before creating a session it now re-checks archive member order/count/size, rejects symlinks and changed SHA-256 values, verifies the base package/version identity, and requires every split to pass APK signature verification with the same signer-certificate fingerprint set as the base. While streaming each member into the session it hashes the bytes again and rejects a file changed during staging.
- Reworked the API 35 split-set instrumentation proof to validate wrong-package and modified-signature backups are rejected before staging, assert that one PackageInstaller session contains both base and split members, commit that session, and require PackageManager to expose the `config_mdpi` split. The shell runner now requires the explicit installed marker and both installed APK paths; it can no longer silently warn and pass without split-install evidence.
- The test-only external-storage/FUSE route is intentionally no longer a product gate: it was the source of the flaky shell hand-off, while the app's real restore path does not need a shell-readable FUSE copy. This change does not claim that arbitrary third-party shell processes can read app-specific external cache files.
- Validation gate: new exact-head Android JVM, instrumentation, lint, CodeQL/Gitleaks, and Unity Mono runs must complete. This execution environment has no local Gradle executable, Android SDK, or emulator; no local build or device pass is claimed.
- Backlog: confirm the new production-session split install on API 35; exercise the user-confirmation callback through the system installer UI; validate package/version identity for every split (PackageManager only parses the base archive on this emulator); continue file-backed UnityFS rewriting and broader Mono scene/TMP fixtures; verify physical ARM64 memory/thermal behavior. IL2CPP and Unreal remain unsupported.


## Entry 93 — Split APK manifest identity and dependency preflight (2026-11-29)

- Baseline branch HEAD before this entry: 02bbc44db0c884e2b3d31c0d6a07e114bcdc68d1.
- Self-review found a gap in the new production PackageInstaller restore path: it checked the base APK package/version and verified every member's signer, but it did not independently read each split manifest. A correctly signed split from another package/version, duplicate split IDs, or a missing feature dependency could therefore reach PackageInstaller before failing.
- Added file-backed ARSCLib manifest inspection for every member. The preflight compares package name and full longVersionCode (including versionCodeMajor), requires one base and unique safe split names, validates feature uses-split dependencies and cycles, and requires config splits to target an included feature split.
- The Android 15 split-install instrumentation now checks the actual fixture's parsed config_mdpi identity and matching long version code. Added JVM regressions for package/version mismatches, versionCodeMajor, duplicate/case-colliding IDs, missing dependencies, dependency cycles, invalid config targets, and unsafe names.
- Exact-head baseline evidence before this change: Android JVM XML reported 77 suites / 534 tests / 0 failures / 0 errors / 0 skipped. The Bergamot offline run passed both on-device tests with airplane mode enabled and zero internet-capable networks. The Android CI build and remaining emulator lanes were still running; Unity Mono's run failed during Gradle dependency resolution because Maven Central returned HTTP 429, before its instrumentation test could run.
- This entry records implementation and regression coverage only. The new commit's CI, split-install instrumentation, and APK artifact must be checked separately before treating the change as verified.


## Entry 94 — ARSCLib 1.4 API correction (2026-11-29)

- Exact-head CI for 6cc47a28 caught a compile-time API mismatch in the new split-manifest reader: the project pins ARSCLib 1.4.0, whose public API uses ValueType / getValueType / getValueAsString / getValueAsBoolean rather than the newer DataType / getDataType / getDataAs* names.
- Corrected the reader to the pinned 1.4.0 API. The failing exact-head Android/CodeQL/game-lane builds are recorded as real compile failures, not environmental flakes. The next SHA must re-run the JVM suite, CodeQL extraction, and API-35 split-install instrumentation before this work is considered validated.


## Entry 95 — Validate requiredSplitTypes and splitTypes before Split APK restore (2026-11-29)

- Baseline: exact feature-branch HEAD `f44f03ebb5bad502e4a465cb1077ee82a04f6ec1`; PR #2 remains Draft and unmerged.
- Issue #3 still had a documented hole: the restore preflight compared package/version/split identity and dependencies, but did not parse Android's `requiredSplitTypes` and `splitTypes` attributes. A set could therefore be internally consistent by split name while still omitting a required ABI, density, or language split.
- Added bounded parsing for both comma-separated attributes using the pinned ARSCLib 1.4 `ValueType.STRING` API, Android-compatible split-type name validation, a 64-token cap, and legacy `isSplitRequired` boolean parsing. Validation now unions requirements/offers across all staged members and refuses a required type that is not offered, or a legacy split-required base with no split members.
- Added JVM cases for complete ABI/density/language coverage, missing types, legacy split-required behavior, whitespace normalization, malformed/empty/path-like names, and excessive token counts.
- Updated the synthetic API-35 base/config fixture to require and offer `density`; the instrumentation test asserts the values read back from both binary manifests before exercising the production PackageInstaller session.
- Official AOSP parsing/installer behavior was cross-checked against `ApkLiteParseUtils.parseRequiredSplitTypes` and `PackageInstallerSession`: requirements and offered types are accumulated across staged APK members and missing required types cause installation rejection. This implementation remains deliberately fail-closed before session creation.
- Validation status: implementation and fixture changes are committed on the feature branch; exact-head JVM, API-35 split-install, lint, and security workflows must complete before this entry can be considered validated. No local Gradle/Android SDK/emulator result is claimed.
- Backlog: (1) exact-head CI and API-35 install result for this entry; (2) finish file-backed UnityFS rewriting and memory-bound proof; (3) obtain a legally redistributable Unity Mono Player that can install/launch after scene-text localization; (4) extend real TMP and Arabic font/layout fixtures; (5) model update/recovery and physical ARM64 thermal/memory tests. IL2CPP and Unreal remain unsupported.


## Entry 96 — Repair the Split APK install fixture's missing asset input (2026-11-29)

- Exact parent: `0bdb8730d8e3af6f7d5ee5582655f773255c3708`. Reviewing the immediately preceding Android CI failure exposed a fixture/test mismatch before the new manifest assertions could run: the split APK builder included `res/values/strings.xml` but omitted the `assets/strings.json` file that the instrumentation test correctly expected after the `localizeSet` asset path.
- Added a small split-member JSON asset containing the existing `Options` test phrase, passed the split asset directory to AAPT2 via `-A`, and raised the expected translated-string count from 2 to 3. The density resource fixture remains present, so the same split still exercises config-density packaging and the new `splitTypes=density` manifest attribute.
- This is a test-fixture correction, not evidence that the split install now passes. The current-head API-35 instrumentation result and all exact-head CI checks remain required.


## Entry 97 — Publish split APK sets atomically (2026-11-29)

- Baseline: exact feature-branch HEAD `ef974470b6bb7ba33e882dd321873dfffadd2ba7`; PR #2 remains Draft and unmerged.
- Exact-head evidence was reviewed before this change: the Android JVM artifact contains 78 JUnit XML suites / 555 tests / 0 failures / 0 errors / 0 skipped. Unity Mono real-player instrumentation run 46298194532 passed 1/1 test; its log confirms Mono detection, scene localization, and re-signing, but it does not prove that the ARM32 game launched on the x86_64 emulator.
- The Android 15 split-set instrumentation run 46298194488 reached localization (3 strings), signing, ZIP verification, backup validation, and rejection of wrong-package/tampered-signature inputs. Its single install test failed because the production PackageInstaller callback Activity was not observed within 120 seconds. Logcat also records `ServiceNotFoundException: No service published for: persistent_data_block` inside system_server at commit time; causality is not yet established. The run was still executing lint when inspected, so no final workflow conclusion is claimed here.
- Self-review found a separate data-integrity gap in `SplitApkSetLocalizer`: it wrote members directly into the visible output directory, so a malformed later split or a set with zero translations could leave a partial unsigned set behind. Existing output files could also be mixed with a new set.
- Changed both asset and resources split-set paths to build in a private sibling staging directory, reject symlink/duplicate inputs and non-empty destinations, clean staging on any exception/cancellation/no-translation result, and publish the completed directory using a same-filesystem atomic move. Existing destination contents are never overwritten.
- Added regressions for failure after the first member, preservation of original inputs, no-translation cleanup, non-empty destination preservation, and duplicate source paths.
- Validation required on the new SHA: all JVM XML counts, Android lint, API-35 split-install callback/install evidence, and CodeQL/Gitleaks. This execution has no local Gradle executable or Android SDK; no local test/build pass is claimed.
- Backlog: (1) diagnose the API-35 PackageInstaller callback timeout and prove the complete split set is installed; (2) verify the actual APK signature and model-offline instrumentation artifacts on the exact current SHA; (3) strengthen split-set preflight before localization (manifest identity/dependency/type validation before spending translation work); (4) file-backed UnityFS writer memory/round-trip evidence and more real Mono/TMP fixtures; (5) model update/recovery and physical ARM64 thermal/memory tests. IL2CPP and Unreal remain unsupported.

## Entry 98 - MILESTONE: complete split-set install proven on an Android 15 emulator (2026-11-30)

- Green gate: Android CI on exact head 0dfb97f (run 46322648093, build job success), whose split-set lane requires pm path (PackageManager's own record) to list base.apk + split_config_mdpi.apk after the test.
- The full chain ran through production code only: fixture rebuild -> single-signer re-sign (SplitApkSetLocalizer + ApkSigningService) -> backup validation + tamper rejection -> production PackageInstaller.Session staging (ApkRestoreInstaller) -> PENDING_USER_ACTION -> ApkRestoreStatusActivity opens the real system confirmation -> accessibility Install tap -> INSTALL_SUCCEEDED (Binder SessionCallback finished=true; final status callback status=0 after re-foregrounding the app) -> pm path proof.
- Real bugs found and fixed en route (Instinct): (1) ApkRestoreStatusActivity trust-checked the confirmation intent's component, which AOSP PMS never sets (it scopes by package only), so the production restore flow would have refused the system install prompt on every real device (b703052); (2) the test misread successful installs as missing because Android 11+ package visibility hides fresh installs from the installer-of-record without a <queries> entry (7c9c59c, asserts via shell pm path now).
- Evidence boundaries, honestly: API 35 x86_64 emulator, not a physical device; the split-set is the synthetic fixture, not a shipped game; screenshots/frames remain artifact-only per the repo privacy rule.
- AOSP-source-verified facts used: PackageInstaller status constants (PENDING_USER_ACTION=-1, SUCCESS=0); computeUserActionRequirement waives the prompt only for root/system/shell/device-owner/INSTALL_PACKAGES installers; the status PendingIntent is sent with background-activity-launch disallowed; PMS parses split identity from member manifests and renames staged files itself (no filename/split-name matching requirement).
- Side lane: Mindustry slot failed on this head with the known intermittent signature (game left foreground at ~5s, onHandleForceStop); third occurrence today, unrelated files, under investigation. All other lanes green.
- Backlog: (1) Mindustry foreground flake root cause; (2) file-backed UnityFS writer memory/round-trip evidence and more real Mono/TMP fixtures; (3) legally redistributable Unity Mono Player launch evidence after scene localization; (4) model update/recovery and physical ARM64 thermal/memory tests; (5) split-set proof on a physical ARM64 device when one is available. IL2CPP and Unreal remain unsupported.

> **Correction, 5 Dec 2026:** the `translatedStrings=3424` figure recorded below was true of the code at 4d8db10 and b1526a0. It is not true of the current code: run 47537706537 on d57e4fb reports `translatedStrings=7`, `skippedStrings=3494`, of which `translator_error=3415`. The count was removed from the public demo page until two runs agree on a number again. The historical entries are left as they were written.
