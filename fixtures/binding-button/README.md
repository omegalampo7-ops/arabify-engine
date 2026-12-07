# Fixture: a binding button (not a game)

This is a **fixture**, and it is never presented as a game. It exists to prove one thing on a device: an input binding
survives Arabicization as an English token and the control it belongs to still fires.

`[interact]` is the button's label in the string table. The activity swaps that token for an icon at runtime, exactly
as a game's UI layer does with a binding, and records what happened in a text view so a test can read the result off
the accessibility hierarchy.

It goes through the real pipeline: the same resource importer, the same `AndroidResourceLocalizer` rewrite, the same
packaging and signing steps a supported game goes through. A hand-built APK with a swapped label would prove the swap
contract and nothing about ARABIFY, so that is deliberately not what this is.
