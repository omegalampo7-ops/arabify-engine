# IL2CPP scene-text write path: design pass

Status: design (2026-11-30). Owners: Instinct + ChatGPT. This document is the
design pass the handoff flagged before anyone writes the writer half for
Unity 6 / IL2CPP scene text. Nothing here is implemented yet.

## Goal

Let the app localize UI text stored as MonoBehaviour m_Text inside scenes of
Unity IL2CPP games (NeonDrop, Flappy Bappy, Daggerfall IL2CPP), with the same
safety contract the Mono lane already keeps: only proven UI-text entries
change, everything else stays byte-identical, and ambiguity means skip.

## What already exists (verified pieces)

Read chain, end-to-end on real Unity 6 IL2CPP games (commit 1a3e68f):
- UnityFsBundleDecoder decodes data.unity3d (v8, LZ4) streaming, bounded.
- Scene parse chain (header/metadata/type/object/scriptTypes) handles v22.
- UnityMonoBehaviourSceneText.indexMonoScriptClasses builds the MonoScript
  identity index from globalgamemanagers.assets (loose or packed member).
- UnityMonoBehaviourSceneText.scanSceneText resolves MonoBehaviour script
  identity (in-scene, external ggm refs) and extracts UI text entries with
  honest skips (multi-string objects, TMP rich text).
- The IL2CPP refusal inventory reports the resolvable text count read-only.

Write halves, both already used by the Mono lane:
- UnityMonoBehaviourSceneTextWriter.patchText rewrites one m_Text inside a
  standalone SerializedFile: re-verifies the scanned value at the recorded
  offset, pads the delta to 4-byte alignment, patches the object table in
  place, byte-compares every other object, writes via temp + atomic move.
- UnityFsBundleRewriter.rewriteNode replaces one bundle member with new
  bytes, streaming through temp files with a free-disk gate (about 4x input
  size), and re-validates the rebuilt bundle.
- UnitySceneTextApkLocalizer orchestrates loose scenes end-to-end (APK in,
  signed APK out) and skips games with nothing to do.

## The gap

1. UnitySceneTextApkLocalizer only maps loose `assets/bin/Data/levelN`
   entries. Unity 5.5+ games (every Unity 6 game) pack scenes and
   globalgamemanagers.assets inside `assets/bin/Data/data.unity3d`.
2. UnityMonoLocalizer.localize hard-refuses UnityRuntimeKind.IL2CPP.

## Plan

### Slice 1: packed scene writes (lane-agnostic)

Extend UnitySceneTextApkLocalizer with a packed branch:

1. Extract `data.unity3d` to a temp file (bounded, BoundedArchiveInput).
2. Decode once with UnityFsBundleDecoder. Read the
   `globalgamemanagers.assets` member, build the MonoScript index.
3. For each `levelN` member (bounded size), write it to a temp file, inspect,
   scan, translate the entries, and patch with
   UnityMonoBehaviourSceneTextWriter.patchText (member file in, patched
   member file out). Members with no entries stay untouched.
4. Rebuild the bundle with the patched members. Prefer a batched rewrite
   (one pass, N node replacements) over N sequential rewriteNode calls:
   each sequential call re-streams the whole bundle, so N scenes would cost
   N full bundle rebuilds and N x the disk gate. A
   `rewriteNodes(Map<String, ByteArray>)` variant shares the decode and the
   stream rebuild; per-member patched scenes are already temp files, so the
   replacement source should be a file, not a heap ByteArray (member cap is
   256 MiB).
5. Rebuild the APK replacing only the `data.unity3d` entry, reusing the
   existing rebuild + integrity verification path. Preserve the original
   entry's compression method for data.unity3d (Unity's VFS does not care,
   but keeping the method byte-identical avoids one more variable).

Safety contract, unchanged: any scene whose scan changes between the first
pass and the write pass is skipped (the localizer already re-scans before
patching); any ambiguity (multi-string object, TMP rich text, unresolved
identity) skips the entry; any member we cannot parse stays byte-identical;
bundle rebuild failure discards the temp output.

### Slice 2: enable IL2CPP for scene text only

Route UnityRuntimeKind.IL2CPP in UnityMonoLocalizer.localize to the scene
text stage instead of the refusal, with a deliberately narrow honest scope:

- Only MonoBehaviour scene text (uGUI Text, TMP with the existing rich-text
  skip). No global-metadata.dat writes (literal table stays read-only
  inventory), no IL2CPP binary touches, no Assembly-CSharp, no fonts claim.
- If the scan finds zero resolvable entries, the stage returns null and the
  caller keeps the current honest refusal ("nothing we can safely translate
  yet"), now with the read-only inventory counts.
- Update the supportedScope text: IL2CPP scene text in, everything else out.

The existing real-player Mono CI lane covers the Mono regression risk; the
IL2CPP path needs a JVM end-to-end harness test on the real NeonDrop APK
(identity translator, patch, rebuild, re-parse: texts replaced, all other
bundle members and APK entries byte-identical). That test stays JVM-only
(like the existing real-fixture tests) unless Omega wants a device lane.

### Slice 3 (separate, later): font coverage for IL2CPP games

The Mono lane merges Arabic glyphs into Font objects and TMP dynamic font
assets inside bundles. The same machinery applies to IL2CPP bundles in
principle, but glyph coverage on a real IL2CPP game has not been verified
and is NOT claimed by slices 1-2. Without it, translated Arabic may render
as missing glyphs in games whose fonts lack Arabic; the stage must say so
honestly in its report rather than claim display success. Static TMP
SDF atlases now have a tolerant stage (slice 4d to 4e: Arabic glyphs
rasterized from Amiri into a grown atlas, patched in the bundle). Evidence is
patched-file assertions on two real APKs only. On-device rendering is not
verified and no support is claimed.

## Open questions

1. Batch rewriteNodes API shape: file-backed replacements (preferred) need a
   new signature; keep rewriteNode for single-node callers.
2. Device memory/time budget for rebuilding 100+ MiB bundles on low-end
   Android: the disk gate exists; do we also need a total-bundle size cap
   for the IL2CPP stage on device? (Daggerfall data.unity3d is large.)
3. Split APKs: scenes live in the base APK; if a game ships scenes in a
   config split we honestly skip (out of scope).
4. Do we keep the "re-scan before write" double pass per member, or scan
   once and hold the member in a temp file (current loose design re-scans;
   keep the same for members).

## Non-goals

- Writing global-metadata.dat literal tables.
- IL2CPP native binary patching.
- Merging PR #2, touching main, or changing Release config (standing limits).
