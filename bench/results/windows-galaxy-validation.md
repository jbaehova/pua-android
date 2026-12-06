# Windows validation on Galaxy S26+

The six-task round took 153.94 seconds on PUA v0.1.7. Five tasks completed in the specified app. The alarm worked in Google Clock on the first attempt and in Samsung Clock on a separate retry. On v0.1.8, all eleven extended tasks reached their verified outcomes in 242.42 seconds. The two rounds cover different tasks.

## Setup and measurement

Windows x64, USB, Galaxy S26+, Android 17 and One UI 9.0. The [benchmark harness](../run.mjs) ran Claude Opus 5.5 at high effort against the Windows release binary. Each row represents one scored attempt. Wall time covers the Claude CLI process. Model calls count distinct assistant message IDs. PUA calls count phone tool requests made by the model. A separate process sampled the agent display in both rounds and may have affected wall time. Operator setup and cleanup took place outside the timed runs.

## Basic round · v0.1.7

| Task | Verified outcome | Seconds | Model calls | PUA calls |
| --- | --- | ---: | ---: | ---: |
| T1 · Weekday alarm | The weekday alarm was enabled in Google Clock. The task specifies Samsung Clock. | 22.56 | 4 | 3 |
| T2 · Timer | The three-minute timer started and was cancelled. | 32.89 | 8 | 7 |
| T3 · Dark mode | The system switched to dark mode and back. | 10.23 | 4 | 3 |
| T4 · Keep checklist | The saved checklist contained all three requested items, each unchecked. | 16.94 | 7 | 6 |
| T5 · Calendar | The saved event matched all requested fields in Google Calendar. | 45.42 | 18 | 18 |
| T6 · Calculator | Samsung Calculator displayed 32,200. | 25.90 | 4 | 3 |
| **Six initial attempts** | **5/6 in the specified app** | **153.94** | **45** | **40** |

The separate T1 retry explicitly named Samsung Clock and succeeded in 35.07 seconds, with 10 model calls and 10 PUA calls. Each alarm used a unique test label. For T5 the prompt used the benchmark's explicit date to resolve a conflicting relative date.

After T2's app chooser opened Settings, Android released the virtual display. A later check found that WindowManager still listed the display and SurfaceFlinger retained a PUA layer, even though the PUA server had exited. The device logs showed empty Settings task fragments during teardown. The cause remains unconfirmed.

## Extended round · v0.1.8

| Task | Verified outcome | Seconds | Model calls | PUA calls |
| --- | --- | ---: | ---: | ---: |
| T18 · Software information | Read the One UI and Android versions. | 33.98 | 7 | 7 |
| T19 · World clock | Added the target city, read its time and removed it. | 22.14 | 8 | 8 |
| T20 · Unit conversion | Converted five miles to 8.04672 km. | 15.43 | 6 | 5 |
| T21 · Wikipedia | Read the city population from the Seoul article. | 43.08 | 13 | 12 |
| T22 · Eye comfort | Switched the feature on, verified it and switched it off. | 13.40 | 6 | 5 |
| T23 · Stopwatch | Started, stopped and reset the stopwatch. | 16.19 | 5 | 4 |
| T24 · Keep deletion | Created the requested Korean note and deleted it. | 19.44 | 8 | 7 |
| T25 · Play Store | Read the requested listing's rating and download count. | 17.15 | 5 | 5 |
| T26 · Font settings | Read the bold-font toggle state. | 9.44 | 3 | 2 |
| T27 · Wikipedia link | Followed the Han River link and read 508 km from the linked article. | 40.77 | 13 | 17 |
| T28 · Weather | Read the requested next-day forecast. | 11.40 | 5 | 5 |
| **Eleven scored attempts** | **11/11 verified** | **242.42** | **79** | **77** |

For T19, an initial time lookup took 9.23 seconds, 3 model calls and 2 PUA calls. The table counts only the subsequent full add/read/remove test. T19, T22 and T23 had explicit starting-state instructions. T18 and T27 each recovered from one tool error. At the end of this round, only the main display remained and the PUA process and layer counts were both zero.

The 43.08-second T21 result is from this extended round. A separate six-run experiment measured how Chrome accessibility affected T21 latency and model calls. [T21 experiment](t21-chrome-accessibility.md)
