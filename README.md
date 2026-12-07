# DeskHub

Turn an old Android phone into a desk control hub for your Windows PC: a big clock, timers, voice commands, media controls, and a **Goodnight** button that properly shuts the PC down.

## Install (Windows PC)

1. **[Download DeskHub-Setup.bat](https://github.com/ninjaivan2012-gif/deskhub/releases/latest/download/DeskHub-Setup.bat)**
2. Double-click it. If Windows shows "Windows protected your PC", click **More info → Run anyway**.
3. Follow the steps it shows. It will:
   - install a private copy of Python and Google's USB tools (adb) in `%LOCALAPPDATA%\DeskHub` (no admin needed)
   - set DeskHub to start when you log in
   - wait for your phone, then install and open the DeskHub app on it

### Phone prep (the installer reminds you)
1. Settings → About phone → tap **Build number** 7 times.
2. Developer options → turn on **USB debugging**.
3. Plug into the PC with a **data** USB cable and tap **Allow**.

After that, plugging the phone in opens DeskHub automatically.

Phone app only: [DeskHub.apk](https://github.com/ninjaivan2012-gif/deskhub/releases/latest/download/DeskHub.apk)

## Pages
Spin the dial on the camera side of the screen to switch between **Home** (clock, timers, music) and **Lights** (your WLED strip). Tap the top/bottom of the dial to jump a page.

## Away mode
When nobody's at the desk for 90 seconds, the screen switches to a big clock and dims. It wakes when the front camera sees movement (one tiny snapshot every 10 s; nothing is saved or sent), when you use the PC's keyboard/mouse, or when you touch it.

## Sunrise alarm (main phone)
On your **main phone**, install **[DeskHub-Sunrise.apk](https://github.com/ninjaivan2012-gif/deskhub/releases/latest/download/DeskHub-Sunrise.apk)**. It reads your next alarm and programs the light strip to fade up before it, then switch off 15 min after if you don't tap **I'm up** on DeskHub. The schedule is stored on the light strip, so it works even with the PC and phones off.

## Voice commands (tap the mic)
- "Set a timer for 10 minutes" · "timer 1 hour 30 minutes" · "cancel timers"
- "Goodnight": pauses music, fades the lights out, and shuts the PC down in 60 s (tap **Cancel** to stop it)
- "Shut down the PC" · "restart" · "cancel shutdown" · "lock" · "sleep"
- "Play <song or artist>": searches YouTube Music and plays it in Pulse
- "Open music": opens Pulse on the PC
- "Lights on/off" · "lights 40%" · "lights blue" · "I'm up"
- "Pause" · "play" · "next" · "previous" · "volume up/down" · "mute"

Starting with "Jarvis …" works too.

## Update
Run `DeskHub-Setup.bat` again.

## Uninstall
Delete `%LOCALAPPDATA%\DeskHub`, delete the DeskHub shortcut from the Startup folder (Win+R → `shell:startup`), and uninstall the app on the phone.

## Notes
- Shutdown is the normal Windows shutdown (Start → Power → Shut down), not a force-off.
- "Sleep" hibernates instead if hibernation is enabled.
- If the phone dies overnight, turn off "ErP" in your BIOS so USB stays powered while the PC is off.

## Repo layout
- `pc/`: server (`deck_server.py`), panel UI (`index.html`), installer
- `android/`: phone app (full-screen panel + native speech recognition)
- `.github/workflows/build.yml`: builds the APK and publishes a release on every push
