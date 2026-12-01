<p align="center">
  <img src="docs/logo.png" width="128" alt="Rak'ah app icon: a soft Arabic numeral one on black">
</p>

<h1 align="center">ركعة · Rak'ah Counter</h1>

<p align="center">
  An Android app that keeps count of your rak'ahs while you pray, so you never lose track.<br>
  <a href="../../releases/latest"><b>⬇ Download the latest APK</b></a>
</p>

<p align="center">
  <img src="docs/demo.gif" width="300" alt="The number changes from ١ to ٤: each one breaks into particles that gather into the next">
</p>

<p align="center">
  <img src="docs/screenshots/night-blue.png" width="220" alt="Night blue theme showing rak'ah ١ during Isha">
  <img src="docs/screenshots/purple.png" width="220" alt="Purple theme">
  <img src="docs/screenshots/amber.png" width="220" alt="Amber theme">
  <img src="docs/screenshots/adhkar.png" width="220" alt="Adhkar after the prayer, with tap counters">
</p>

## Why this app exists

In salah it's easy to lose track. You're focused, your mind drifts for a moment, and suddenly you're not sure: was that the third rak'ah or the fourth? Counting on your fingers or beads pulls your attention away from the prayer itself.

Rak'ah does the counting quietly. Put the phone face-up on the floor where your chest goes in sujood. It watches with the front camera and shows the rak'ah you're in as a large, dim Arabic numeral on an almost-black screen. It's soft enough to ignore, and clear when you need it.

It was built with a few rules:

- **It must not distract.** The screen is dark and the number is dim. Nothing flashes or makes a sound.
- **It must not watch you.** It's fully offline. No images are saved, and the app has no internet permission at all.
- **It should catch the real mistakes.** It vibrates if you sit when you should stand, and if you pick up the phone before the prayer is complete.

## What's new in 0.4

Counting was retuned using real prayers recorded during testing, so it now follows your own body instead of fixed guesses.

- **Calibrates to you.** At the start it waits until the phone is flat and it has seen you standing, then measures your standing position. A red glow around the edges means *not ready*, a short line under the number says why, and one green pulse means *counting*.
- **Far fewer miscounts.** Sujood are judged against your own standing view. Getting up from tashahhud, or leaning over the phone, is no longer counted as a sujood.
- **Tashahhud.** "التشهد" appears as soon as you rise from the first sujood of a rak'ah that ends with a tashahhud. After rak'ah 2 the screen stays on ٢ until you stand up.
- **Faster warning** (about 2 s) if you sit after rak'ah 1 or 3 when you should stand.
- **Only your face is followed**, so people praying next to you are ignored.
- **Manual mode** for dark rooms or Fajr: swipe down and tap after each rak'ah.
- **Counting pauses** while the phone is lifted.
- **New icon**, a particle animation for the "التشهد" label, and a smoother edge glow.

Updating from 0.3: install the new APK over the old one. Your settings stay.

## Download

Get the latest **`Rakah-*.apk`** from the [Releases](../../releases) page. To install it:

1. Open the APK on your phone.
2. If Android asks, allow your browser or file manager to install unknown apps.
3. Allow **Camera** and **Location** when the app asks.

## How it counts

- **It calibrates to you first.** Put the phone flat and stand at your spot. A soft red glow around the edges means *not ready*, and a short line under the number says why (put the phone down, step back, too dark, looking for your face). Once the phone is flat and it has seen you standing, it measures your standing position for a moment and gives one green pulse. Then it's counting.
- **Dark room or Fajr? Count manually.** Swipe down to switch the camera off and tap the screen after each rak'ah. Swipe up to go back to automatic.
- **Sujood:** your body covers the camera's view, compared with your own standing view, for long enough and deep enough. Every two sujood make one rak'ah. The number changes as you come up from the second sujood.
- **Tashahhud:** in the rak'ah that ends with a tashahhud, "التشهد" appears as soon as you rise from its first sujood. After rak'ah 2 the screen keeps ٢ until you stand up, then shows ٣.
- **Only you:** it remembers where your face is in the picture and ignores other faces, for example people praying next to you.
- **Wrong sitting:** if you sit after rak'ah 1 or 3 when you should stand, it vibrates.
- **Picking up the phone early:** if you pick it up before the prayer is complete, it vibrates. Lifting the phone also pauses counting until it's placed again.
- **Prayer detection:** it picks the prayer from the time of day, using the Diyanet (Turkey) calculation and your GPS location.
- **Adhkar:** after the last rak'ah, tap the screen to open a short list of adhkar after the prayer, with a counter for each.

## Controls

| Action | What it does |
|---|---|
| Tap the prayer name | Switch prayer |
| Tap the screen | Next rak'ah (in manual mode, or to correct a miss), or open the Adhkar once the prayer is complete |
| Long-press | Start a new prayer (back to automatic) |
| Swipe down / up | Manual mode (camera off) / back to automatic |
| Swipe left/right | Change theme |
| Drag the bottom slider | Screen brightness |
| Double-tap | Test mode (live sensor readings) |

## Privacy

- **Fully offline.** The app has no internet permission at all.
- **Nothing is recorded or saved.** Camera frames are analysed in memory and thrown away immediately.
- **Location** is read once from GPS, only to calculate prayer times.

## Building

Requirements: Android SDK and JDK 17 or newer. Android Studio includes both.

```
./gradlew assembleDebug
```

A signed release build needs a `keystore.properties` file in the project root. It is not in the repository. Its contents:

```
storeFile=/path/to/release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

Then run `./gradlew assembleRelease`.

`design-preview/` is a browser preview of the visual design, used to tune it without reinstalling the app. Serve it with `python -m http.server --directory design-preview`.

## Credits

- [Amiri Quran](https://github.com/aliftype/amiri) by Khaled Hosny, used for the numbers and text. SIL Open Font License; see `app/src/main/assets/fonts/AmiriQuran-OFL.txt`.
- [Layla Thuluth](https://fontlibrary.org/en/font/layla-thuluth) by Mohammed Isam, used for the background pattern. Listed as SIL Open Font License on Font Library and Fedora.
- Face detection by Google ML Kit, using the bundled on-device model.
