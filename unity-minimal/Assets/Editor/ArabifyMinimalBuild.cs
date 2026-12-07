using System.IO;
using UnityEditor;
using UnityEditor.Build;
using UnityEditor.Build.Reporting;
using UnityEditor.SceneManagement;
using UnityEngine;
using UnityEngine.UI;

/// <summary>
/// Builds a minimal Unity player we control: six English UI strings serialised into the scene (which is where
/// ARABIFY reads them), an Arabic-capable font in Resources, Mono scripting and x86_64 + arm64 ABIs so the
/// APK runs on the CI emulator instead of being refused as 32-bit ARM. The scene is generated here rather than
/// committed, so there is no hand-written scene YAML to drift.
/// </summary>
public static class ArabifyMinimalBuild
{
    private static readonly string[] Strings =
    {
        "Play", "Options", "Quit", "Level 1", "Score", "Continue",
    };

    [MenuItem("Arabify/Build minimal Mono player")]
    public static void Build()
    {
        PlayerSettings.companyName = "Omega";
        PlayerSettings.productName = "Arabify Minimal";
        PlayerSettings.SetApplicationIdentifier(BuildTargetGroup.Android, "com.omega.arabifyminimal");
        PlayerSettings.SetScriptingBackend(BuildTargetGroup.Android, ScriptingImplementation.Mono2x);
        PlayerSettings.Android.targetArchitectures = AndroidArchitecture.X86_64 | AndroidArchitecture.ARM64;
        PlayerSettings.Android.minSdkVersion = AndroidSdkVersions.AndroidApiLevel26;

        var scene = EditorSceneManager.NewScene(NewSceneSetup.EmptyScene, NewSceneMode.Single);

        var cameraObject = new GameObject("Main Camera", typeof(Camera));
        cameraObject.tag = "MainCamera";
        var camera = cameraObject.GetComponent<Camera>();
        camera.clearFlags = CameraClearFlags.SolidColor;
        camera.backgroundColor = new Color(0.1f, 0.1f, 0.15f, 1f);

        var canvasObject = new GameObject("Canvas", typeof(Canvas), typeof(CanvasScaler), typeof(GraphicRaycaster));
        canvasObject.GetComponent<Canvas>().renderMode = RenderMode.ScreenSpaceOverlay;
        var scaler = canvasObject.GetComponent<CanvasScaler>();
        scaler.uiScaleMode = CanvasScaler.ScaleMode.ScaleWithScreenSize;
        scaler.referenceResolution = new Vector2(1080f, 1920f);

        var font = Resources.Load<Font>("arabic-font");

        for (var i = 0; i < Strings.Length; i++)
        {
            var row = new GameObject("Label" + i, typeof(RectTransform), typeof(Text));
            row.transform.SetParent(canvasObject.transform, false);
            var rect = row.GetComponent<RectTransform>();
            rect.anchorMin = new Vector2(0.5f, 1f);
            rect.anchorMax = new Vector2(0.5f, 1f);
            rect.pivot = new Vector2(0.5f, 1f);
            rect.anchoredPosition = new Vector2(0f, -120f - i * 110f);
            rect.sizeDelta = new Vector2(900f, 90f);
            var text = row.GetComponent<Text>();
            text.text = Strings[i];
            text.fontSize = 56;
            text.alignment = TextAnchor.MiddleCenter;
            text.color = Color.white;
            text.horizontalOverflow = HorizontalWrapMode.Overflow;
            text.verticalOverflow = VerticalWrapMode.Overflow;
            if (font != null)
            {
                text.font = font;
            }
        }

        var scenePath = "Assets/Scenes/ArabifyMinimal.unity";
        Directory.CreateDirectory("Assets/Scenes");
        EditorSceneManager.SaveScene(scene, scenePath);
        EditorBuildSettings.scenes = new[] { new EditorBuildSettingsScene(scenePath, true) };

        Directory.CreateDirectory("build");
        var report = BuildPipeline.BuildPlayer(new BuildPlayerOptions
        {
            scenes = new[] { scenePath },
            locationPathName = "build/unity-minimal.apk",
            target = BuildTarget.Android,
            options = BuildOptions.None,
        });

        if (report.summary.result != BuildResult.Succeeded)
        {
            throw new BuildFailedException("Unity player build failed: " + report.summary.result);
        }

        Debug.Log("ARABIFY-MINIMAL-APK " + report.summary.totalSize + " bytes, result " + report.summary.result);
    }
}
