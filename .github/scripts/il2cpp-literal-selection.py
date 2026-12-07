#!/usr/bin/env python3
"""Two-tier IL2CPP literal selection.

Tier AUTO   : strings the shape rule classifies as certainly player-visible.
              Only these may ever be written.
Tier REVIEW : everything else. Never written. Printed in full so a hold is
              never silent.

The write path takes an AutoWrite object and nothing else. AutoWrite can only
be produced by classify(), and the writer re-derives the verdict from the raw
string before it writes, so a caller cannot hand it an unclassified string.

Usage: il2cpp-literal-selection.py APK [APK ...] [--corpus APK ...] [--json OUT]
Exit codes: 0 report produced, 2 a build could not be read (nothing written).
"""
import argparse, json, re, struct, sys, zipfile
from dataclasses import dataclass, field

AUTO = "auto"
REVIEW = "review"

# ---------------------------------------------------------------- metadata

class MetadataRefused(Exception):
    pass


def read_metadata(apk):
    z = zipfile.ZipFile(apk)
    names = z.namelist()
    if not any(n.endswith("libil2cpp.so") for n in names):
        raise MetadataRefused("not IL2CPP (no libil2cpp.so): Unity Mono builds have no literal table")
    md = [n for n in names if n.endswith("global-metadata.dat")]
    if not md:
        raise MetadataRefused("IL2CPP but no global-metadata.dat")
    return z.read(md[0])


def _v39(b):
    sanity, ver = struct.unpack_from("<II", b, 0)
    if sanity != 0xFAB11BAF:
        raise MetadataRefused("bad sanity 0x%08X" % sanity)
    tab_off, tab_size = struct.unpack_from("<II", b, 8)
    count, blob_off = struct.unpack_from("<II", b, 16)
    blob_size, count_minus_one = struct.unpack_from("<II", b, 24)
    if tab_off + tab_size != blob_off:
        raise MetadataRefused("v39 table does not abut blob")
    if tab_size // 4 != count:
        raise MetadataRefused("v39 table size is not 4-byte entries")
    if count_minus_one != count - 1:
        raise MetadataRefused("v39 count-1 mismatch")
    if count == 0:
        raise MetadataRefused("v39 empty table")
    offs = struct.unpack_from("<%dI" % count, b, tab_off)
    if offs[0] != 0 or any(offs[i] > offs[i + 1] for i in range(count - 1)):
        raise MetadataRefused("v39 offsets not monotonic from 0")
    end = blob_off + blob_size
    if end > len(b):
        raise MetadataRefused("v39 blob past end of file")
    return [b[blob_off + offs[i]:(blob_off + offs[i + 1] if i + 1 < count else end)] for i in range(count)], ver


def _v31(b):
    sanity, ver = struct.unpack_from("<II", b, 0)
    if sanity != 0xFAB11BAF:
        raise MetadataRefused("bad sanity 0x%08X" % sanity)
    tab_off, tab_size = struct.unpack_from("<II", b, 8)
    blob_off, blob_size = struct.unpack_from("<II", b, 16)
    if tab_off + tab_size != blob_off:
        raise MetadataRefused("v31 table does not abut blob")
    if tab_size % 8:
        raise MetadataRefused("v31 table size is not 8-byte entries")
    count = tab_size // 8
    if count == 0:
        raise MetadataRefused("v31 empty table")
    ent = struct.unpack_from("<%dI" % (count * 2), b, tab_off)
    out = []
    for i in range(count):
        ln, di = ent[2 * i], ent[2 * i + 1]
        if blob_off + di + ln > len(b):
            raise MetadataRefused("v31 literal %d out of bounds" % i)
        out.append(b[blob_off + di:blob_off + di + ln])
    return out, ver


def read_literals(apk):
    b = read_metadata(apk)
    _, ver = struct.unpack_from("<II", b, 0)
    reader = {39: _v39, 31: _v31}.get(ver)
    if reader is None:
        raise MetadataRefused("metadata v%d has no verified reader" % ver)
    lits, ver = reader(b)
    return lits, ver


# ---------------------------------------------------------------- selection

FMT = re.compile(rb"\{[0-9]+\}|%[sd]|%[0-9]+\$[sd]|<[A-Za-z/][^>]{0,20}>")
IDENT = re.compile(rb"^[A-Za-z_][A-Za-z0-9_.]*$")
GUID = re.compile(rb"^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
ENGINE_START = re.compile(
    r"^(Cannot|Could not|Must|Invalid|Missing|Failed|Unable|Attempted|Expected|Unsupported|Unknown|"
    r"Index|Indices|Type|Types|Clip|Clips|Animation|Timeline|Cinemachine|Postprocessing|SMAA|Setup|"
    r"The |Nested|Supplied|Segments|Sides)", re.I)
ENGINE_ANY = re.compile(
    r"(reference is missing|is not permitted|only supports|of Type|to a track|different timeline|"
    r"default clip|greater than 0|derive from|parent to|deprecated|has been|must be|cannot be|"
    r"is not a|should never)", re.I)

# The only rule allowed to authorise a write. Its measured precision on the
# labelled sample is 1.00 (12 of 12) and recall 0.48; see the findings doc.
AUTO_RULES = {"shape_certain"}

# Shipping default. The automatic tier is measured unsafe as a gate (pooled
# precision 27/37 across three builds, per-build 1.00/1.00/0.00), so it is off
# unless a caller opts in explicitly. Review-only is the mode we ship.
AUTO_WRITE_ENABLED = False


def _category(s):
    if not s:
        return "empty"
    try:
        t = s.decode("ascii")
    except UnicodeDecodeError:
        return "non_ascii"
    if any(not (32 <= ord(c) < 127 or c in "\t\n") for c in t):
        return "control"
    if FMT.search(s):
        return "format_token"
    if b"://" in s or t.startswith("http"):
        return "url"
    if GUID.match(s):
        return "guid"
    if b"/" in s or b"\\" in s:
        return "path"
    if IDENT.match(s):
        return "identifier"
    if re.match(r"^[0-9a-fA-FxX ]{6,}$", t):
        return "hex"
    if re.match(r"^[A-Za-z0-9_.\-]+$", t):
        return "dotted_name"
    if " " not in t.strip():
        return "no_space_punct"
    return "phrase"


def shape_certain(s):
    """The write-authorising predicate. Re-derived inside write_auto()."""
    core = re.sub(r"[^A-Za-z]", "", s)
    return bool(core) and core.isupper() or s.rstrip().endswith("!") or bool(re.search(r"\d", s))


@dataclass(frozen=True)
class AutoWrite:
    text: str
    rule: str


@dataclass(frozen=True)
class ReviewHold:
    text: str
    reason: str


def classify(raw):
    """Return exactly one of AutoWrite / ReviewHold for one literal."""
    cat = _category(raw)
    if cat != "phrase":
        return ReviewHold(raw.decode("ascii", "backslashreplace"), "category:%s" % cat)
    t = raw.decode("ascii").strip()
    if len(t) < 3 or len(t) > 80:
        return ReviewHold(t, "length")
    if not re.search(r"[A-Za-z]{3}", t):
        return ReviewHold(t, "no_words")
    if re.search(r"[{}<>\[\]=$#@~^|`]", t):
        return ReviewHold(t, "code_chars")
    if t.count(".") > 1 or t.endswith("."):
        return ReviewHold(t, "sentence_fragment")
    if t.endswith((":", "(", ",")) or t.startswith((".", "%", "**", '"')):
        return ReviewHold(t, "dangling")
    if ENGINE_START.match(t) or ENGINE_ANY.search(t):
        return ReviewHold(t, "engine_diagnostic")
    if re.search(r"\b(?:null|true|false|exception|assert|debug)\b", t, re.I):
        return ReviewHold(t, "engine_diagnostic")
    if shape_certain(t):
        return AutoWrite(t, "shape_certain")
    return ReviewHold(t, "shape_not_certain")


class UnclassifiedWrite(AssertionError):
    pass


def write_auto(entry, sink):
    """The only write path. Refuses anything the rule did not classify."""
    if not isinstance(entry, AutoWrite):
        raise UnclassifiedWrite("refusing to write %r: not an AutoWrite" % (entry,))
    if entry.rule not in AUTO_RULES:
        raise UnclassifiedWrite("refusing to write %r: rule %r is not write-authorising" % (entry.text, entry.rule))
    if classify(entry.text.encode("ascii")) != entry:
        raise UnclassifiedWrite("refusing to write %r: verdict does not re-derive" % (entry.text,))
    if not shape_certain(entry.text):
        raise UnclassifiedWrite("refusing to write %r: predicate false at write time" % (entry.text,))
    sink.append(entry.text)


def select(apk, corpus=(), allow_auto=AUTO_WRITE_ENABLED):
    lits, ver = read_literals(apk)
    uniq = []
    seen = set()
    for s in lits:
        if s not in seen:
            seen.add(s)
            uniq.append(s)
    shared = 0
    if corpus:
        shared = sum(1 for s in uniq if s in corpus)
        uniq = [s for s in uniq if s not in corpus]
    written, held = [], []
    for raw in uniq:
        v = classify(raw)
        if isinstance(v, AutoWrite):
            if allow_auto:
                write_auto(v, written)
            else:
                held.append(ReviewHold(v.text, "auto_tier_disabled"))
        else:
            held.append(v)
    return dict(apk=apk, auto_tier=bool(allow_auto), metadata_version=ver, literals=len(lits), unique=len(seen),
                shared_with_corpus=shared, game_unique=len(uniq),
                written=written, held=held)


def _short_label(text):
    """Measured review shortlist filter: three words or fewer.

    On Squad Runner this cuts the printed review list from 397 to 199 lines and
    still carries 13 of the 13 hand-labelled UI strings that the shape rule
    missed (recall 1.00). It filters what is PRINTED, never what is counted:
    the held totals are always printed in full and --review-all prints the rest.
    """
    return len(re.findall(r"[A-Za-z']+", text)) <= 3


def report(res, out=sys.stdout, review_all=False):
    w = out.write
    w("== %s\n" % res["apk"])
    w("   metadata v%s | %d literals | %d unique | %d shared with corpus | %d game-unique\n"
      % (res["metadata_version"], res["literals"], res["unique"], res["shared_with_corpus"], res["game_unique"]))
    w("   auto tier: %s | AUTO-WRITE %d | HELD FOR REVIEW %d\n"
      % ("ENABLED" if res["auto_tier"] else "OFF (review-only, shipping default)",
         len(res["written"]), len(res["held"])))
    if res["written"]:
        w("   written (every one classified %s):\n" % ",".join(sorted(AUTO_RULES)))
        for t in res["written"]:
            w("     + %s\n" % t)
    if res["held"]:
        shown = res["held"] if review_all else [h for h in res["held"] if _short_label(h.text)]
        w("   held for review, never written (%d total; %d shown as short candidates%s):\n"
          % (len(res["held"]), len(shown), ", full list" if review_all else ", rest with --review-all"))
        for h in sorted(shown, key=lambda x: (x.reason, x.text)):
            w("     - [%s] %s\n" % (h.reason, h.text))
    if not res["held"]:
        w("   held for review: none (no silent holds: this line is printed even when empty)\n")


def main(argv):
    ap = argparse.ArgumentParser()
    ap.add_argument("apks", nargs="+")
    ap.add_argument("--corpus", nargs="*", default=[])
    ap.add_argument("--review-all", action="store_true",
                    help="print every held string, not only the short candidates (counts are always printed)")
    ap.add_argument("--allow-auto-write", action="store_true",
                    help="enable the automatic tier (measured unsafe as a gate; off by default)")
    ap.add_argument("--json")
    a = ap.parse_args(argv)
    corpus = set()
    for c in a.corpus:
        try:
            lits, _ = read_literals(c)
            corpus |= set(lits)
        except (MetadataRefused, OSError, zipfile.BadZipFile) as e:
            print("corpus build %s refused: %s" % (c, e), file=sys.stderr)
    results, rc = [], 0
    for apk in a.apks:
        try:
            res = select(apk, corpus, allow_auto=a.allow_auto_write)
        except (MetadataRefused, OSError, zipfile.BadZipFile) as e:
            print("REFUSED %s: %s" % (apk, e), file=sys.stderr)
            rc = 2
            continue
        results.append(res)
        report(res, review_all=a.review_all)
    if a.json:
        with open(a.json, "w", encoding="utf-8") as f:
            json.dump([{k: (v if k not in ("written",) else v) for k, v in r.items()} for r in results], f,
                      default=lambda o: o.__dict__, ensure_ascii=False, indent=1)
    return rc


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
