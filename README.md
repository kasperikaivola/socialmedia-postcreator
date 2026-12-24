# Medley

Pick photos and videos, say what you want, get posts that are ready for Instagram: reels, collages, carousels and moving video collages. Everything runs on the phone.

"Medley" is a working title. To rename the app, change `app_name` in `androidApp/src/main/res/values/strings.xml` and `shared/src/commonMain/composeResources/values/strings.xml`, and `applicationId` in `androidApp/build.gradle.kts`.

## Run it

Open the folder in a current Android Studio and press Run, or:

```
./gradlew :androidApp:assembleDebug
```

Needs JDK 21 and Android SDK platform 37.2. The app runs on Android 10 and later.

| Task | Command |
|---|---|
| Tests without a phone | `./gradlew :engine:jvmTest :shared:jvmTest` |
| Check that shared code still compiles for iPhone | `./gradlew :shared:compileKotlinIosArm64` |
| Screenshots of the interface, no phone needed | `MEDLEY_MEDIA=/folder/with/jpgs ./gradlew :shared:jvmTest --tests '*Screenshots*'` |
| Full pipeline on a phone | copy photos and at least 5 videos to `Pictures/MedleyTest`, then `./gradlew :androidApp:connectedDebugAndroidTest` |
| Optimised APKs | `./gradlew :androidApp:assembleRelease` |
| Play Store bundle | `./gradlew :androidApp:bundleRelease` |

Judge smoothness on a **release** build. Debug builds of Compose apps are always much slower.

Before publishing, replace the debug signing key in `androidApp/build.gradle.kts` with your own.

## Layout

```
engine/      Pure Kotlin. Photo scoring, request parsing, selection, layout, cutting. No UI, no Android.
shared/      Compose Multiplatform. Interface, still renderer, state. Android adapters in androidMain.
androidApp/  Activity, manifest, icons, shrinking rules.
docs/        DESIGN.md: how and why. IOS.md: what an iPhone version needs.
```

## Privacy

The system photo picker hands over only what the user picks, so the app requests no media permission. Pictures are analysed on the phone and never uploaded. The optional cloud model (Settings, off by default) receives the text of the request and a summary such as "12 photos, beach 5, dog 2".
