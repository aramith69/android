# ShadowAmp

A classic-style music player for Android with a DJ look: neon cyan and magenta on black.

- **Player:** LCD display with time (tap it for time remaining), live spectrum visualiser, scrolling title,
  bitrate / sample rate / stereo, seek, volume, balance, previous / play / pause / stop / next, shuffle, repeat (all / one / off)
- **Playlist editor:** search, select, remove, select all, sort, randomise, save as .m3u (double-tap or hold a track to play it)
- **Equalizer:** 10 bands (60 Hz to 16 kHz) plus preamp, on/off, AUTO (pulls the preamp down so boosted bands don't clip),
  9 presets, fade between tracks, replay gain
- **Library:** pick any folders on your phone or SD card, switch them on/off, include subfolders, skip clips under 30 seconds
- Plays in the background with notification and lock-screen controls; pauses when headphones are unplugged

Built by GitHub Actions (`.github/workflows/shadowamp.yml`) whenever this folder changes: the APK is attached to a "ShadowAmp build" release.
