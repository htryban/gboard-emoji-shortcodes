<img src="docs/icon.png" width="128" alt="Gboard Emoji Shortcodes icon">

# Gboard Emoji Shortcodes

An LSPosed module that adds Slack-style `:emoji:` search to Gboard and Gboard forks such as Gboard Rambler. Type `:sm` and a row of matching emoji (😄 `:smile:`, 😃 `:smiley:`, …) appears just above the keyboard. Tap one, or press Enter to take the first, and it replaces what you typed, followed by a space. Typing a complete shortcode like `:tada:` swaps in 🎉 automatically.

It works in any app where you type with Gboard, with the keyboard docked, floating or one-handed.

## Requirements

- Android 12 or newer, rooted
- LSPosed with the modern Xposed API **102** (tested on LSPosed 2.2.1)
- Gboard (`com.google.android.inputmethod.latin`; tested on 18.6), or a Gboard fork that keeps its `com.android.inputmethod.latin.LatinIME` service, such as Gboard Rambler (`app.morphe.android.inputmethod.latin`; tested on 18.8 beta)

## Install

1. Download `gboard-emoji-shortcodes-v1.2.apk` from [Releases](../../releases) and install it.
2. In LSPosed Manager, enable **Gboard Emoji Shortcodes** and tick each keyboard you use in its scope. Gboard and Gboard Rambler are suggested by default; another fork can be added if it uses the same service class.
3. Force-stop the keyboard (Settings → Apps → Gboard → Force stop), or reboot. It reloads the next time you tap a text field.

Upgrading from v1.0: install the new version over it, then tick Gboard Rambler in the module's scope if you use it. v1.0 locked the scope to Gboard, so the new entry isn't added for you.

## Using it

Type `:` followed by at least 2 letters, at the start of the text or after a space or an opening bracket. Matches are ranked like this:

| Rank | Kind of match | Example |
|---|---|---|
| 1 | Exact name | `:joy` → 😂 |
| 2 | Name starts with what you typed | `:thumb` → 👍 `:thumbsup:` |
| 3 | A later word starts with it | `:rolling` → 🙄 `:face_with_rolling_eyes:` (after 🤣) |
| 4 | Starts of several words, in order | `:rolleye` → 🙄 `:face_with_rolling_eyes:` |
| 5 | Starts of several words, any order | `:eyeroll` → 🙄 `:face_with_rolling_eyes:` |
| 6 | Anywhere in the name (3+ letters) | `:ile` → 😄 `:smile:` |

Within each rank, emoji you pick more often come first, then common ones. Names are the 1,980 shortcodes Slack uses (from [emoji-data](https://github.com/iamcal/emoji-data)), limited to emoji that Android's Noto Color Emoji font can draw.

Tap a suggestion, or press Enter for the first one. A space is added after the emoji unless one already follows it. A shortcode you close yourself (`:tada:`) is replaced without adding a space.

Password fields, number and phone fields, and terminal apps are skipped.

## How it works

The module hooks only the standard Android keyboard callbacks (`onUpdateSelection`, `onComputeInsets`, `onStartInputView`, …) on Gboard's `com.android.inputmethod.latin.LatinIME` service, never Gboard's obfuscated internals, so Gboard updates shouldn't break it. Forks that keep that class under a different package name work the same way. After each cursor move it reads the text just before the cursor, and shows its own suggestion strip in a small popup above the keyboard. The strip is positioned from the keyboard's insets: the touchable region when floating, the content top when docked.

To let Enter pick the first suggestion, it also hooks the keyboard's connection to the app you're typing in (`RemoteInputConnection`, inside the keyboard's process only). While the strip is showing, an Enter sent as a newline, a key press or an editor action (Search, Send, Go) is held back and the emoji is inserted instead. With the strip hidden, Enter is passed through untouched.

It requests no permissions and has no network access. Usage counts (for ranking) stay on the device, in Gboard's own storage.

## Building

No Gradle. `build.sh` uses a JDK (17+), `aapt`, `zipalign`, `apksigner`, and two files from the Android SDK:

```sh
ANDROID_JAR=/path/to/platforms/android-36/android.jar \
AAPT_JAR=/path/to/platforms/android-30/android.jar \
D8_JAR=/path/to/build-tools/36.0.0/lib/d8.jar \
./build.sh        # -> build/gboard-emoji-shortcodes.apk
```

`AAPT_JAR` is only for linking the manifest: older `aapt` builds (such as Debian's) can't read newer platform resource tables. Defaults are under `/opt/android-sdk`. A signing key is generated at `~/.android/emojishortcodes.jks` on first build (override with `KEYSTORE=`).

To refresh the emoji list, download emoji-data's `emoji.json` to `data/` and run `python3 tools/gen_emoji.py`.

## License

Copyright (C) 2026 Henry Tryban

Gboard Emoji Shortcodes is free software: you can redistribute it and/or modify it under the
terms of the
[GNU General Public License, version 3](LICENSE). Anyone who shares this module or a version of it
must share its full source under the same license. Versions before this license change
(commit `d639174` and earlier) were released under the MIT License.

`assets/emoji.tsv` is generated from [iamcal/emoji-data](https://github.com/iamcal/emoji-data),
under the MIT License. `libxposed-api/` is from [libxposed](https://github.com/libxposed/api), under
Apache 2.0. See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

### Name and icon

The license covers the code, not the Gboard Emoji Shortcodes name or its icon. Use them only to refer to this module or in
unmodified builds of it. If you publish a modified version, give it a different name, icon and
application ID so it isn't mistaken for this module.
