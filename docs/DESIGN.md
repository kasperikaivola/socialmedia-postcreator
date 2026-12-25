# Design

## What it does

1. Pick up to 60 photos and videos, or share them to Medley from any gallery app.
2. The phone looks at each one: sharpness, exposure, colour, faces, smiles, open eyes, what is in the picture, near-duplicates, the best stretch of each video.
3. Say what you want in plain words, in English, German or Portuguese. The app shows how it understood you while you type, and every part can be corrected with a tap. Say nothing and you get a mix.
4. Get finished posts. Shuffle them, swap pictures, or open Adjust to change anything about one post while its preview plays. Save or share.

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

## Video collages

A collage is a performance. The full show opens on one video filling the canvas, unfolds into all of them, hands the spotlight around while the arrangement keeps changing, and ends with everyone together. Other movements: Spotlight, Unfold, Shuffle, Still grid.

- **Tiling.** The canvas is cut into tiles by a tree of dividing lines (`Tiling`). Each tile has an emphasis: 1 is natural size, more grows it, 0 closes it. Moving between two states moves the dividing lines, so tiles swell, shrink, open and close with no gap or overlap at any instant. A featured tile grows only as far as every neighbour stays readable.
- **Many videos.** Up to 9 share the canvas by default, up to 12 if the user asks and the phone's decoders allow it; tiles get smaller to make room. With more videos (up to 30) a tile closes, changes its video while closed, and reopens in the spotlight.
- **Choreography.** `Choreographer` writes a list of poses; `Show.frame(t)` says where every tile is and which part of its video it shows at time t. It takes about 2 microseconds. The live preview and the exporter both ask it, so they always match.
- **Export.** One Media3 sequence per track. A shader (`TileEffect`) crops, rounds corners and smooths each video for its current size; the compositor places the tiles. An invisible still image is the first input: the compositor makes one output frame per frame of its first input, so movement is even whatever the frame rates of the videos.
- **Sound** follows the featured video with a short crossfade, or plays all together.

## Settings

`Brief` holds every decision about a post. The user's settings are a `Brief`, the request is read on top of it, and each finished post keeps its own copy for Adjust. So every setting works in three places without extra code, and adding one means one field and one control. `ExportPrefs` holds what only affects the files: size, frame rate, quality, HEVC.

## Motion

Three rules, borrowed from the owner's TIDAL client:

1. What exists before and after a change travels between its two places.
2. What is new comes from behind an edge, or out of the thing that was touched. Fading in is only for pictures that had to be loaded.
3. Everything runs on springs. It can be caught and turned around at any moment, and it keeps the finger's speed.

`ui/Feel.kt` holds the springs, the vibrations and the small parts (`squish`, `Rolling`, `Appear`). Springs are described by their response, the seconds of one swing: 0.15 for pressing, about 0.35 for choices, 0.4 to 0.6 for screens. Settings has switches for vibration and for less motion.

`ui/Flight.kt` is the way between the contact sheet and a post. Every kind of post can say where its pictures are at a given moment (`Landings` in `engine`), so the chosen pictures leave the film and land exactly where the preview then draws them. One number from 0 to 1 drives both screens and also follows Android's back swipe. A new kind of post only has to answer `Landings.of`.

The finished video starts underneath the preview at the preview's position. The preview is removed when the video has really shown its first picture, so the change is not visible.

To look at a movement without a phone, run the screenshots task from the README: the `film-*.png` files show each transition as a strip of frames.

## How it stays smooth

- **Plan ahead.** Posts are planned again after each keystroke, in the background. "Make posts" shows results that already exist.
- **Preview from data.** A post is a description, not a file. The preview draws the description live; the real video renders behind it and takes over when ready.
- **Animate in the draw phase.** Pencil rings, flights, shuffles, camera moves and the progress bar change without recomposing or measuring anything. The Adjust panel measures only the preview again as it moves. Titles are laid out once and scaled.
- **Compose first, then move.** A new screen is built and measured before its spring starts, so the heavy first frame costs no motion.
- **Hardware bitmaps** on screen, so nothing is uploaded to the GPU mid-frame.
- **Bounded work.** Four photo decodes and two video readers at most; one export at a time, only for the post you settle on; one full-size picture in memory during a collage export.
- **Fast start.** ML Kit's start-up hook is removed and it loads with the first picture. Code is shrunk and compiled ahead of time through a baseline profile.

## One source of truth for pixels

`render/PageDrawing.kt` draws both preview and exported stills. `Motion` in `engine` defines every camera move and fade as a function of time; the preview and the video shader both call it. Looks are one colour matrix each, used by all three.

## Output

By default 1080 px wide in 9:16, 3:4, 4:5, 1:1 or 1.91:1. JPEG quality 95. H.264 and AAC, 30 fps, about 11 Mbit/s for a full-height reel. HDR footage is converted to standard range. Cuts fall on half seconds, so a 120 bpm track added in Instagram lands on them.

## What has been tested

On an Android 10 emulator without a graphics chip, with real photos and videos: analysis (faces, labels, rotated photos and videos), collages, vertical and square reels, saving, settings that survive a restart, and the shrunk release build from receiving pictures to playing the finished video. Video collages with three and with seven tiles, videos taking turns, short clips repeating, blurred background, and sound following the featured video (checked by giving each test video its own tone). Frames from the exported files were checked by eye. The transitions were checked frame by frame on the desktop harness, and the release build was walked through on the emulator: making posts, Adjust, saving, settings, going back, and the finished reel taking over from the preview.

Not tested yet: opening the system picker and the share sheet, speed and smoothness on a real phone, vibrations, the back swipe following the finger (needs Android 14), HDR footage, Gemini Nano, the cloud model against a live service, and phones from makers with unusual video encoders.

## Known limits

- Crossfades are not possible in Media3 yet; calm reels dip through black.
- No music library, because of licensing. Add a track in Instagram when posting.
- An export stops if Android ends the app in the background. A foreground service would fix that.
- The live preview of a video collage moves the tiles but shows a still from each video. The videos play in the finished file, which replaces the preview when it is ready.

## Next

1. Test on real phones, especially a mid-range one, and record a baseline profile there with Macrobenchmark.
2. Trim and reorder scenes by hand.
3. Own music file with beat detection, so cuts follow the actual track.
4. Embedded photo picker once it leaves beta.
5. iPhone: see IOS.md.
