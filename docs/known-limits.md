# Known limits

Tested on one phone so far: a Galaxy S25 with One UI 9 and Android 17. Reports from other models and Android versions are welcome, also when everything works.

## Apps and other tools

- Some banking and payment apps refuse to start while USB or wireless debugging is on. This applies to every adb-based tool, and `doctor` lists the ones it knows about.
- Only one tool can use UI automation on a phone at a time. Stop other phone tools first (`uiautomator`, mobile-mcp, agent-device, Appium, Maestro). `doctor` finds them.
- What the agent searches for goes into your own app histories.

## A locked phone

- A locked phone takes no touches, so gestures by coordinates and drags are refused there, buttons in web pages may not react (Chrome only reacts to a real touch), and a long press goes in a way some apps handle differently.
- Text that has no keys (Korean, emoji) cannot be typed into apps that only accept pasted text, because Android blocks the clipboard on a locked phone.
- Actions on elements of apps, links in web pages (opened by their address) and ASCII text work. pua-android tells the agent when a step could not be done or may not have taken. On the test phone, 8 of 9 tasks passed with the phone asleep and locked; the ninth needed Korean text.
- While the agent works on a locked phone, the lock screen is lit, and on the test phone the PIN prompt came up now and then. Why is not understood yet. Unlock the phone if that bothers you.

## Web pages

- When Chrome handles a web address on the agent screen, it opens a Custom Tab so you can keep using your own Chrome window. For a new tab, the tab switcher, the bookmarks list or Incognito, have the agent open Chrome by name. It can then enter the address in its own browser window.
- Web pages do not say whether their checkboxes and radio buttons are on, and often not what they are called: Chrome only reports that to a screen reader. pua-android tells the agent, which then looks at a screenshot.
- In a drag on a web page, Chrome on Android hands over plain text only. A page that passes anything else with the drag (HTML, for one) gets its drop with that part empty. Seen with the tool's own drags, not compared with a finger.
- Sliders in web pages cannot be set by value, only by a tap at the right point: the browser does not report their range.

## Screens without text

- Screens without an accessibility tree (maps, games, some web views) are read from screenshots, which costs more tokens.
- Opening and closing hours and result cards in Google Maps, among others, carry no text for tools and are read from screenshots.

## Sound

An app is muted while the agent has it open, and gets its sound back when you start using it on your own screen or when the session ends.

## Old versions

- Versions up to v0.1.22 could leave an app silent after the session ended or the phone restarted. If an app is still silent, run `pua-android doctor` to see which apps have an explicit `ignore` or `default` audio setting. Some of these settings may be yours. Current sessions record each setting they change so they can restore its previous value.
- Versions up to v0.1.28 went on listing an app as if it were still on the agent screen after you had opened it yourself. Update if you run one.
