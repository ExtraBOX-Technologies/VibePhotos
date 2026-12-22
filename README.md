# VibePhotos

A simple photo gallery that's great at sharing. It runs on GrapheneOS and other Android phones from
Android 10, without Google Play services, and it speaks [LocalSend](https://localsend.org), so
photos and files move between nearby devices with no account and no cloud.

## The gallery

- One timeline of photos and videos, by day, month or year. Pinch to change the size.
- Pinch or double-tap to zoom in on photos, and on videos while they play.
- Hold and drag to select a run of photos.
- Albums you make yourself, the folders on the phone, favourites, videos, screenshots, "On this day"
  and recently deleted.
- Search by date, album, file name or kind, such as `december` or `videos`.
- Photo details: camera, exposure, size and where it was taken. Slide a photo up to see them, or down to
  close it.

Albums made in VibePhotos collect photos without moving them. Favourites and the trash are
Android's own, so other apps see them too. Android 10 has neither, so deleting there is permanent,
and the app says so first.

**Ask before deleting** in the settings can be turned off. Photos are then deleted at once, with a few
seconds to undo it. From Android 12, VibePhotos also has to be allowed to manage media for that, and the
setting takes you there. Without it, or on Android 11, Android itself still asks each time.

## The editor

Tap Edit on a photo, or on a screenshot you have just taken: choose VibePhotos and **Always**, and
from then on the screenshot's Edit button opens it directly.

- Draw, highlight, point with an arrow, box something in, or write on the picture. Two fingers zoom.
- Crop and rotate. Marks stay where they were drawn, and every step can be undone.
- **Hide** covers private details with solid black. A blur can sometimes be undone; this cannot.
- **Nearby** and **Share** send the result straight away, without saving it first. Afterwards you are back
  at the picture, to save it or discard it.
- A screenshot you have just taken only stays on the phone if you tap **Save**. **Discard** deletes it, to
  Recently deleted where Android has that.
- **Save** makes a copy beside the original, which is not changed.
- **Rotating** alone is different: the first time, the app asks whether to replace the original or save a
  copy. Replacing is the default, and the choice can be changed in the settings. The picture is not
  compressed again, and the date, place and camera stay.

Edit works on videos too. Drag either end of the strip to trim, and tap Rotate to turn the video for
good, which works like rotating a photo. Turning and trimming the end copy the video exactly as it is. Trimming the start has to make some
new frames, at the quality of the original.

Copies keep the format and full size of the original: JPEG, PNG, WebP, HEIC, AVIF, MP4 or WebM. A JPEG
that is only turned is not compressed again. What Android can read but not write becomes the nearest
open format: trimmed MOV, 3GP and MKV become MP4, usually with the same video inside, and GIF, BMP and raw photos
become PNG. A phone without an encoder for HEIC or AVIF writes PNG. A WebM video cannot be turned without
making it again, so that is always a copy.

## Sharing nearby

VibePhotos sends to and receives from any device running LocalSend. The other device does not need
VibePhotos.

- **Send** from a photo, a selection, or another app's share menu (**Send nearby**). Files and text
  can be sent from the Nearby tab. Tap more than one device to send to each. The screen closes by itself
  once everything has arrived.
- **Receive** with one tap, or pick only some of the files. Photos and videos go to
  `DCIM/Received`, everything else to `Download/Received`.
- **Always accept** from devices you choose. They are recognised by their certificate, not by name.
- **Receive while closed** (off by default) keeps the phone ready with a quiet notification, also
  after a restart. There is a quick settings tile for it.
- **Details are removed** from photos and videos as they are sent, here and through **Share**: the
  place, camera, lens, serial numbers, software, comments and hidden previews. What stays is when they
  were taken, which way is up, and the colour profile. The picture is not compressed again and the
  original is not touched. To send everything, turn on **Include photo and video details when sending**
  in the settings. If the details of a file cannot be removed, the app asks what to do. Without its
  details, a moving photo is sent as a still and an HDR photo as an ordinary one.
- **PIN** (off by default): senders have to enter it.

Transfers are encrypted and stay on the local network. The app does not listen on mobile data and
refuses addresses outside the local network.

### From another app

Other apps can open the **Send nearby** screen directly instead of going through the share menu:

```kotlin
Intent(Intent.ACTION_SEND_MULTIPLE)
    .setClassName("tech.extrabox.vibephotos", "tech.extrabox.vibephotos.ShareActivity")
    .setType("image/*")
    .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
```

`ACTION_SEND` with one address works too. Debug and preview builds use the package
`tech.extrabox.vibephotos.dev`, with the same class name. To check whether VibePhotos is installed, the
other app has to list both packages under `<queries>` in its manifest. This entry point is meant to stay
as it is.

## Permissions

| Permission | Why |
| --- | --- |
| Photos and videos | To show them. Allowing only some photos works too. |
| Nearby devices / local network | To find and reach other devices (Android 17 and newer) |
| Network (GrapheneOS) | Needed for sharing nearby. The gallery works without it. |
| Notifications | To ask about incoming files while the app is closed |
| Manage media (optional) | To delete and rotate without Android asking each time |

## Build

Needs JDK 21 and the Android SDK.

```bash
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

To judge speed on a real phone, use the `preview` build. It is optimised like a release, but signed
with the debug key, and installs next to a release build as `tech.extrabox.vibephotos.dev`.

```bash
./gradlew :app:assemblePreview
adb install -r app/build/outputs/apk/preview/app-preview.apk
```

To release, set `versionName` and `versionCode`, write `release-notes/<version>.md`, and push a tag such
as `v0.1.0`. GitHub then builds, tests and signs the app and publishes it. The key comes from the
repository's secrets and is never part of the project.

The LocalSend protocol lives in `app/src/main/java/tech/extrabox/vibephotos/localsend`, and the removal
of details and lossless rotation in `clean` beside it. Neither has Android code in it, so their tests run on a computer. The icon and its colours are described in
[branding](branding/README.md).

VibePhotos is not affiliated with LocalSend.
