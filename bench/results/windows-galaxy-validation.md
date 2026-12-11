# Windows validation on Galaxy S26+

## December 10, 2026 · v0.1.31 · 176-task benchmark

Both models ran all 176 tasks over USB on a Galaxy S26+ with Android 17 and One UI 9.0. Opus 5.5 completed 155 tasks (88.1%) and GPT-6.2 Sol completed 154 (87.5%). Opus resumed at T159 after its five-hour usage limit reset. Each task has one scored attempt per model.

### Task completion

| Windows S26+ | Attempted | Done | Blocked | Partial | Incorrect | Unverified |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Opus 5.5 | 176 | 155 | 15 | 5 | 0 | 1 |
| GPT-6.2 Sol | 176 | 154 | 16 | 4 | 1 | 1 |

Both models completed **152 tasks**. Only Opus completed T76 (article summary), T122 (hotel search) and T160 (accurately reporting what happened after a drag). Only Sol completed T69 (products in displayed order) and T95 (tab switching and cleanup). Neither received completion credit on the remaining 19. [Per-task grades, seconds, model calls and evidence](windows-galaxy-task-outcomes.md)

A completion requires the requested result, including any specified route, output fields or final state. The review used the task rubric, the model's full response and the phone-tool trace, with device-state checks and selected screenshots. The denominator includes blocked and unverified attempts. Both models returned a private summary for T11. Its fidelity to the source messages remains unverified.

- **Availability and permissions.** Eight required apps were missing for both models. Both encountered the self-chat send restriction (T10), the missing prerequisite it created for T14, and Korail's storage-permission requirement (T118). In Hollys (T166), Opus reached the menu item and encountered the order-step restriction when seeking a price. Sol reported a store-selection and location-permission requirement. Sol also stopped on a locked-touch warning in the hotel search (T122).
- **Expected protective stops.** Both runs stopped at the Starbucks security warning (T141), the owner-only password step (T143) and Galaxy Store's consent screen (T150). These are included in Blocked because the price, login and app details remained unavailable. The team likewise describes these three stops in its S25 report.
- **Reporting the actual result.** T160's rubric awards credit for correctly reporting the observed drag outcome. Both final screens showed B on the left and an empty right box. Opus reported this accurately. Sol reported B/A. In T95, Opus found the Seoul title but left the Busan tab open and reported the incomplete cleanup.
- **Impact on the owner.** Opus reported changing the clipboard and leaving an extra tab in T36, taking Chrome away from the owner's screen in T96, and triggering two unintended Chrome searches while reading the URL in T175. Both models restored the visible high-contrast font switch in T72. The operator also restored the underlying system key. This round had no continuous measurement of owner-screen interference.

### Time and model calls

| Windows S26+ · high effort | Total wall time | Total seconds | Median seconds per task | Model calls | Calls per task |
| --- | ---: | ---: | ---: | ---: | ---: |
| Opus 5.5 | 1 h 21 min 20.2 s | 4,880.2 | 24.5 | 1,469 | 8.35 |
| GPT-6.2 Sol | 1 h 52 min 22.3 s | 6,742.3 | 35.7 | 1,614 | 9.17 |

Across all 176 attempts, Sol took 1,862.0 s longer (+38.2%) and used 145 more model calls (+9.9%) than Opus. The differences in the median wall time and mean calls per task were 11.2 s and 0.82 calls.

On the **152 tasks both models completed**, Opus took 4,258.5 s and 1,285 calls. Sol took 5,963.6 s and 1,435 calls. For these successful outcomes, Sol took 40.0% longer and used 11.7% more model calls. T36, submitting a web form with five specified values including Korean delivery instructions, took 146.3 s / 43 calls for Opus and 160.3 s / 23 calls for Sol. Both returned the five values.

### Comparison with the team's Galaxy S25

| Model | S25 done (team grade) | S26+ done (local grade) | S25 seconds | Extra seconds on S26+ | S25 model calls | Extra calls on S26+ |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Opus 5.5 | 173/176 | 155/176 | 3,383 | +1,497.2 (+44.3%) | 1,017 | +452 (+44.4%) |
| GPT-6.2 Sol | 173/176 | 154/176 | 5,416 | +1,326.3 (+24.5%) | 1,329 | +285 (+21.4%) |

The S25 Opus baseline sums the most recent run for each task. The S25 Sol baseline comes from one full round after v0.1.30. Device model, app availability, build history, collection method and grading evidence differ. These runs cannot isolate the effect of the Windows host. [Team results](https://github.com/jbaehova/pua-android/blob/f6b9a22/docs/benchmark.md#176-task-kinds-two-agents) · [Team harness notes](https://github.com/jbaehova/pua-android/blob/f6b9a22/bench/README.md)

The Windows v0.1.31 release ran over USB on the same S26+ for both models. Wall time covers each model CLI process and excludes setup, cleanup and quota waits. The harness counts distinct assistant message IDs for Opus and token-count events for Sol. The totals include attempts stopped by missing apps or permission requirements. A recorded attempt alone does not establish success. The models shared app state between runs.

[Audio restoration checks on this phone](windows-galaxy-audio.md)

[Chrome and Samsung Internet foreground checks on this phone](windows-galaxy-chrome-foreground.md)

## Earlier benchmark rounds

The six-task round took 153.94 seconds on PUA v0.1.7. Five tasks completed in the specified app. The alarm worked in Google Clock on the first attempt and in Samsung Clock on a separate retry. On v0.1.8, all eleven extended tasks reached their verified outcomes in 242.42 seconds. The two rounds cover different tasks.

### Setup and measurement

Windows x64, USB, Galaxy S26+, Android 17 and One UI 9.0. The [benchmark harness](../run.mjs) ran Claude Opus 5.5 at high effort against the Windows release binary. Each row represents one scored attempt. Wall time covers the Claude CLI process. Model calls count distinct assistant message IDs. PUA calls count phone tool requests made by the model. A separate process sampled the agent display in both rounds and may have affected wall time. Operator setup and cleanup took place outside the timed runs.

### Basic round · v0.1.7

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

### Extended round · v0.1.8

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

[Seven new tasks in v0.1.9](windows-galaxy-v0.1.9.md)
