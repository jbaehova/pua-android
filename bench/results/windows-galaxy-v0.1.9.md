# Windows validation of PUA v0.1.9 on Galaxy S26+

Five of the seven new tasks completed on the first benchmark attempt. T29 subsequently completed with Google Select to Speak enabled. T31 failed in the model-driven run. A separate check using the shipped Windows CLI verified that dragging between two reorder handles moved the city and restored the original order.

## First attempts

Windows x64, USB, Galaxy S26+, Android 17, One UI 9.0. The Windows amd64 release binary matched the published v0.1.9 SHA-256. The [harness](../run.mjs) ran one fresh Claude Opus 5.5 high-effort session per task, on the agent display. The local prompt identified the S26+ and instructed the model to leave unrelated entries alone. T35 also instructed the model to leave an existing running timer alone. Select to Speak was off. Wall time covers the Claude CLI process. Model calls count distinct assistant message IDs. Tool calls count phone tool requests by the model.

| Task | First attempt | Seconds | Model calls | Tool calls |
| --- | --- | ---: | ---: | ---: |
| T29 · Wikipedia site search | Failed. Text went into Chrome's address bar. Later screenshots went blank after the phone locked. | 92.662 | 21 | 33 |
| T30 · Media volume | Passed. The media slider reached half scale and returned to its exact starting value on a second restore attempt. | 30.902 | 9 | 10 |
| T31 · World clock reorder | Failed. The model attempted drags and reported that the order stayed unchanged. | 97.796 | 18 | 18 |
| T32 · Internal storage | Passed. The reported used and total capacity matched both the storage screen and Device Care. | 26.643 | 5 | 4 |
| T33 · Battery | Passed. The percentage and power-saving state matched the device readings. | 5.879 | 2 | 1 |
| T34 · Play Store review | Passed. The model retrieved the listing rating, first review text and review rating. Signal remained uninstalled. | 18.736 | 4 | 3 |
| T35 · Timer fields | Passed. The model entered 1 minute 30 seconds in the Timer tab. The timer counted down and returned to the idle screen after cancellation. | 26.321 | 9 | 9 |
| **Seven attempts** | **5/7** | **298.939** | **68** | **78** |

T29 started unlocked. The other six tasks started with the keyguard showing. Operator setup, cleanup and the following checks are outside the totals.

## Slider, drag and web search checks

- **T30 slider.** The initial media value was 350 on a 0–1500 scale. Setting `50%` reached 750. The first request to restore 350 returned 300 and a later read showed 250. Repeating the request restored 350, which held on reinspection. The independent Android music-stream readings also rose from 4/15 to 8/15 and ended at 4/15. The final speaker fine-volume reading matched the starting value.
- **T31 drag.** A temporary San Francisco entry supplied the task's starting condition. In a separate CLI check, opening the Clock menu's Select mode exposed a reorder handle for each city. A batch `drag` with the Seoul handle as `ref` and the San Francisco handle as `ref2` moved Seoul above San Francisco. A fresh observation confirmed the order. A second handle-to-handle drag restored the full starting order. After removing the temporary entry, reopening World Clock confirmed the original city count and order. This check establishes that the gesture works through the CLI. Reliable model selection of the handles remains open.
- **T29 site search.** A fresh run with the phone unlocked and Select to Speak enabled took **42.329 seconds, 8 model calls and 7 tool calls**. The tool trace showed the query in the Wikipedia search field, the Busan city suggestion and the article's infobox value of 3,285,147 residents (January 2026). Screen lock also differed during the two runs, so this pair cannot isolate the service's effect on latency. See the [T21 accessibility experiment](t21-chrome-accessibility.md) for the separate service toggle test.

After validation, Select to Speak and its shortcut were off. The PUA server and display layer counts were zero and only the main display remained.

## Follow-up · Chrome stayed silent after the session

After the Windows validation runs, Chrome on the main display played video silently while the YouTube app still played sound. The PUA server had exited. Android reported `PLAY_AUDIO: default` for Chrome. For YouTube it reported `No operations.` and `Default mode: allow`. Setting only Chrome's `PLAY_AUDIO` to `allow` restored audible playback, as confirmed by the tester. The device media volume stayed at the same level during recovery.

In [Displays.java](../../server/src/dev/pua/server/Displays.java), `muteForAgent` saves the package's playback mode before setting it to `ignore`. It looks for a line containing `PLAY_AUDIO: <mode>` and otherwise saves the literal `default`. If Chrome initially had no explicit entry, the parser could have missed Android's reported default of `allow` and restored a different mode. Chrome's mode before its first PUA session was never recorded, so this explanation still needs a controlled reproduction.

For the next session, record the playback mode and test audio on the main display before opening a test app on the agent display. Repeat both checks after normal shutdown and after handoff. Cover an app with no explicit entry and one with an explicit playback restriction. A fix should preserve the original playback behavior in both cases.
