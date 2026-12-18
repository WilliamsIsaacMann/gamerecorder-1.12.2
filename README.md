# Game Recorder (Minecraft 1.12.2 / Forge)

A super simple in-game recorder: press **F9**, click **Start Recording**, and the mod
captures your gameplay at **1280x720, 60 fps CFR** and saves it as an **MP4 (H.264 + AAC)**
when you stop. Recordings can be listed, exported and deleted from the in-game GUI.

## Features

- Two recording modes (Settings -> Mode):
  - **Events** (default): records the in-game packet/event stream into a ReplayMod-style
    `.mcpr` file - the world can be re-rendered later from any angle at any frame rate.
    Game audio is recorded alongside it as a `.wav` sidecar and can be muxed into the
    rendered video with one button.
  - **Screen**: captures the rendered frames to MP4 at 720p60 with game audio.
  - **Both**: records the MP4 with audio AND the event replay at the same time -
    one Stop saves the ready MP4 and keeps the `.mcpr` for re-rendering.
- Record / stop from a GUI (F9) or with F10
- Auto-record: in screen mode the recording starts by itself when you join a world
  (toggle in Settings) and is saved automatically when you stop or leave
- Always records the **first-person** view: while recording, the camera is forced back
  to first person (F5 is effectively disabled until you stop)
- 720p60 by default (1080p60 selectable), constant frame rate even when the game runs
  at 30 or 144 fps - frames are duplicated/sampled on a wall-clock timeline
- Game audio recorded to WAV and muxed into the MP4 (see the audio note below)
- Chat filter for recordings: `all`, `player` (default - only player chat),
  `mine` (only your own lines) or `none`; hidden lines are reprinted after recording
- Fast export: video is encoded live by ffmpeg (hardware encoder when available),
  then only muxed - the final step never re-encodes the video
- Recordings screen: list, Export (copy to `recordings/exported/`), Delete with
  confirmation, Open Folder
- Settings screen: encoder, audio device, bitrate, resolution - saved to
  `config/gamerecorder.cfg`
- HUD REC indicator while recording

## Requirements

- Minecraft **1.12.2** with **Forge**
- **ffmpeg** installed and on PATH (or set `ffmpegPath` in the config)
  - macOS: `brew install ffmpeg`
  - Windows: download from ffmpeg.org and add the `bin` folder to PATH

## Audio (two sources, pick in Settings)

1. **Events (default)** - the mod snapshots every sound Minecraft plays (sound, volume,
   pitch, position, category) and re-mixes them into a 48 kHz stereo WAV when the recording
   is saved. No loopback device and no audio routing are needed, and it only ever contains
   Minecraft audio. It is an approximation of OpenAL's mix (no HRTF/reverb/doppler).
2. **Device** - captures a loopback capture device exactly as the game outputs it. This is
   the highest-fidelity option but needs routing:
   - **macOS**: install [BlackHole](https://existential.audio/blackhole/) (or Soundflower).
     The game's audio must actually go INTO BlackHole or the recording will be silent:
     1. Open **Audio MIDI Setup** -> **+** -> **Create Multi-Output Device**.
     2. Tick **BlackHole 2ch** and your speakers/headphones.
     3. Set that Multi-Output Device as the system sound output.
     Then select **BlackHole 2ch** as the audio device in the mod's Settings.
   - **Windows**: enable **Stereo Mix** (or a virtual cable) in the recording devices and
     select it in Settings.

The mod never selects a microphone automatically and warns you in chat when the chosen
source stays silent for 10 seconds. Other applications routed into the same loopback device
can end up in the recording - use a dedicated loopback device if that matters.

## Usage

1. Launch the game, join a world.
2. Press **F9** (or **F10** to start/stop without the GUI).
3. Click **Start Recording** - the GUI closes and a REC timer appears top-left.
4. Click **Stop Recording** (F9, then the button) - the MP4 appears in
   `.minecraft/recordings/` (a "Recording saved" chat message confirms it).
5. F9 -> **Recordings...** to export or delete files.

## Where files are saved

- Finished MP4: `<game dir>/recordings/recording_<yyyyMMdd_HHmmss>.mp4`
  - macOS: `~/Library/Application Support/minecraft/recordings/`
  - Windows: `%APPDATA%\.minecraft\recordings\`
  - Linux: `~/.minecraft/recordings/`
- Exported copies (the Export button): `<game dir>/recordings/exported/`
- Temporary video/audio during recording: `<game dir>/recordings/.tmp-<timestamp>/`
  (deleted automatically after a successful export)
- Mod config: `<game dir>/config/gamerecorder.cfg`

## Performance notes

- Frames are read back from the game framebuffer after the HUD/GUI are drawn, then
  GPU-blitted into a fixed 720p buffer (only ~3.7 MB read per frame).
- The render thread only does the readback; encoding, disk writes and muxing happen on
  worker threads. A bounded buffer pool prevents memory growth.
- Encoder is auto-probed at record start: `h264_videotoolbox` (macOS),
  `h264_nvenc` / `h264_qsv` (Windows), falling back to `libx264 -preset ultrafast`.
- Final mux copies the H.264 stream (`-c:v copy`), so export is near-instant.

## Building

Requires JDK 8 (ForgeGradle 2.3) and Gradle 4.9:

```bash
JAVA_HOME=/path/to/jdk8 ./gradlew build
```

The jar lands in `build/libs/gamerecorder-1.0.0.jar`.

## Recording modes

- **Events** (ReplayMod logic): capture starts automatically when you connect to a world
  (the Join Game packet must be included, so it cannot start mid-world - that is exactly
  how ReplayMod works too). Every server->client packet is logged into
  `recordings/replay_<timestamp>.mcpr` (zip: `recording.tmcpr` + `metaData.json`) and the
  game audio is written next to it as `replay_<timestamp>.wav` (+ `.offset` alignment file).
  Press Stop (or leave the world) to finalize. ReplayMod is required to play/render the
  replay. After rendering it, put the rendered MP4 next to the `.mcpr` with the same base
  name and press **Mux Audio** in the Recordings screen to get the final MP4 with sound.
- **Screen**: the original mode - live 720p60 capture with game audio straight to MP4.
- **Both**: screen + events simultaneously. The MP4 is muxed with the game audio on
  Stop (one click) and the matching `.mcpr` is kept next to it for later re-rendering.
  In this mode the replay does not record a second audio sidecar (the MP4 already has it).

## Quick test (5 minutes)

1. Install **Forge 1.12.2** in the launcher (if not already installed).
2. Copy `gamerecorder-1.0.0.jar` into `<game dir>/mods/`.
3. Launch the Forge 1.12.2 profile, create/join a world.
4. Press **F9** -> **Start Recording**. Move around, press F5 (it stays first person).
5. Press **F9** -> **Stop Recording**. Watch chat for "Recording saved: ...".
6. Open `<game dir>/recordings/` - the `.mp4` should play in any video player.
7. F9 -> **Recordings...** to Export (copy to `recordings/exported/`) or Delete.

If the chat says "No loopback audio device found", the video still records; install
BlackHole / enable Stereo Mix to get game audio.

## Configuration

`config/gamerecorder.cfg`:

| Key | Default | Meaning |
|---|---|---|
| video.width / height | 1280 / 720 | Capture size |
| video.fps | 60 | CFR frame rate |
| video.bitrateKbps | 8000 | Bitrate for hardware encoders |
| video.encoder | auto | auto / libx264 / h264_videotoolbox / h264_nvenc / h264_qsv |
| video.recordMode | events | events (.mcpr replay) / screen (MP4 + audio) / both |
| video.autoRecord | true | screen mode: start recording on world join |
| audio.audioDevice | auto | auto / none / device name substring |
| video.chatFilter | player | all / player / mine / none (chat shown in recordings) |
| advanced.ffmpegPath | ffmpeg | ffmpeg executable |
| advanced.keepIntermediate | false | Keep temp video/audio after export |

## Troubleshooting

- "OpenGL frame capture keeps failing" - the mod first tries the fast GPU blit,
  automatically falls back to a direct readback, and only gives up if both fail.
  The chat message now includes the exact GL/Java reason; please report it together
  with `logs/latest.log`.
- No audio in the MP4 - no loopback device was selected, or the game is not routed
  into it. The chat now warns "Audio is silent" after 10 s; check the Multi-Output
  routing above. A silent WAV is still a valid recording - only the audio is missing.
- The recording is silent but saving works - the WAV was empty; check that the
  loopback device is actually receiving Minecraft's output.

## Limitations

- Automatic in-mod rendering of a `.mcpr` to MP4 is NOT implemented - that needs a
  replay playback engine (ReplayMod-scale). Use the screen mode for a direct MP4, or
  render the replay with ReplayMod and press Mux Audio.
- Event recordings (`.mcpr`) need ReplayMod for playback/rendering. The `.mcpr` itself has
  no audio - the game audio is a separate `.wav` sidecar, muxed after rendering.
- Event capture starts at connection time; starting it mid-world is impossible because the
  initial world state would be missing.
- The recording player's own action packets are not synthesized yet, so ReplayMod may not
  show your player entity perfectly.
- Screen recordings are always final MP4s; "Export" copies the file, it does not transcode.
- If the game is force-quit mid-recording, the temporary files stay in
  `recordings/.tmp-*` and the WAV is recoverable but the MP4 is not finalized.
- WAV is limited to ~4 GB (about 6 hours of 48 kHz stereo PCM).
