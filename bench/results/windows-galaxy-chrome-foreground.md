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

## What to verify next

In v0.1.31, an ordinary package launch records the app's existing tasks on the owner display and requests a separate task with `NEW_TASK | MULTIPLE_TASK`. PUA can then recognize a task that Android moved from the owner display. Direct URL launches send an `ACTION_VIEW` intent with a browser application ID and skip that block. During shutdown, PUA moves recognized owner tasks back and requests removal of the other tasks on its display. The test did not trace which root task took which shutdown branch. [Launch and task tracking](https://github.com/jbaehova/pua-android/blob/v0.1.31/server/src/dev/pua/server/Displays.java#L511-L580) · [Shutdown](https://github.com/jbaehova/pua-android/blob/v0.1.31/server/src/dev/pua/server/Displays.java#L119-L139)

Repeat both launch paths from the same synthetic group with Chrome foregrounded. Track the owner's original root task and display before launch, during navigation and at shutdown, including whether PUA records it as borrowed. Check that the owner can continue using the same tab during the search, that it remains visible after stop without a manual reopen, and that the test tabs retain their group membership.
