#!/usr/bin/env bash
# Only one program can use UI automation on a phone at a time, and the other tools keep theirs after a run:
# mobile-mcp's helper stays on the phone for half an hour, Maestro's and Appium's drivers stay until they are
# stopped, and some keep a background process on this computer. With them there, pua-android's CLI (which the
# cleanup uses) and the next tool cannot connect, and a test alarm stayed on the phone once.
# The brackets keep pkill from matching the shell that runs this very line, which it would end before the rest.
adb shell 'for p in dev.mobile.maestro dev.mobile.maestro.test io.appium.uiautomator2.server io.appium.uiautomator2.server.test; do am force-stop $p; done;
  pkill -f "[c]om.mobilenext.mobilecli.DeviceServer"' > /dev/null 2>&1
pkill -f 'mobilecli-[a-z0-9-]* daemon' > /dev/null 2>&1
pkill -f 'node_modules/agent-device/dist' > /dev/null 2>&1
exit 0
