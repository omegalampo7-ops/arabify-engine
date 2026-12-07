# IL2CPP global-metadata.dat string literals - research and design notes

Status: research only. No writer exists and no translation of metadata
literals is claimed anywhere in the app. This document records what the
real Unity 6 file actually looks like, why naive translation is unsafe,
and the staged path if this is ever attempted.

All findings below are empirical, from the real NeonDrop v1.0.0 APK
(MIT, Unity 6000.4.2f1, IL2CPP), file
`assets/bin/Data/Managed/Metadata/global-metadata.dat`, 8,637,956 bytes,
magic 0xFAB11BAF, **metadata version 39**.

## 1. v39 layout differs from the verified v24-31 geometry

The existing read-only inspector (`Il2CppGlobalMetadata`) was verified on
a metadata v31 file (Daggerfall Unity, Unity 2022-era), where the string
literal table is 8-byte `(length, dataIndex)` entries immediately followed
by the literal data blob. On the real v39 file:

- Header pair 0: `offset=380, count=41688`. This is the string literal
  table, but entries are **4-byte blob-relative offsets**, not 8-byte
  (length, index) pairs: 41688 bytes / 4 = **10422 literals**.
- Header pair 1: `offset=10422, count=42068`. The count field carries the
  literal data **blob start** (file offset 42068); the offset field
  coincidentally equals the literal count (10422). The blob runs from
  42068 to 376944 (the next section's start), 334,876 bytes.
- Literals are **raw concatenated bytes with no terminators, no
  separator, and no per-literal prefix byte**. Literal *i* spans exactly
  `[offsets[i], offsets[i+1])` inside the blob; the final literal spans
  `[offsets[last], blob end)`. Verified byte-exact on known strings:
  `BEST : ` occupies its 7-byte span precisely and
  `http://schemas.microsoft.com/clr/ns/` its 36-byte span. The final
  literal on this file is 3 NUL bytes. (An earlier reading of this
  document described a 0x0A lead-in byte and a one-byte offset shift;
  that was an artifact of the scratch reader, resolved in Slice B.)
- Literal content is arbitrary bytes: empty strings, binary blobs
  (e.g. `00 00 01 09`), standalone Unicode (U+FFF7), and plain ASCII.

The current inspector therefore **refuses v39** with "string literal
table is misaligned" (10422-byte gap is not divisible by 8). The refusal
is honest and safe, but it means the IL2CPP inventory cannot even count
literals on Unity 6 games - exactly the games the IL2CPP scene-text
pipeline now supports.

## 2. Why naive literal translation would corrupt games

The literal table is the backing store for EVERY string constant in the
game's compiled C# code, not just UI text. On this real file, 7971 of
10422 literals (76.5%) pass the app's current conservative English-UI
heuristic - the heuristic is useless as a translation selector (Slice B
quantifies the passes: ~36% are bare identifiers, ~11% carry `{0}`/`%`
format tokens, the rest are mostly engine error/log text). Observed
content classes:

- UI strings the player sees: `BEST : ` (also present as a scene
  MonoBehaviour default - scene text and literals OVERLAP), Unity's own
  input/graphics debug labels.
- Error and log strings: `Bad indices/count argument (managedBufferStartIndex:{0} ...)`,
  `Modifying global state from this command buffer is not allowed. ...`,
  `Failed to create texture because of invalid parameters.`
- Type/member identifiers and namespaces (`mscorlib`, `UnityEngine`),
  shader keywords (`BEVEL_ON`, `BLIT_DECODE_HDR`), file and bundle paths,
  JSON fragments, ASN.1 OIDs, GUIDs, format strings with `{0}`
  placeholders, framework invariant strings (`DateTime.MinValue.Ticks...`).

Translating identifier-like or key-like literals (tags such as `Player`,
JSON keys, resource paths, shader keywords, reflection names) breaks game
logic at runtime. Translating error/log strings is harmless to gameplay
but pointless. Only a small, hard-to-isolate subset is player-visible UI.

Known-safe anchor: `Game Over` and `Neon Drop` do NOT appear in literals
(they exist only as scene MonoBehaviour defaults), while `BEST : ` appears
in BOTH - literals that exactly match a scene-resolved UI string are
strong UI candidates, but even exact matches can alias a logic key
elsewhere. This is an open question, not a selection rule.

## 3. Write-path feasibility (if selection is ever solved)

- References to literals from the compiled binary (`libil2cpp.so`,
  metadata usage tables) are by **literal table index**, so table order
  must be preserved, but blob offsets may be rewritten freely.
- Arabic replacements are longer than English originals, so the blob must
  be rebuilt: concatenate new spans, rewrite all 10422 offset entries,
  then shift **every later section** (30+ sections; the blob ends at
  376,944 of an 8.6 MB file) and patch every header offset pair. Same
  rebuild-the-world shape as `UnityMonoBehaviourSceneTextWriter`, but at
  whole-file scale, plus re-verifying every section's alignment
  constraints (several sections are 4/8-byte aligned).
- The file sits uncompressed at a fixed APK path, so APK-level repacking
  is the same tail the scene stage already runs.
- Nothing here is blocked on parsing; it is blocked on SELECTION SAFETY
  (section 2) and on validation across more v39 games (one file is a
  sample of one).

## 4. Staged plan

- **Slice A (near-term, honest):** teach `Il2CppGlobalMetadata.inspect`
  the v39 geometry as a second verified layout: pair 0 byte size divisible
  by 4, entries monotonically non-decreasing starting at 0, blob end
  derived as the smallest header pair offset field beyond the final
  literal's start, blob in-bounds. Count literals and run the existing
  English heuristic for the inventory line only, labeled as an upper
  bound. No translation claim; the IL2CPP refusal/scope wording stays
  as-is. This fixes the real bug that Unity 6 games currently fail the
  inventory entirely. (DONE 2026-11-30, span semantics corrected
  2026-12-01 in Slice B.)
- **Slice B (research):** selection safety. DONE 2026-12-01, results in
  section 6: category distributions measured on both real games, the
  shared-framework population quantified (9307 identical literals), span
  semantics resolved byte-exact, and the strategic finding that
  literal-table translation is low-value for scene-text games. One
  thread stays open: detecting code-driven-UI games.
- **Slice C (far):** writer + full-file rebuild with section re-offsetting
  and integrity verification, gated on Slice B producing a selection rule
  we would ship to Omega's users. Until then, metadata literals are
  inventory-only and IL2CPP UI translation remains scene-text + fonts.

## 5. Open questions

- ~~Exact per-literal span semantics in v39~~ RESOLVED (Slice B,
  2026-12-01): no lead-in byte; literal *i* spans `[offsets[i],
  offsets[i+1])`; the final literal runs to the next section's start,
  derived as the smallest header pair offset field beyond the final
  literal's start. The inspector now reads all 10422 literals
  byte-exact.
- Do v39 files from other Unity 6 minor versions share this geometry?
  (Sample of one so far; Daggerfall v31 used 8-byte entries, so geometry
  MUST be validated per file, never assumed from the version field.)
- Is the pair-1 (count=10422, offset=42068) reading a stable convention
  or a coincidence of this file? Cross-check against a second v39 game.
- Can scene-resolved UI strings serve as a safe literal allowlist
  (Slice B) without aliasing logic keys? Partially answered below: the
  intersection is real but tiny, which caps the value of a writer.

## 6. Slice B results (2026-12-01): what the literals actually are

Classification pass over BOTH real games in the CI lane (NeonDrop,
metadata v39, 10422 literals; Flappy Bappy, metadata v31 classic, 9808
literals), plus a byte-level cross-game diff:

- **~89% of the table is game-independent.** 9307 literals are
  byte-identical between the two games: the shared Unity engine + .NET
  framework population (Unity 6000.4.2f1 compiles the same framework
  strings into every game). Game-unique literals: 1115 (NeonDrop), 501
  (Flappy Bappy).
- Category distribution (corrected spans; both games within 1pp):
  identifiers ~40%, plain phrases ~15%, punctuated phrases ~14%,
  `{0}`/`%` format strings ~9%, other ~8%, paths ~3.5%, no-letter
  strings ~3.5%, dotted names ~2.5%, non-ASCII/non-printable ~3.5%,
  URLs/filenames/hex < 0.5% combined.
- The current English-UI heuristic passes ~76% of all literals on both
  games. Of the passes, ~36% are bare identifiers (the length clause
  admits any identifier of 8+ chars) and ~11% carry format tokens. It is
  an upper bound only, as the inventory wording already says.
- **The game-unique phrase residue is engine text, not gameplay UI.**
  Samples from NeonDrop-unique and Flappy-Bappy-unique phrases:
  render-pipeline pass names (`Blur SSAO Horizontal (High)`, `Draw 2D
  Shadows (B)`), internal diagnostics (`NativeRenderPass
  SetNativeRenderPassAttachmentList`, `Update Runtime Bindings`), and
  framework error strings. Actual gameplay UI (`Game Over`, `Play
  Again`, `Neon Drop`) does NOT appear in either table; those strings
  live as scene MonoBehaviour defaults. Only `BEST : ` appears in both
  worlds (one literal of 10422).

Selection-safety conclusions for a future writer:

1. Format-token literals must carry their `{0}` / `%s` tokens through
   byte-exact or compiled format calls throw at runtime.
2. Identifier/path/dotted-name/URL/hex categories must never be touched:
   they back reflection, resource lookup, and serialization keys.
3. The translatable-by-category residue (~15% plain + ~14% punctuated
   phrases, minus engine debug text) is dominated by strings the player
   never sees (error dialogs, logs, editor leftovers), so translating
   them buys little and still risks aliasing a logic key.
4. The only clearly-safe, clearly-visible selection is the intersection
   with scene-resolved UI strings, and on both real games that
   intersection is near-empty because these games keep UI text in
   scenes, which the scene-text stage already translates.

Strategic reading: for scene-text games (both real samples), a metadata
literal writer is high-risk and low-value; its real value would be games
that set UI text from code via `ldstr`, which neither sample does.
Slice C stays gated, and the backlog should treat the scene/font stages
(not literals) as the user-visible IL2CPP surface. A detection heuristic
for code-driven UI games (e.g. literal phrases that exactly match no
scene text but match UI-word patterns and appear in no identifier
context) is the only Slice B thread still open.
