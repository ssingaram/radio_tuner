# Radio Tuner

Internet radio and music player for Android with a studio-grade equalizer.

- **Search** stations worldwide by name, genre or country, with an HD audio filter (lossless, or 256 kbps and above), or add one by its stream address
- **Sync** between devices through one file in Google Drive (or another cloud app), merged item by item
- **Logos** for every station: from the directory, else its website, else drawn from its name
- **Favourites** for stations and for saved equalizer settings; a setting can be attached to a station
- **10-band** and **parametric** equalizer (up to 12 bands) in series, with loudness matching, so only the tone changes
- **Auto tune** either section to the Harman target for about 6,000 headphone models, optionally with a wider surround stage
- **Microphone tuning**: plays a test sound, listens where you sit and sets either section for that room or car
- **Other apps**: the same curve can be applied to the phone's other sound, with its live spectrum
- **TIDAL**: search the TIDAL app, control it and use the equalizer on it (TIDAL itself does the playing)
- **Recording**: MP3 and AAC stations exactly as broadcast, or WAV with the equalizer applied
- **Car setting**: switches to its own equalizer setting while Android Auto is connected
- **Android Auto**, local music, live spectrum and level meters

Needs Android 10 or later. Download the APK from [Releases](../../releases).

## How it is built

`core` is plain Kotlin: filter design, the audio engine, limiter, analyser and stream parsing, all unit tested.
`app` is the Android app (Media3, Compose). Sound stays in 32-bit float from decoder to output, with 64-bit filters.

Every push to `main` runs the tests, including on an emulator. To publish an APK, run the **Build** workflow
from the Actions tab. `VERSION` holds the major and minor number; the build adds the release number.

Station data comes from [radio-browser.info](https://www.radio-browser.info). Headphone corrections come from
[AutoEq](https://github.com/jaakkopasanen/AutoEq) by Jaakko Pasanen and its measurement contributors (MIT licence), packed by
`tools/pack_headphones.py`. The Galaxy Buds4 Pro profile is fitted from
[SoundGuys lab data](https://www.soundguys.com/product/samsung-galaxy-buds-4-pro/). The Barlow typeface is under the SIL Open Font License.
