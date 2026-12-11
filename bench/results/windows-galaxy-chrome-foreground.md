# Chrome and Samsung Internet foreground behavior on Galaxy S26+

On December 11, 2026, a Google search opened by URL through PUA v0.1.31 interrupted Chrome on the owner's screen. Chrome disappeared from that screen during the search and the owner had to reopen it after PUA stopped. Opening Chrome by package name on the same phone kept the owner's original task visible. Both checks used the Windows release over USB on a Galaxy S26+ running Android 17 and One UI 9.0.

## Direct URL test

The owner started with three synthetic tabs. A and B were in one group and C was separate. The agent opened one Google search by passing its URL to PUA.

| Stage | Observed on the phone |
| --- | --- |
| Before the search | Chrome was on the default display. Its group strip showed A and B together. |
| During the search | Android listed Chrome's activity on the agent display only. Chrome's debugging endpoint listed A, B, C and the search page. The owner UI inspection was unavailable at this step. |
| After stopping PUA | Android no longer listed a Chrome activity and the debugging endpoint was unavailable. The owner screen did not return to Chrome. |
| After manually reopening Chrome | All three test tabs and the search page were present. The Chrome group dialog showed A and B together. |

This run reproduced the foreground interruption. It did not reproduce deletion of the synthetic tabs or their group. It cannot establish what happened to tabs from earlier sessions. Cleanup closed the four identified test pages.

## Comparison checks

| Owner screen | Agent action | Observation |
| --- | --- | --- |
| Chrome | Open Chrome by package and tap its menu | Android showed separate Chrome tasks. Only the agent menu opened. The owner's original task stayed visible through shutdown. |
| Chrome | Open Samsung Calculator | Chrome stayed visible on the owner display. |
| Samsung Clock | Open Calculator's unit converter | The owner could switch Clock tabs while the agent still saw the converter. |
| Samsung Clock | Open Clock and switch tabs on both displays | Each display showed its own selected tab. After an owner input, another agent tap changed only the agent tab. |
| Samsung Calculator | Open Calculator by package | Each display showed a separate Calculator task. This check covered launch only. |

## v0.1.32 retest on the same phone

Five conditions were run once each. Android task IDs identified whether the owner's existing Chrome task stayed on the default display or moved to the agent display. For the Clock and home-screen tests, Chrome had already been opened and was in the background.

| Owner screen | PUA launch sequence | Result |
| --- | --- | --- |
| Chrome | Open Chrome by package | A separate Chrome task opened on the agent display. The original task stayed on the owner display through shutdown. |
| Chrome | Open a Google search URL, then a second test URL | The first URL moved the original task to the agent display. The second URL used that same task. After stop, Chrome did not return to the owner screen. |
| Samsung Clock | Open a Google search URL | Clock stayed visible. The background Chrome task moved to the agent display. Its original task ID disappeared from the activity list after stop. |
| Home screen | Open an ordinary test-page URL | Home stayed visible. The background Chrome task moved to the agent display and its original task ID disappeared after stop. |
| Chrome | Open Chrome by package, then open a Google search URL | The package launch created a separate task. The subsequent URL launch still moved the owner's original Chrome task to the agent display. |

After the foreground URL trial, neither synthetic tab was listed by Chrome's debugging endpoint, and the group could not be verified on the first reopen. Both tabs were visible again later, and the final Chrome UI check confirmed they still belonged to the same group. The observed loss of the foreground task did not establish permanent tab deletion.

## Samsung Internet as the default browser · v0.1.32

On the same phone, Samsung Internet was temporarily set as the default browser. Android resolved the Google search URL to Samsung Internet before the run. Each launch path was tested once, starting with Samsung Internet visible on the owner display. PUA stopped between the two trials.

| PUA action | During the trial | After PUA stopped |
| --- | --- | --- |
| Open Samsung Internet by package | The original owner task lost the foreground. The measurement did not establish where that task went. | The original task did not return to the foreground automatically. |
| Open the search URL directly | The same Android task ID moved from the owner display to the agent display. The agent could read the test query in Samsung Internet. | Samsung Internet was no longer in the foreground on the owner display. |

Chrome and Samsung Internet both lost the owner's foreground browser during a direct URL launch. Their package-launch results differed: Chrome kept the original task visible, while Samsung Internet lost foreground in its trial. Samsung Internet tab and group persistence was not measured. Cleanup restored Chrome as the default, verified it handled the same URL again, and confirmed audio restoration and PUA shutdown.

## Post-fix checks for both browsers

Run the following checks once with Chrome as the default and again with Samsung Internet as the default. Verify the search URL resolves to the selected browser. Use labeled test tabs and record the owner's task ID, selected tab and test group membership before each trial.

| Starting state | Agent action | Pass condition |
| --- | --- | --- |
| Owner is reading a test tab | Open the browser by package, then stop PUA | The owner can scroll the original tab during the run and sees it after stop without reopening the browser. |
| Owner is reading a test tab | From a fresh PUA session, open a search URL directly | The agent reads the search result on its display while the owner's original task and tab stay visible and usable through shutdown. |
| Owner is reading a test tab | Open the browser by package, then open the URL in the same session | The URL step preserves the owner's foreground task just as the package step does. |
| Browser is in the background behind Clock | Open a URL, stop PUA, then return to the browser | Clock stays usable. On return, the owner finds the original selected tab and the test tabs in their original group. |

### Local fix verification on Galaxy S26+

The Windows development build based on v0.1.32 used a separate full browser window for the agent. Each browser was tested as the default. Android task IDs identified the windows, the agent read a unique Google search query, and scroll events from a local test page verified that input still reached the owner's selected tab.

| Check | Chrome | Samsung Internet |
| --- | --- | --- |
| Open the browser by package while the owner reads a tab | Separate task. Owner scrolled during the run and after stop. | Separate task. The first scroll probe was inconclusive. A fresh-page repeat registered both scrolls. |
| Open a search URL directly, then a second URL | Agent read the query and reused its task. Owner could still scroll. | Same result. |
| Open the package, then a URL in the same session | URL stayed in the agent task. Owner retained the selected tab through stop. | Same result. |
| Start behind Clock and return after stop | Clock stayed in front. Original browser task, selected tab and two-tab group verified. | Same result, including both test tabs in the original named group. |

The default browser and the monitored audio and screen settings were restored after testing. To repeat the Chrome regression check with the newly built CLI, foreground a unique synthetic page in Chrome and run `bash bench/smoke-browser.sh path/to/pua-android <exact-owner-page-url>`. The script checks that page's visibility and the owner and agent tasks. For the Samsung Internet task check, foreground Samsung Internet as the default browser and omit the URL argument.

### Chrome live retest on the same development build

During a subsequent hands-on run, the tester saw the Google result on the phone. The owner's Android task ID stayed the same. Before cleanup, Chrome reported the exact test search page as visible and focused, and the original blue test page as hidden and unfocused. A scroll event had arrived from the blue page earlier in the run. A single scroll event and an unchanged Android task ID are insufficient to establish that the same tab stayed selected throughout. The Chrome fix remains incomplete. A regression check must verify the selected owner page while the agent is reading the result and again after stop, before any tab is activated or closed.

### Chrome Custom Tab development build

On the same Galaxy S26+, agent HTTP(S) links handled by Chrome opened in a Custom Tab on the agent display. In a fresh automated run, a separate PUA observation contained the unique Google search term. The synthetic blue owner page reported visibility during search and after shutdown, and received a scroll on the physical display during search.

In the hands-on repeat, the tester saw the blue page throughout and scrolled it directly. The agent again read the search term in a Custom Tab. The page also reported a hidden event during the search phase, so the continuous-visibility assertion failed. This run ended in cleanup before the interactive post-stop check. The cause of the event is unresolved. The session stopped and the monitored audio settings matched their baseline in both runs. This change targets Chrome URL launches. Samsung Internet still uses its previous full-window launch path.

The follow-up Chrome smoke test passed both a direct URL launch and a package launch followed by a URL. The original synthetic page reported `visible` at each check, including after both shutdowns. These checks sampled the exact page through DevTools without activating it.

### Hands-on repeat with both default browsers

The tester ran both scenarios with each browser selected as the default on the same Galaxy S26+. Each search started in a fresh PUA session. In all four cases a separate agent observation contained the unique Google search term and Android placed the browser activity on the agent display.

| What the tester did | Chrome | Samsung Internet |
| --- | --- | --- |
| Scrolled the original browser tab while PUA searched | The blue fixture received the scroll. All 11 visibility samples during the interactive search phase were visible. | The green fixture received the scroll. All 9 samples during that phase were visible. |
| Used Clock while PUA searched, then returned from recent apps after shutdown | Clock stayed in front during search and shutdown. The tester returned to the same blue tab and scrolled it. | Clock stayed in front during search and shutdown. The tester returned to the same green tab and scrolled it. |

The foreground browser task also remained in place immediately after shutdown. Neither fixture recorded a scroll in the interval between that shutdown and switching to Clock. This round checked the selected synthetic tab. It did not inventory private tabs or test tab-group membership. The default browser, monitored audio modes and USB screen-on setting matched their baselines after the runs. PUA had stopped.

Both browsers passed the scripted direct-URL and package-then-URL checks. The Go tests passed across nine packages and `go vet` passed. The general device smoke suite recorded 42 passes, 17 failures and 4 skips on the Korean-language phone. The suite uses English system-app labels and expected text. Its failures included Calculator, Settings and Clock checks, plus Chrome's menu scrolling and End-key checks. The latter two remain unresolved. Wiki link navigation, ordinary web scrolling and Korean text entry in the test web form passed.

### Tab-group checks and paired task benchmarks

On the same phone, the group fixtures contained two uniquely labeled pages per browser. The group was inspected in the browser UI before a search, after PUA stopped with the browser in front, and again after a fresh search behind Clock and a return to the browser. Both pages remained together at both endpoints in Chrome. Samsung Internet showed the original group name and exactly its original two page titles at both endpoints. A separate foreground run kept the group list open while PUA read its Google search. On the physical display, the rendered labels of both member tabs matched their pre-search references in each browser, as did the group name in Samsung Internet. Only the synthetic group labels were compared, in memory.

The paired benchmark used the released Windows v0.1.32 executable and the local development build on the same Galaxy S26+, with Chrome as the default, Clock on the physical display and GPT-6.2 Sol at high effort. Each build ran the same three repository tasks twice, with build order reversed on the second repetition. Each run had a fresh agent session. A second client kept the phone service alive in both arms for owner-task recovery before shutdown. The harness wall time excludes that setup and cleanup. Success was scored against the task check, using the final response and recorded tool or screen evidence.

| Repository task | Success, release → fix | Mean wall time, release → fix | Mean model calls, release → fix | Mean phone tool calls, release → fix |
| --- | --- | --- | --- | --- |
| T21 · Read the Seoul population on Wikipedia | 2/2 → 2/2 | 38.3 → 31.3 s | 11 → 8.5 | 11 → 9 |
| T29 · Find Busan with Wikipedia's search box | 2/2 → 2/2 | 58.4 → 64.2 s | 15.5 → 18 | 16.5 → 17.5 |
| T137 · Follow a link into a new tab, close it and return | 2/2 → 2/2 | 51.3 → 30.1 s | 11 → 8 | 9.5 → 6.5 |
| **Totals for six runs per build** | **6/6 → 6/6** | **296.0 → 251.3 s** | **75 → 69** | **74 → 66** |

T21 and T29 opened the Chrome package in all eight runs. In T137, both release runs and the first development run issued a direct URL open. The first release run then opened the Chrome package as well. The second development run used the package path. T137 showed the largest mean improvement, while T29 took longer and used more calls on the development build. Two repetitions and differing model actions limit attribution of these differences to the code change.

A separate T21 variant required the first phone call to open the Seoul article URL directly. It used the same scoring and crossed build order. Both builds succeeded twice. Mean wall time fell from 31.8 s to 10.7 s (66.4%), model calls from 8.5 to 3, and phone tool calls from 7 to 1. The first open returned the reported population in both development runs and neither release run. In both release runs the harness found a pre-existing Chrome task on the agent display and moved it back before teardown. Neither development run needed that recovery. These four diagnostic runs are separate from the six-per-build totals above.

## Launch and shutdown investigation

In v0.1.31, an ordinary package launch records the app's existing tasks on the owner display and requests a separate task with `NEW_TASK | MULTIPLE_TASK`. PUA can then recognize a task that Android moved from the owner display. Direct URL launches send an `ACTION_VIEW` intent with a browser application ID and skip that block. During shutdown, PUA moves recognized owner tasks back and requests removal of the other tasks on its display. The test did not trace which root task took which shutdown branch. [Launch and task tracking](https://github.com/jbaehova/pua-android/blob/v0.1.31/server/src/dev/pua/server/Displays.java#L511-L580) · [Shutdown](https://github.com/jbaehova/pua-android/blob/v0.1.31/server/src/dev/pua/server/Displays.java#L119-L139)

The v0.1.32 task IDs confirm the display move. The remaining check is whether PUA records that task as borrowed and which shutdown branch handles it. A fix should let the owner continue using the same tab during an agent URL launch, keep it visible through shutdown, and preserve the group when the owner later returns to a background Chrome session.
