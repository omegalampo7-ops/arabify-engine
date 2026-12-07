# unity-minimal

A Unity player we build ourselves, so the launch-with-Arabic proof does not depend on someone else's ABI
choices. Six English UI strings are serialised into the scene, which is where ARABIFY reads them; the font in
`Assets/Resources` (Amiri, OFL, licence beside it) covers the Presentation Forms-B range the pipeline shapes
Arabic into. `Assets/Editor/ArabifyMinimalBuild.cs` generates the scene and builds a Mono x86_64 + arm64 APK.

**Status: scaffold only.** Nothing here has been built. Producing a player needs the Unity Editor, and the
Editor needs an activated licence; the workflow fails with that as its reason when the licence secret is
absent, rather than skipping quietly. The localization and launch-capture leg comes after the first successful
build, because there is nothing to localize until an APK exists.
