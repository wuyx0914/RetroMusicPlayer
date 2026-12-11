<p align="center">
  <a href="https://retromusic.app">
    <img src="app\src\main\ic_launcher-web.png" height="128">
    <h1 align="center">Retro Music Player 🎵</h1>
  </a>
</p>

A local music player for Android, forked from [RetroMusicPlayer/RetroMusicPlayer](https://github.com/RetroMusicPlayer/RetroMusicPlayer). What the official app offers is described in the [official README](https://github.com/RetroMusicPlayer/RetroMusicPlayer#readme); what this fork adds is listed below.

## ➕ What this fork adds

-  **Force-scan folders** - Settings > Other. Shows songs in folders that Android hides because they contain a `.nomedia` file. Folders are picked with the system picker and need no extra permission.
-  **Batch tag editor** - A library tab, switched on under Library categories. Selects songs with a pattern matched against their file path, previews the matches, then writes the filled-in tag fields and one cover to all of them. A field can reuse parts of the pattern (`$1`, `$2`…).
-  **Generate lyrics** - In the menu of a song. Turns the speech in narration and other spoken audio into synced lyrics on the device, saved to an existing `.lrc` file or to the song's LYRICS tag.
-  **Refresh all audio info** - A refresh button beside the search icon of every library tab. Rereads the tags of every song and rescans the force-scanned folders.
-  **Smaller changes** - Tapping the cover opens the synced lyrics directly when the song has only synced lyrics. Album, artist and playlist lists number their rows by position, song rows show the cover, and tablet lists use the phone layouts.

### Notes

-  The speech model for **Generate lyrics** is not part of the APK. Download it once under Settings > Other > Lyrics (237 MB); the download source can be changed there.
-  Songs from force-scanned folders cannot be deleted, added to the blacklist or set as a ringtone.
-  Release builds are `arm64-v8a` only.
-  The new strings are translated into all 46 languages of the app, but the translations have not been reviewed by native speakers.

## 🗂️ License

Retro Music Player is released under the GNU General Public License v3.0
(GPLv3), which can be found [here](LICENSE.md)
