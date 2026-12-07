#!/usr/bin/env bash
# Publishes CI emulator screenshots of allow-listed open-source games to the ci-screenshots branch.
# Off unless .github/screenshot-publish.txt says "publish: true". Never runs for any other game.
set -euo pipefail
GAME="${1:?game id}"
SRC_DIR="${2:?directory holding PNG frames}"
SWITCH=".github/screenshot-publish.txt"
case "$GAME" in unciv|mindustry|pixelwheels|minesweeper) ;; *) echo "::notice::screenshot publishing: $GAME is not on the open-source allow-list"; exit 0 ;; esac
if ! grep -Eq '^publish:[[:space:]]*true[[:space:]]*$' "$SWITCH" 2>/dev/null; then
  echo "::notice::screenshot publishing is off ($SWITCH); frames stay in the workflow artifact only"
  exit 0
fi
shopt -s nullglob
FRAMES=("$SRC_DIR"/*.png)
# The run's report travels with the frames: a failed run's numbers have to be readable too, and reading them must
# not need a token.
TEXTS=("$SRC_DIR"/arabify-report.txt)
if [[ ${#FRAMES[@]} -eq 0 ]]; then echo "::notice::no PNG frames in $SRC_DIR"; exit 0; fi
WORK="$(mktemp -d)"
URL="https://x-access-token:${GITHUB_TOKEN:?}@github.com/${GITHUB_REPOSITORY:?}.git"
if git ls-remote --exit-code --heads "$URL" ci-screenshots >/dev/null 2>&1; then
  git clone --quiet --depth 1 --branch ci-screenshots "$URL" "$WORK/repo"
else
  git init --quiet "$WORK/repo"
  git -C "$WORK/repo" checkout --quiet --orphan ci-screenshots
fi
DEST="$WORK/repo/$GAME/${GITHUB_SHA:0:7}"
mkdir -p "$DEST"
cp "${FRAMES[@]}" "$DEST/"
for text in "${TEXTS[@]}"; do [[ -s "$text" ]] && cp "$text" "$DEST/"; done
git -C "$WORK/repo" add "$GAME"
if ! git -C "$WORK/repo" -c user.name="Instinct Agent" -c user.email="instinct-agent@users.noreply.github.com" commit --quiet -m "ci(screenshots): $GAME frames for ${GITHUB_SHA:0:7}"; then
  echo "::notice::nothing new to publish"
  exit 0
fi
pushed=0
for attempt in 1 2 3 4; do
  if git -C "$WORK/repo" push --quiet "$URL" HEAD:refs/heads/ci-screenshots 2>/dev/null; then pushed=1; break; fi
  # Several jobs may publish at once: fetch, rebase onto the other job's commit, retry.
  git -C "$WORK/repo" fetch --quiet "$URL" ci-screenshots 2>/dev/null && git -C "$WORK/repo" -c user.name="Instinct Agent" -c user.email="instinct-agent@users.noreply.github.com" rebase --quiet FETCH_HEAD 2>/dev/null || true
  sleep $((attempt * 3))
done
if [[ "$pushed" -ne 1 ]]; then echo "::warning::screenshot publishing: push to ci-screenshots failed after 4 attempts (CI result unaffected)"; exit 0; fi
echo "::notice::SCREENSHOTS-PUBLISHED branch ci-screenshots path $GAME/${GITHUB_SHA:0:7}"
