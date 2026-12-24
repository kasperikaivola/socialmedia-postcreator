# Design

## What it does

1. Pick up to 60 photos and videos, or share them to Medley from any gallery app.
2. The phone looks at each one: sharpness, exposure, colour, faces, smiles, open eyes, what is in the picture, near-duplicates, the best stretch of each video.
3. Say what you want in plain words, in English, German or Portuguese. The app shows how it understood you while you type, and every part can be corrected with a tap. Say nothing and you get a mix.
4. Get finished posts. Shuffle, swap pictures, change look or shape, save, share.

A red wax pencil rings the pictures that will be used; left-out ones say why. Tapping a picture overrides the choice.

## Choices

| Question | Choice | Why |
|---|---|---|
| App framework | Kotlin Multiplatform with Compose Multiplatform | On Android this *is* Jetpack Compose, with nothing in between, so no speed is given up. The same code runs on iPhone. Flutter and React Native would add a bridge to exactly the media APIs this app lives on. |
| Video | Media3 Transformer | Google's own editing library. Decoder, GPU effects and encoder are chained in hardware. FFmpegKit, the old default, was retired and is software-heavy. |
| Vision | ML Kit face detection and image labelling, bundled | Works offline from first launch, on every phone, small. |
| Quality, duplicates, subject position | Own code, about 200 lines | Simple measurements on a 256 px copy; identical on both platforms; no model download. |
| Reading the request | Rules while typing. On "Make posts", the cloud model if switched on, otherwise Gemini Nano if the phone has it | Rules answer instantly and always. A model may improve the answer and can never break it: its reply is reduced to checked settings. |
| Collage layouts | Generated slicing trees, scored | Fixed templates crop heads. Here the layout is built around the pictures' shapes and subjects. |
| Image loading | Own small frame cache instead of Coil | Thumbnails, preview and video posters share one cache and are read in the draw phase, which Coil's composables are not built for. |
| Permissions | None for media | The system photo picker grants access to picked items only. |
| Minimum version | Android 10 | Fast system thumbnails, permission-free saving, HDR tone mapping and reliable multi-video export all start there. |

## How it stays smooth

- **Plan ahead.** Posts are planned again after each keystroke, in the background. "Make posts" shows results that already exist.
- **Preview from data.** A post is a description, not a file. The preview draws the description live; the real video renders behind it and takes over when ready.
- **Animate in the draw phase.** Pencil rings, shuffles, camera moves and the progress bar change without recomposing or measuring anything.
- **Hardware bitmaps** on screen, so nothing is uploaded to the GPU mid-frame.
- **Bounded work.** Four photo decodes and two video readers at most; one export at a time, only for the post you settle on; one full-size picture in memory during a collage export.
- **Fast start.** ML Kit's start-up hook is removed and it loads with the first picture. Code is shrunk and compiled ahead of time through a baseline profile.

## One source of truth for pixels

`render/PageDrawing.kt` draws both preview and exported stills. `Motion` in `engine` defines every camera move and fade as a function of time; the preview and the video shader both call it. Looks are one colour matrix each, used by all three.

## Output

1080 px wide in 9:16, 3:4, 4:5, 1:1 or 1.91:1. JPEG quality 95. H.264 and AAC, 30 fps, about 11 Mbit/s for a full-height reel. HDR footage is converted to standard range. Cuts fall on half seconds, so a 120 bpm track added in Instagram lands on them.

## What has been tested

On an Android 10 emulator without a graphics chip, with real photos and videos: analysis (faces, labels, rotated photos and videos), collage, vertical and square reels, side-by-side video, sound on and off, saving, and the shrunk release build from receiving pictures to playing the finished reel. Frames from the exported files were checked by eye.

Not tested yet: opening the system picker and the share sheet, speed and smoothness on a real phone, HDR footage, Gemini Nano, the cloud model against a live service, and phones from makers with unusual video encoders.

## Known limits

- Crossfades are not possible in Media3 yet; calm reels dip through black.
- No music library, because of licensing. Add a track in Instagram when posting.
- An export stops if Android ends the app in the background. A foreground service would fix that.
- Side-by-side videos play at most four clips, the safe number of simultaneous hardware decoders.

## Next

1. Test on real phones, especially a mid-range one, and record a baseline profile there with Macrobenchmark.
2. Trim and reorder scenes by hand.
3. Own music file with beat detection, so cuts follow the actual track.
4. Embedded photo picker once it leaves beta.
5. iPhone: see IOS.md.
