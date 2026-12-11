# Chrome foreground behavior on Galaxy S26+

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

## Launch and shutdown investigation

In v0.1.31, an ordinary package launch records the app's existing tasks on the owner display and requests a separate task with `NEW_TASK | MULTIPLE_TASK`. PUA can then recognize a task that Android moved from the owner display. Direct URL launches send an `ACTION_VIEW` intent with a browser application ID and skip that block. During shutdown, PUA moves recognized owner tasks back and requests removal of the other tasks on its display. The test did not trace which root task took which shutdown branch. [Launch and task tracking](https://github.com/jbaehova/pua-android/blob/v0.1.31/server/src/dev/pua/server/Displays.java#L511-L580) · [Shutdown](https://github.com/jbaehova/pua-android/blob/v0.1.31/server/src/dev/pua/server/Displays.java#L119-L139)

The v0.1.32 task IDs confirm the display move. The remaining check is whether PUA records that task as borrowed and which shutdown branch handles it. A fix should let the owner continue using the same tab during an agent URL launch, keep it visible through shutdown, and preserve the group when the owner later returns to a background Chrome session.
