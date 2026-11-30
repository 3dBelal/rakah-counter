# ركعة · Rak'ah Counter

An Android app that keeps count of your rak'ahs while you pray, so you never lose track.

Put the phone face-up on the floor where your chest goes in sujood. It watches with the front camera and shows the rak'ah you're in as a large, dim Arabic numeral on an almost-black screen, readable only when you look at it.

## Download

Get the latest **`Rakah-*.apk`** from the [Releases](../../releases) page. To install it:

1. Open the APK on your phone.
2. If Android asks, allow your browser or file manager to install unknown apps.
3. Allow **Camera** and **Location** when the app asks.

## How it counts

- **Sujood:** your body covers the camera's view and no face is visible. Every two sujood make one rak'ah.
- **The number moves up only when you stand up again.** If you sit after the 3rd rak'ah by mistake, it still shows ٣.
- **Nothing is counted while you place the phone.** Counting starts once you've stood clear of it.
- **Wrong sitting:** if you sit after rak'ah 1 or 3 when you should stand, it vibrates.
- **Picking up the phone early:** if you pick it up before the prayer is complete, it vibrates.
- **Prayer detection:** it picks the prayer from the time of day, using the Diyanet (Turkey) calculation and your GPS location.
- **Adhkar:** after the last rak'ah, tap the screen to open a short list of adhkar after the prayer, with a counter for each.

## Controls

| Action | What it does |
|---|---|
| Tap the prayer name | Switch prayer |
| Tap the screen | Add one rak'ah (manual correction), or open the Adhkar once the prayer is complete |
| Long-press | Start a new prayer |
| Swipe left/right | Change theme |
| Drag the bottom slider | Screen brightness |
| Double-tap | Test mode (live sensor readings) |

## Privacy

- **Fully offline.** The app has no internet permission at all.
- **No images are saved.** Camera frames are analysed on the phone and thrown away.
- **Location** is read once from GPS, only to calculate prayer times.
- **Readings for tuning detection** are stored only inside the app's private storage on the phone.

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
