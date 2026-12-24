# Getting to iPhone

`engine` and everything in `shared/src/commonMain` already compile for `iosArm64` and `iosSimulatorArm64`. That covers the interface, state, selection, layout, cutting and the still renderer. What is missing is an `iosMain` that implements the interfaces in `platform/Platform.kt`, and a small Xcode project. It needs a Mac.

| Interface | Android uses | iPhone equivalent |
|---|---|---|
| `PlatformUi.rememberPicker` | Photo Picker | `PHPickerViewController` |
| `PlatformUi.Video` | ExoPlayer | `AVPlayerLayer` with `AVPlayerLooper` |
| `MediaLibrary.frame` | `ImageDecoder`, `MediaMetadataRetriever` | `CGImageSourceCreateThumbnailAtIndex`, `AVAssetImageGenerator` |
| `MediaLibrary.inspect` | ML Kit faces and labels | Vision: `VNDetectFaceRectanglesRequest`, `VNClassifyImageRequest` |
| `VideoExporter` | Media3 Transformer | `AVMutableComposition` with a custom `AVVideoCompositing` (Core Image or Metal) |
| `Outbox` | MediaStore, share sheet | `PHPhotoLibrary`, `UIActivityViewController` |
| `LanguageModel` (on device) | Gemini Nano | Foundation Models framework |
| `SettingsStore` | Preferences and Keystore | `UserDefaults` and Keychain |

Notes for that work:

- For video collages, `Show.frame(t)` gives every tile's place and crop; the same custom compositor can draw them.
- `Motion` in `engine` defines every camera move and fade as a function of time. The iPhone compositor should call it per frame, as `Media3Exporter` does, so both platforms cut identically.
- Vision's label names differ from ML Kit's. Extend the label lists in `Subjects`.
- `PixelAnalysis` runs unchanged on an ARGB buffer.
- The video exporter is the largest piece by far; the rest are thin wrappers.
