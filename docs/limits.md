# Safety and limits

pua-android has no model and no account of its own: it is your agent's eyes and hands on the phone. Know what you are handing over before you connect one.

## Before you connect your phone

- **What the agent reads goes to your agent.** Screen text, and screenshots when the agent asks for one, are sent to your MCP client, which sends them to its model provider like anything else in the conversation. That includes your own screen when the agent reads it, which it is told to do only for what you ask about.
- **The limits are a seat belt, not a wall.** Banking, payment and password apps are blocked by package name, and payment buttons, password fields and sending in chats are caught by what they say on screen. An app that is not on the list, or a button with an unusual label, is not caught. Connect a phone and accounts you would let the agent see.
- **The limits bind the phone tools, not your computer.** An agent that also has a shell on your computer can run `adb` itself or edit the config file. Give such an agent only the access you would give a person at your keyboard.
- **USB debugging has to be on** while you use it, and some banking and payment apps refuse to start while it is. Turn it off when you do not use pua-android.

## What is refused

The limits are enforced by the phone-side server on every tap, text entry and app launch. The agent has no tool to change them.

- **Banking, payment, wallet, password and authenticator apps are blocked.** The agent cannot open them, and their screens show no content.
- **Payment, order, booking and transfer buttons need you.** Buying, booking a ticket or a room, calling a taxi: the agent is told to ask you. This also holds for taps by coordinates.
- **Messages go only to chats you allow.** Send buttons and Enter in messaging apps work only in chats you list. The chat is told by the name in its title row, so list a name no other chat of yours has. This covers the chat apps pua-android knows and the ones you add: mail apps and chats on web pages are not covered.
- **Password fields refuse text**, and one-time codes are masked when the screen is read.

## The config file

The limits are read from a config file on the computer: `~/.config/pua-android/config.json` on macOS and Linux, `%AppData%\pua-android\config.json` on Windows, or the path in `PUA_ANDROID_CONFIG`.

```json
{
  "allowSendIn": ["My Chatroom"],
  "messagingApps": ["com.example.chat"],
  "allowApps": [],
  "blockApps": ["com.example.app"],
  "allowRisky": false
}
```

| Key | Meaning |
| --- | --- |
| `allowSendIn` | Chat titles where the agent may send messages. Empty by default, so it can send nowhere |
| `messagingApps` | More packages to treat as messaging apps, where Send and Enter need an allowed chat |
| `allowApps` | Packages to take off the built-in blocked list |
| `blockApps` | More packages to block |
| `allowRisky` | `true` lets the agent tap payment, order and transfer buttons. Leave it `false` unless you mean it |

`pua-android doctor` shows the limits in effect.

## Stopping it

`pua-android pause` stops the agent from acting at once: the running step ends and the next is refused. `pua-android stop` ends the session and removes the agent screen. Both are in [Daily use](usage.md).

Found a way around a limit? [SECURITY.md](../SECURITY.md) says how to report it.
