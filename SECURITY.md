# Security

pua-android gives an agent control of a phone, so problems here matter.

## What to report

- A way for an agent to get around the owner limits: opening a blocked app, tapping a payment button, sending in a chat that is not allowed, typing into a password field, or reading a masked one-time code.
- A way for another app on the phone, or another machine on the network, to talk to the phone-side server.
- Anything that leaves the phone-side server, its display or wireless debugging running after a session ends.

## How to report

Please use GitHub's private vulnerability reporting on this repository ("Report a vulnerability" under the Security tab), not a public issue. Include the phone model, Android version, pua-android version and the steps.

## What the limits do not cover

The limits bind the phone tools. An agent that also has a shell on your computer can run `adb` itself or edit the config file. Give such an agent only the access you would give a person at your keyboard.

Turn off USB and wireless debugging when you do not use pua-android. `pua-android wifi --off` turns wireless debugging off again.
