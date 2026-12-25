# How pua-android is built

One phone, a growing list of tasks, and every failure read. This page tells how the project got to where it is and
why it works the way it does. [CHANGELOG.md](../CHANGELOG.md) has the same history release by release.

## The problem

Tools that let an agent drive a phone already existed when this started. Two of them were measured on six everyday
tasks on a Galaxy S25 (an alarm, a timer, dark mode, a note in Korean, a calendar event, a calculation). Both got the
tasks done, and both did it on the owner's own screen: for the three to four minutes the six tasks took, the phone
belonged to the agent. Each took around 230 seconds and between 1.8 and 5 million input tokens.

That is fine for a test device on a desk. It is not fine for the phone in your hand, which is the one with your
apps, your accounts and your chats on it, and so the one an agent can do something useful with.

## The idea

Android can show apps on more than one display. pua-android gives the agent a display of its own that no screen is
attached to, and starts the agent's apps there, muted. A small helper is pushed over adb and runs under the shell
user, the same way `adb shell` does: there is no app to install and no accessibility service to switch on, so the
ones you already use keep running. The helper reads the screens, sends touches and keys, and exits when the session
ends.

That helper is not the phone's stock tools in a row. It is a server written for this, and so is the binary that
talks to it: adb is only the cable between them. [Built, not wrapped](how-it-works.md#built-not-wrapped) names the
parts.

An early version (v0.1.4) did the six tasks in 73 to 80 seconds with about 0.2 million input tokens, and the owner's screen
did not change in any of 18 runs. Part of that gap is doing less per task: an action answers with only what changed,
several steps go in one call, and an alarm, a timer or a calendar event opens already filled in.
Measured again in December against six other tools, with both agents, it took 67 seconds where the next fastest
took 216 with one agent, and 123 against 247 with the other ([Benchmark](benchmark.md)).

## The method

The rest of the history is one loop, repeated.

1. Add tasks of a kind the tool has not seen: a web form, a map that only exists as pixels, a list that reorders by
   drag, a shop that must not be bought from, a chat that must only go to the owner.
2. Have a real agent do them on the phone the maintainer uses every day.
3. Read the transcript of every run that failed, took long or needed a screenshot, and find what in the tool made
   the agent stumble.
4. Fix the tool, not the prompt. Add a check that fails without the fix. Release.

Thirty-one releases came out of that loop in the first four days, and the task set grew from 6 to 176 kinds. A full
round of the set is run again from time to time to see that nothing got worse.

## What the phone taught

Most of what makes the tool work was not designed up front. It was found.

- **A return value is not a result.** Some containers accept a scroll and move nothing. The tool now checks that
  the screen changed before it says so (v0.1.13).
- **A swipe back up can reload the page.** At the top of a web page that gesture is "pull to refresh", which reloads
  the page and whatever was typed into it. The tool never swipes up to scroll now (v0.1.15).
- **Some screens never settle.** A stopwatch or a ticking page was waited on until a timeout. The tool learned to
  tell ticking from loading, then an animation from ticking (v0.1.8, v0.1.26, v0.1.27).
- **A tap can be eaten by the next touch.** A browser waits after a tap to see whether a second one makes it a
  zoom, and the touch that followed could cancel the first (v0.1.25).
- **Muting has to be undone for real.** Apps the agent had opened stayed silent for their owner, also after a
  restart, because the sound was given back in a way the phone did not honor (v0.1.23). On a phone someone uses,
  that is the kind of bug that ends the trust in a tool.
- **The owner is on the phone too.** When they opened the app the agent was working in, the phone moved it to their
  screen and the tool went on reading it as its own (v0.1.29). Now the agent is told that the owner has it.
- **A ref must follow what it names.** Lists reuse their row views, and a ref that went by the view ended up naming
  another row after a redraw (v0.1.30).
- **Cutting text is not free.** One long text was shown as its first 500 characters. On a page that grows as it is
  scrolled, the agent could not see the paragraphs that arrived, and counted them from screenshots: 127 seconds and
  24 model calls. Listed whole, the same task took 23 seconds and 4 calls (v0.1.30).

The rules that came out of incidents like these are in [CONTRIBUTING.md](../CONTRIBUTING.md).

## A second agent

For the first three days every number came from one agent, which was also the agent the tool was built with. A tool
can end up fitted to the habits of the one agent that tested it, so the whole set was run again through another, which
had never touched it. [Benchmark](benchmark.md) names both.

The first finding came before the first task. The second agent asks its user before every tool that does not say it
only reads, and none of the tools said so: run without a user, every call was cancelled. The three tools that only
look now carry that mark, and [Approvals](quickstart.md#approvals) says how to allow the rest.

Then the tasks. It finished 173 of the 176 and stopped at the other three, the same three where the first agent stops,
because the task has to stop there: an app that closes itself while debugging is on, a privacy notice only the owner
can accept, and a password. It was slower, 31 seconds a task against 19, and nearly all of that is the agent: it made
about as many tool calls and took longer over each model call. Nothing in the set turned out to work for one agent
only.

The same round was the occasion for a second opinion on the code. The second agent was asked to review it for ways an
action could land where the owner did not want it, and it found real ones: a ref read from the owner's screen was
acted on there even when the call was for the agent's screen, a fallback tap skipped the check for payment buttons, a
screenshot could show an app whose text was kept from the agent, and the owner's pause waited behind a running batch.
All of these are fixed in v0.1.31.

## Limits that are part of the design

An agent on your phone can do damage, so some things are refused by the helper on the phone, where the agent cannot
reach them: banking and password apps do not open, payment and booking buttons need you, password fields take no
text, and messages go only to chats you list. These are a seat belt and not a wall: they go by package names and by
what a button says. [Safety and limits](limits.md) says what they cover and what they do not.

## Where it stands

It is tested on one phone, by one person, with two agents. The numbers are small samples. What would help most is
a run on a phone that is not a Galaxy S25: the harness and the smoke check are in [`bench/`](../bench/), and a device
report is welcome also when everything works.
