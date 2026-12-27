# NeoHub for Android

The NeoHub remote on your phone, plus what only an installed app can do:

- **Share > NeoHub · Play on TV**: a YouTube video, a video page, music or any page opens on the TV now.
- **Share > NeoHub · Up next**: it's lined up after what's playing (with YouTube's own title), and the
  app says where it is in the line.
- **Music on this phone**: Navidrome songs (through NeonMo) played by the app itself, so they keep going
  with the app closed or the screen off, with Android's media controls in the notification bar, on the
  lock screen and on headphone buttons. Headphones out pauses.
- **The TV in the notification bar**: while something plays on NeonMo, a second media player controls
  it (back 10 s / pause / ahead 10 s / stop for videos; previous / pause / next for TV music). It starts
  watching when NeoHub is opened or a widget or share is used, and follows the TV until nothing has
  played for 10 minutes.
- **Home screen widgets** (in your phone's own colors on Android 12+, resizable): Music controls (one
  row), Now playing, Remote, Up next (with + Copied link, Pause / Resume, Next) and TV apps.
- **Send to TV**: what's playing on the phone (any app) moves to the TV at the same spot, and stops
  on the phone. From the app, or the **Send to TV** tile in the pull-down quick settings.
- **Icon**: icon A, the glitch N (with a one-color version Android tints when themed icons are on).
  While the phone page's look is JaCenta, the home-screen icon is the mauve JaCenta one; it changes
  when you leave the app (some home screens drop it once then: drag NeoHub back from the app list).
- **At home or away**: NeonMo tells the app every address it answers at (home Wi-Fi, and Tailscale's
  100.x address and MagicDNS name). The app tries the home ones first, then Tailscale, and stays paired.
- **Updates**: NeonMo keeps the newest app from this page's Releases and offers it to the phone.

GitHub builds the app by itself whenever a file here changes (the **Actions** tab), and the
finished `neohub.apk` lands under **Releases**.

Setup on the phone, once: install `neohub.apk` (allow your browser to install apps), open
NeoHub (it finds NeonMo on the Wi-Fi), pair with the code on the TV, then turn on
**Notification access** for NeoHub (Setup: long-press the NeoHub icon > Setup). That access is
how Android lets an app see and pause what other apps are playing.

## Code

`PlayerService.java` (the two players), `Widgets.java` + `WidgetActions.java` (the widgets and their
buttons; layouts in `res/layout/w_*.xml`, sizes in `res/xml/w_info_*.xml`, colors in
`res/values*/colors.xml`), `Share.java` + `ShareActivity.java` (the two share choices),
`ClipActivity.java` (+ Copied link). Widgets can only be drawn from layout files (Android's rule),
so those are the app's only layouts; everything else is still built in code. Plain Java, no libraries.
