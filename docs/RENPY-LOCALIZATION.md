# Ren'Py localization

Ren'Py is a translation-artifact job, not an APK rebuild. The developer's own pipeline builds the
game; what this hands back is the contents of `game/tl/<language>/`, which they drop into their
project. Nothing here touches an APK, and nothing here needs the developer's build.

## The three steps

1. The developer generates the skeleton with Ren'Py itself:

   ```
   renpy.sh <project> translate arabic
   ```

   That writes `game/tl/arabic/*.rpy` with every translation unit Ren'Py will look for, keyed by
   Ren'Py's own hashes. This tool never invents those keys; an invented key is never looked up at
   runtime, so it would look translated and render in English.

2. Fill it:

   ```
   gradle :app:renpyFill -PrenpyArgs="<project> arabic translations.tsv"
   ```

3. The developer ships the project. The Arabic loads when the player selects the language, or when
   the game sets `config.language`.

## The translations file

One pair per line, `original<TAB>arabic`. `\n`, `\t` and `\\` are read as escapes, so a long string
with a line break stays on one line. Blank lines and lines starting with `#` are ignored. A line that
matches no unit in the project is reported as unused, because that is usually a stale entry.

Only the text inside the literals is rewritten. Comments, block headers, ordering, blank lines and
the UTF-8 BOM are byte-identical afterwards, so the diff of a filled file is only the translations.

## What the tool refuses to write

- an empty translation, or one with no Arabic in it;
- a translation that drops or invents a Ren'Py text tag (`{b}`, `{/b}`) or an interpolation
  (`[player_name]`), because those either break the markup or leave a hole where a value should be.

A refused unit keeps Ren'Py's own line and is reported. Nothing is guessed.

## The report

`game/tl/<language>/arabify-report.txt` has the three numbers (units, filled, left), then one row per
untranslated string as `file:line<TAB>reason<TAB>original`, then a glossary section if one was
supplied. Ren'Py ignores anything in the tl directory that is not a `.rpy`, so the report travels
with the language and is never loaded by the game.

## The glossary

`--glossary terms.tsv`, one `english<TAB>arabic` pair per line. The tool checks the units that are
already Arabic and reports where the agreed rendering is missing; it does not rewrite them, because
swapping a word inside a sentence can break the grammar around it. English terms match on word
boundaries and ignore case; Arabic terms match as a substring, because Arabic attaches prefixes and
suffixes to the word itself.

## The font and the direction

Every run writes `game/tl/<language>/zz_arabic_setup.rpy`: the four gui font settings and
`config.rtl = True`, pointing at `game/fonts/Arabic.ttf`.

By default the font is the developer's business. The tool does not copy a font into someone's project
without being asked, because that changes what their build contains and adds a licence obligation they
did not choose. If the font is not there, the report says which path it expected.

`--copy-font <ttf>` is the opt-in: it copies the font to `game/fonts/Arabic.ttf` and copies the
licence file sitting next to it into the project as well. That is not a side effect to be hidden: an
OFL font has to travel with its licence, so the licence ships or the font does not. A font with no
licence beside it is refused with that reason. The repository's own copy is
`renpy/fonts/Vazirmatn-RD-UI-Light.ttf` with `renpy/fonts/LICENSE-Vazirmatn.txt`.

## What this does not do

- It does not translate. It fills from a file you supply.
- It does not check translation quality.
- It does not touch the game's APK, and it does not work on a project already shipped as a compiled
  `.rpyc` bundle without its sources.

## Verified

Two real projects, end to end, on Ren'Py 8.6.2: The Question (497 units) and the SDK tutorial (1383
units, 21 files). Evidence in `docs/renpy-e2e2-proof.png`,
`docs/renpy-tutorial-menu-proof.png` and `docs/renpy-tutorial-dialogue-proof.png`.
