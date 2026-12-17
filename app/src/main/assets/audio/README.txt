OFFLINE AUDIO ASSET HANDOFF

Audio is intentionally not synthesized from Android system TTS at runtime.
Place reviewed, licensed audio files at the exact paths listed in ../audio_manifest.json.

Required voices:
- en-us: one consistent natural US English voice
- en-uk: one consistent natural UK English voice
- zh: one consistent Mandarin Chinese voice

For each word ID:
- audio/en-us/<wordId>/word.mp3
- audio/en-us/<wordId>/spelling.mp3
- audio/en-uk/<wordId>/word.mp3
- audio/en-uk/<wordId>/spelling.mp3
- audio/zh/<wordId>/meaning.mp3
- audio/en-us/<wordId>/example_<n>.mp3
- audio/en-uk/<wordId>/example_<n>.mp3
- audio/zh/<wordId>/translation_<n>.mp3

After importing assets, run: python tools/audit_audio_assets.py
Do not mark the build as offline-audio-complete unless all required assets exist and have been listened to for pronunciation, clipping, volume, and translation accuracy.
