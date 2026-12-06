# T21 on Windows with Chrome accessibility

Enabling Google Select to Speak on the Galaxy S26+ exposed the Seoul article's population in PUA's first `open` response. All six benchmark runs reported **9,579,449 residents (Q1 2026)**. Across three runs per condition, mean completion time fell from **28.51 to 8.23 seconds** and mean model calls fell from **8.67 to 2.00**.

## Where the article text became available

Chrome 158.0.8127.107 visibly rendered the article on both the main and agent displays. With Select to Speak off, PUA received a visible web-view container with zero children on both displays. This was already true at the Android accessibility API boundary, before PUA filtered nodes or formatted text.

A temporary instrumented build of the v0.1.8 phone server recorded the nodes visited during the same traversal that produced each snapshot. Each row below used a fresh agent display and the same Seoul article. The counts held at the first open and at follow-up reads one and five seconds later.

| Select to Speak | Chrome nodes visited | Nodes with a web role | Nodes PUA returned | Population in first snapshot |
| --- | ---: | ---: | ---: | --- |
| Off before enabling | 44 | 0 | 12 | Absent |
| On | 954 | 910 | 711 | Present |
| Off after disabling | 44 | 0 | 12 | Absent |

Enabling the service through Android Settings was sufficient on this phone. The test did not invoke read-aloud. This matches a condition in the tested Chromium version under which a tab eligible for accessibility auto-disable can return an empty provider when only UI automation is connected. [Chromium provider logic](https://chromium.googlesource.com/chromium/src/+/refs/tags/158.0.8127.107/content/public/android/java/src/org/chromium/content/browser/accessibility/WebContentsAccessibilityImpl.java#1154)

## Timed benchmark

The timed runs used the stock Windows x64 PUA v0.1.8 binary, USB, Android 17 and One UI 9.0. Each run started a fresh Claude Opus 5.5 session at high effort with the same T21 prompt and Chrome profile. The harness ran the three baseline sessions first and the three enabled sessions later. An independent display sampler ran in both sets. The image column counts screenshots returned to the model.

| Select to Speak | Run | Wall seconds | Model calls | PUA calls | Images returned |
| --- | ---: | ---: | ---: | ---: | ---: |
| Off | 1 | 29.529 | 10 | 12 | 4 |
| Off | 2 | 29.261 | 8 | 8 | 3 |
| Off | 3 | 26.750 | 8 | 8 | 3 |
| On | 1 | 8.011 | 2 | 1 | 0 |
| On | 2 | 8.236 | 2 | 1 | 0 |
| On | 3 | 8.442 | 2 | 1 | 0 |

With Select to Speak on, every run used one `open` call and answered directly from the returned text. Mean wall time dropped by 20.28 seconds (71.1%) and mean model calls by 6.67 (76.9%). The first baseline run started with the phone locked. The other two baseline runs started unlocked and averaged 28.01 seconds and 8 model calls. These measurements cover one task, device and Chrome version.

To repeat the benchmark, use the Windows release binary as the phone MCP command, connect the phone over USB, and run the following from `bench/` three times per condition. Keep the browser profile, prompt and model fixed. Check each first `open` for the population figure, verify the final answer and restore the initial accessibility setting after testing.

```sh
node run.mjs pua-android T21-wiki --model opus --effort high
```

[Windows benchmark setup and scoring](windows-galaxy-validation.md)
