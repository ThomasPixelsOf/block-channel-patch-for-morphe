<div align="center">

# Block Channel Patch

<sub>A channel blocklist for use with Morphe</sub>

**Make channels you never want to see again simply disappear.**

A patch for the [Morphe](https://github.com/MorpheApp/morphe-patches) patcher that adds a real channel
and word blocklist to the YouTube Android app.

</div>

<p align="center">
  <img src="docs/images/blocked-channels.png" width="240" alt="Blocked channels tab">
  &nbsp;
  <img src="docs/images/blocked-words.png" width="240" alt="Blocked words tab">
  &nbsp;
  <img src="docs/images/blocked-search.png" width="240" alt="Search for a blocked word">
</p>
<p align="center"><sub>Real screenshots; channel names, logos and words replaced with made-up examples.</sub></p>

## Features

- **Channels disappear everywhere**: home feed, search, suggestions under a video, shelves, Shorts,
  community posts, comments and channel cards. Opening a blocked channel's page or video closes it.
- **Matched by channel id** (`UC…`), never by a name in someone else's title: a video *about* a blocked
  channel by another creator stays visible.
- **Blocked words** in titles (spoilers, leaks, topics you are tired of), case-insensitive.
  Optionally, blocking a channel also blocks its name as a word.
- **"Block channel"** in the menu of every video, and in the collaborators sheet of joint videos.
- **Related channels**: after blocking a creator, offers to block their other channels too.
- **Blocked searches**: searching for a blocked word or channel shows a friendly "No results found" page
  instead of an endless loading screen.
- **Time saved**: a (slightly cheeky) card adds up every video of the channels you blocked, growing
  with each new block, plus the videos hidden by your words, and estimates how long they last back to
  back from the real lengths of each channel's latest videos. Counts are read once per channel, in the
  background at low priority, with a progress bar.
- **Your data stays on your device**: export and import your list as a file; no account, no server.
- **Watchdog**: warns you if YouTube changes something and the filter stops seeing videos.
- **Language**: follows the language of YouTube / Morphe. 20 languages: English, French, Spanish,
  German, Italian, Portuguese (Brazil), Russian, Ukrainian, Polish, Dutch, Turkish, Arabic, Hindi,
  Indonesian, Japanese, Korean, Chinese (Simplified and Traditional), Vietnamese and Thai. Others fall
  back to English; corrections are welcome.

## Installation

This repository contains **source code only**. It does not distribute YouTube, APKs, or any
Google code.

1. Clone [MorpheApp/morphe-patches](https://github.com/MorpheApp/morphe-patches) at the version in
   [`morphe-target.json`](morphe-target.json).
2. Copy `morphe-tree/` over it, then apply the diff:
   ```sh
   git apply --3way diffs/morphe-modifications.diff
   ```
3. Build the patches (Java 21, `ANDROID_HOME` set):
   ```sh
   ./gradlew :patches:buildAndroid
   ```
4. Patch the YouTube version recommended by Morphe with Morphe Manager or morphe-cli, enabling
   the **Blocklist** patch, and install the result.

The settings are under **YouTube settings → Blocklist**.

## How it works

| Part | What it does |
|---|---|
| `BlocklistFilter` | Litho filter: hides cards whose data holds a blocked channel id or word. |
| `BlocklistSweeper` | Second net just before drawing, for cards that carry no channel id. |
| `BlocklistFlyout`, `BlocklistCollaborators` | "Block channel" entries in menus. |
| `BlocklistFragment` | The Blocklist screen: search, blocked channels, words, log. |
| `BlocklistSearchBlock` | The "No results found" page for blocked searches. |
| `BlocklistStore` | Lists, import and export, with validation of imported files. |
| `BlocklistLog` | Local log and counters, without titles or channel names. |

## Privacy and security

- Everything is stored on your device. The patch sends nothing anywhere; the only network requests
  are YouTube's own channel search, the public uploads list of each blocked channel (read once, to count
  its videos) and channel logos from Google's image servers.
- Imported files are treated as untrusted: channel ids must have the official format, text is
  length-limited and cleaned, logo addresses are restricted to Google's image servers over https,
  and file size and entry counts are capped.
- The log holds no video titles or channel names, and channel ids are shortened.

See [SECURITY.md](SECURITY.md) to report a vulnerability.

## Disclaimer

This project is **not affiliated with, endorsed or sponsored by Google LLC, YouTube or the Morphe
project**. It is an independent, modified version of parts of Morphe patches. YouTube is a trademark of
Google LLC and "Morphe" a name of the Morphe project; both are used here only to describe what the patch
works with.
The patch only hides content you choose not to see. It does not block ads, unlock paid features,
download videos or circumvent any protection. No Google code, APK or asset is included or distributed.
Use it at your own risk and in accordance with the laws and terms that apply to you.

## License

[GPL-3.0](LICENSE), like Morphe patches, on which this work builds. As required by Morphe's license
terms (GPLv3 section 7), their [NOTICE](NOTICE) is included unchanged. The files in `morphe-tree/` are
new, and `diffs/morphe-modifications.diff` shows every change made to Morphe's own files.
