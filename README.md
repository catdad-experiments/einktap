# einktap

Write images to e-ink tags from an Android phone.

einktap talks to e-paper tags directly from the phone. Pick an image, crop it, dither it down to the tag's palette, then hold the phone near the tag.

einktap is an open-source, suckless, low-dependency project.

## Features

- Image sending with crop, zoom and pan, previewed at the tag's resolution
- Dithering: Floyd-Steinberg, False Floyd-Steinberg, Stucki, Atkinson, Sierra2, Burkes, Bayer 8x8, Halftone and Threshold
- Firmware update for tags that support it
- Device profiles pick the resolution and palette automatically

## Using the app

1. **Device tab** - pick your tag from the list.
2. **Image tab** - "Pick image", adjust the crop, choose an algorithm, then "Send".
3. Hold the phone near the tag: the transfer starts as soon as the tag is in range.

The Send button only *arms* the transfer: the next tag you touch gets the data, so nothing is written by accident. The status line above the pages shows what is happening.

## Supported devices

| Device | Resolution | Palette | NFC |
| - | - | - | - |
| [VidaBay Snap](https://vidabay.net/) | 400x400 | BWRY | ISO-DEP |
| [Vusion 2.6 BWR GU440](https://github.com/viteo/ReVusion-CC2510) | 152x296 | BWR | NFC-A |
| [Vusion 4.2 BWR GL340](https://github.com/viteo/ReVusion-CC2510) | 400x300 | BWR | NFC-A |
| [Waveshare 1.54 B](https://www.waveshare.com/wiki/1.54inch_NFC-Powered_e-Paper_(BB)) | 200x200 | BWR | NFC-A |

## Building

The build is headless: a plain `Makefile` downloads pinned Android tools and assembles and signs the APK, so all you need is a JDK and `make`.

Requirements:

- JDK 17 or newer
- `make`, `curl`, `jar`, `keytool`

```sh
make            # build build/einktap.apk
make fetch      # download the toolchain only
make install    # install on a connected device (adb)
make run        # install and launch
make clean      # delete build/ only
make distclean  # also delete .tools/ and debug.keystore
```

The first build needs internet access to fetch aapt2, r8, apksig and the Android platform. A debug keystore is generated automatically when missing (alias `debug`, password `android`).

Already have the Android tools (e.g. from an IDE install)? The tool paths are Make variables - override them to skip the download: `make AAPT2=... R8_JAR=... APKSIG_JAR=... ANDROID_JAR=...`.

## Project layout

```
src/                 app sources
  image/             dithering, palettes, image loading
  devices/           one driver per supported tag
  transport/         tag transports
  util/
tools/               host-side build utilities
Makefile             the whole build
```

`tools/LatestVersions.java` prints the latest stable aapt2/r8/apksig versions and platform zip, to refresh the pins at the top of the Makefile.

## License

MIT - see [LICENSE](LICENSE).
