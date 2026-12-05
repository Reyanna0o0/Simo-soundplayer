# Playback regression UI checks

Use an isolated iPhone simulator, never a device or simulator containing a real library. Install a Debug build of `io.github.gloriaguuuu.simo` first. These tests generate/import sample media and save a one-second CAF clip.

The clip destination fixture is a clip collection named `试听回归合集`. Create it through the app before running the tests (or insert it into `playlist_group` in this isolated simulator's database while the app is stopped). The resume test uses `-seedLibrary`; subsequent tests reuse that sample library.

```sh
xcodebuild test -project tests/PlaybackUI/Runner.xcodeproj -scheme FeatureChecks \
  -destination 'id=YOUR_DEDICATED_SIMULATOR_UDID' \
  -derivedDataPath .build-support/PlaybackUI \
  -resultBundlePath .build-support/playback-regression.xcresult \
  CODE_SIGNING_ALLOWED=NO
```

Coverage: relaunch/resume with compact subtitles; five menu/edit/return cycles during playback; millisecond wheels and independent ±0.1/±0.5 second edits; two previews ending exactly at the original track's tail without advancing the queue; choosing a different collection and saving the excerpt.

For audio interruption integration checks, launch the Debug app on the same isolated simulator with `-checkPlaybackRecovery`. The probe creates temporary audio, posts interruption notifications through the production observer, checks real audio progress, tests a missing interruption-ended event and a temporarily unavailable source, then writes `Documents/playback-recovery-checks.json`. This is a simulation, not real-call or Bluetooth acceptance. The probe and its launch entry are excluded from Release builds.
