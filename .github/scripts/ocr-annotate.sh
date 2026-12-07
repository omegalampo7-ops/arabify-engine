#!/usr/bin/env bash
# Read the launched game's screen with OCR and print the best result as a public check-run annotation (text only).
# Samples FRAMES screenshots (the given one plus live adb captures every INTERVAL seconds), OCRs each, and reports
# the frame with the most Arabic letters, how many frames were sampled and every frame's count.
# Frames are never uploaded or embedded; the best one is kept next to FRAME for the workflow artifact.
# Usage: ocr-annotate.sh FRAME.png LABEL
frame="$1"; label="$2"
FRAMES="${OCR_FRAMES:-6}"; INTERVAL="${OCR_INTERVAL:-5}"
if ! command -v tesseract >/dev/null 2>&1; then
  sudo apt-get update -qq >/dev/null 2>&1
  sudo apt-get install -y -qq tesseract-ocr tesseract-ocr-ara >/dev/null 2>&1 || { echo "::warning::ON-SCREEN OCR ${label}: tesseract install failed"; exit 0; }
fi
base="${frame%.png}"
for i in $(seq 1 "$FRAMES"); do
  f="${base}.ocr-frame-${i}.png"
  if [[ "$i" -eq 1 && -s "$frame" ]]; then cp "$frame" "$f"; else
    sleep "$INTERVAL"
    adb exec-out screencap -p > "$f" 2>/dev/null || true
  fi
  [[ -s "$f" ]] && tesseract "$f" "${f%.png}" -l ara+eng >/dev/null 2>&1 || true
done
python3 - "$base" "$label" "$FRAMES" <<'PY'
import glob, re, shutil, sys
base, label, n = sys.argv[1], sys.argv[2], int(sys.argv[3])
rows = []
for i in range(1, n + 1):
    p = f"{base}.ocr-frame-{i}.txt"
    try: t = open(p, encoding="utf-8", errors="replace").read()
    except OSError: continue
    rows.append((len(re.findall("[\u0600-\u06FF]", t)), i, t))
if not rows:
    print(f"::warning::ON-SCREEN OCR {label}: no frame could be read"); sys.exit(0)
best = max(rows)
try: shutil.copy(f"{base}.ocr-frame-{best[1]}.png", f"{base}.best.png")
except OSError: pass
flat = re.sub(r"\s+", " ", best[2]).strip()[:500].replace("%", "%25")
counts = ",".join(str(r[0]) for r in rows)
print(f"::warning::ON-SCREEN OCR {label}: frames_sampled={len(rows)} per_frame_arabic_letters=[{counts}] best_frame={best[1]} arabic_letters_read={best[0]} text=[{flat}]")
PY
exit 0
