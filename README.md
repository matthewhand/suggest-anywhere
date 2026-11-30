# Suggest Anywhere

<img src="docs/media/suggest-anywhere-mark.svg" width="68" alt="Suggest Anywhere mark: three drafts resolving to a cursor">

![Illustrated cover for Suggest Anywhere and Firebase AI Logic](docs/media/suggest-anywhere-cover.webp)

Suggest Anywhere is an Android keyboard that turns what’s on screen into something you can say next. Tap **Suggest** to see a few options, open one, and tap **Insert** when you’re ready. The draft goes into the active field for review.

## Watch it work

![Suggest Anywhere showing Firebase drafts in Gemini, then previewing, lengthening and inserting one](docs/media/s10e-gemini-v0.3.22.gif)

In this real Android capture from v0.3.22, Suggest Anywhere used text from Gemini’s active input field to request three drafts through Firebase AI Logic. The GIF shows opening a draft, choosing its longer version, and inserting it into the field without sending. [Still image of the suggestion cards](docs/media/s10e-gemini-v0.3.22.png)

## What you can do

- **Start from the field or the screen.** Suggest uses text from the eligible field, or starts from a blank field. For visual context, tap **Use screen** and approve Android’s screen-sharing prompt. The next Suggest tap uses a fresh image from that session. Tap **Stop screen sharing** when you’re done.
- **Choose how many drafts you see.** Set **Suggestion count** to 1–5. The default is three. **Shorter** and **Longer** step through versions that came back with the draft. Changes in length use the versions already in memory.
- **Steer the writing.** Edit your prompt and switch between recent saved or dictated instructions. In Settings, enable the rewrite controls you want, including Funnier, Socratic, Unusual, or a custom instruction. Tapping a style asks Firebase to rewrite the displayed draft. **Original** brings back the source draft. Repeating the same rewrite of the same text within a preview can reuse its result.
- **Dictate directly when you want to.** Enable **Show dictation button** to add a separate keyboard mic. Android speech recognition inserts its final transcript verbatim in the original eligible field. This works with cloud suggestions off. Your speech provider may process audio online.
- **Switch keyboards any time.** Tap the keyboard icon for the Android picker or hold it to switch back to the previously used keyboard when Android allows it.

## Try the developer build

1. Build and install the debug app on an Android 8.0 or later test device. Set up Firebase separately if you want generated suggestions.
2. Open **Suggest Anywhere** and use **Keyboard settings** to enable it as an input method. Focus a regular editable field and select it from the Android keyboard picker.
3. For generated drafts, follow [Connect your own Firebase project](docs/firebase-setup.md). Enable **Allow Firebase cloud suggestions**, check App Check, then tap **Suggest**. Open a card, adjust it if you like, and tap **Insert**.

## Try on-device suggestions

Open Suggest Anywhere settings and choose **Try on-device suggestions**. Use **Check or download Gemini Nano** to prepare the preview model through Android AICore, then tap **Get suggestions**. This foreground, text-only path uses Firebase AI Logic. It labels a result as on-device only after the SDK confirms local inference and the app receives the requested number of usable drafts.

The app does not capture the display on this screen. It can retry once in Firebase cloud only if cloud suggestions are already enabled and you select the separate fallback checkbox. If that happens, the result is labeled **Firebase · cloud fallback**. The keyboard used inside other apps retains its existing cloud and screen-sharing controls.

## What goes to Firebase

Cloud suggestions start off. A normal Suggest request sends your saved instruction together with bounded field text when available. A blank field sends the instruction for starter drafts. When screen sharing is active, the request sends a fresh display image with the instruction. **Use screen** requests full-display sharing through Android’s consent dialog. Other apps and notifications can be visible. The keyboard samples on demand, holds frames in memory and releases sharing when you or Android stop it.

Style buttons send the current draft and the chosen rewrite instruction. A prompt dictated through **Edit prompt** from the keyboard can start a single text-only suggestion request when the originating field is still eligible. Prompt settings and six recent saved or recognized prompt instructions are stored locally. **Clear history** clears those recents while keeping the active prompt. Direct dictation is separate and the keyboard keeps no transcript history for it.

Password fields, editors marked sensitive or with no personalized learning, and apps disabled in **Suggestion apps** are ineligible for suggestions. **Suggestion apps** controls which editors can receive suggestions. It does not restrict what can appear in a shared display image. **Insert** writes the reviewed draft once and leaves submission to you.

## Build and verify

Use JDK 21, Gradle 8.13, Android SDK Platform 35 and Build Tools 35.0.0. Set JAVA_HOME and ANDROID_HOME and run from the source root.

~~~sh
gradle --max-workers=2 --no-daemon --console=plain assembleDebug
~~~

The first build resolves dependencies from Google Maven, Maven Central and the Gradle Plugin Portal. Add the Gradle offline flag once they’re cached. The debug build uses your local Android debug signing key. Firebase setup is a separate runtime step. See [Android Gradle Plugin 8.13 compatibility](https://developer.android.com/build/releases/agp-8-13-0-release-notes) and [offline test setup](test/QA.md).

## Verified and planned

The footage above shows v0.3.22’s live Firebase cloud field-text path. An earlier build separately demonstrated screen-grounded Firebase drafts and insertion in Chrome. Offline tests cover the configurable count, cloud rewrite, dictation and on-device routing guards. Production App Check attestation remains future work.
