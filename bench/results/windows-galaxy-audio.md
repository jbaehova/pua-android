# Audio restoration on Windows and Galaxy S26+

## v0.1.9 · Chrome stayed silent after the session

After the Windows validation runs, Chrome on the main display played video silently while the YouTube app still played sound. The PUA server had exited. Android reported `PLAY_AUDIO: default` for Chrome. For YouTube it reported `No operations.` and `Default mode: allow`. Setting only Chrome's `PLAY_AUDIO` to `allow` restored audible playback, as confirmed by the tester. The device media volume stayed at the same level during recovery.

In [Displays.java at v0.1.9](https://github.com/jbaehova/pua-android/blob/v0.1.9/server/src/dev/pua/server/Displays.java), `muteForAgent` saves the package's playback mode before setting it to `ignore`. It looks for a line containing `PLAY_AUDIO: <mode>` and otherwise saves the literal `default`. If Chrome initially had no explicit entry, the parser could have missed Android's reported default of `allow` and restored a different mode. Chrome's mode before its first PUA session was never recorded, so this explanation still needs a controlled reproduction.

The proposed retest was to record the playback mode and test audio on the main display before opening a test app on the agent display. The plan called for checking normal shutdown and handoff, covering an app with no explicit entry and one with an explicit playback restriction. A fix should preserve the original playback behavior in both cases.

## v0.1.31 · December 10, 2026 · Normal shutdown

On the same Windows host and Galaxy S26+, the tester heard audio from a Chrome video and paused it. Chrome started with an explicit `PLAY_AUDIO` mode of `allow`. Opening a test URL on the agent display changed that mode to `ignore`. After `pua-android stop`, Chrome returned to `allow` automatically. The tester resumed the same video on the main display and heard it again. Media volume stayed at its pre-test level. The server and agent display were gone. This run covered normal shutdown from an explicit allow state. Handoff and recovery after an interrupted session remain untested on this phone.

The test opened only Chrome. Before launch, 11 other packages had explicit package-level playback settings: two were `ignore` and nine were `default`. After shutdown, all 11 read `allow`. The tester's original per-package modes were reapplied and the full set was verified against the pre-test snapshot. Why those packages originally had those settings is unknown.

In [the v0.1.31 shutdown code](https://github.com/jbaehova/pua-android/blob/v0.1.31/server/src/dev/pua/server/Displays.java#L391-L415), `restoreAudio()` restores recorded packages, then `unmuteEverything()` also queries all packages with either mode and sets them to `allow`. A regression test should start with a playback restriction on a second app, open only Chrome, and verify that both apps keep their original modes after shutdown.
