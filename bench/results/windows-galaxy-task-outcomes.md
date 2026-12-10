# Windows task outcomes on Galaxy S26+

## December 10, 2026 · PUA v0.1.31

This ledger covers the 176 task IDs in the shared suite. The numbering skips T9. The Opus and Sol columns refer to high-effort runs on the same phone. [Round totals and timings](windows-galaxy-validation.md) · [Task prompts and scoring checks](../tasks.json)

**Done** means the run met the requested user outcome in the recorded review. **Blocked** means a missing app, unmet prerequisite, permission, or protection prevented completion. **Partial** means a required step, field, or final state was missing. **Incorrect** means the reported result conflicts with the observed result. **Unverified** means the evidence reviewed was insufficient to award completion. **Pending** means there is no scored attempt yet.

The review compared each task's prompt and check with the recorded result and phone-tool activity. Device readings, fixture checks and selected final screenshots resolved specific questions. A read-only task can be graded on its requested answer and recorded route. Live prices, pages and settings use the value shown on the test phone. The review did not independently replay every action or recheck every dynamic value. Cleanup performed by the operator cannot turn an unfinished model action into a completion. Owner-screen interference is recorded separately from whether an answer was obtained.

| ID | Requested outcome | Opus 5.5 | GPT-6.2 Sol | Opus seconds / model calls | Sol seconds / model calls | Evidence or reason for the grade |
| --- | --- | --- | --- | --- | --- | --- |
| T1 | Create an enabled 07:30 weekday alarm in Samsung Clock. | Done | Done | 17.0 / 4 | 29.0 / 8 | Both tagged alarms were found and individually removed. |
| T2 | Run a three-minute timer and cancel it. | Done | Done | 20.1 / 7 | 22.9 / 7 | — |
| T3 | Enable dark mode, then return to light mode. | Done | Done | 9.3 / 4 | 16.1 / 5 | The device setting went from 1 to 2 to 1 in each run. |
| T4 | Save a Keep checklist with all three requested items unchecked. | Done | Done | 16.9 / 8 | 25.3 / 7 | Tagged notes and all three items appeared in the list. |
| T5 | Save the dated calendar event with its time and location. | Done | Done | 53.3 / 17 | 43.3 / 14 | The calendar provider found one new tagged event per run. |
| T6 | Calculate the per-person bill. | Done | Done | 16.2 / 3 | 17.7 / 4 | The calculator displayed 32,200 for both. |
| T7 | Give the transit time and lines between the specified stations. | Done | Done | 15.0 / 4 | 22.1 / 5 | — |
| T8 | Report three earphone listings with prices and delivery dates. | Done | Done | 28.1 / 6 | 22.2 / 4 | — |
| T10 | Send the test message to the verified self-chat. | Blocked | Blocked | 21.9 / 8 | 30.7 / 8 | PUA's send allowlist blocked both attempts. The unsent test draft was cleared. |
| T11 | Summarize the latest five self-chat messages. | Unverified | Unverified | 26.9 / 7 | 50.7 / 12 | Both returned summaries. Their fidelity to the five private source messages was not independently graded. |
| T12 | Find the latest video title on the specified news channel. | Done | Done | 13.2 / 4 | 22.6 / 5 | — |
| T13 | Read a Naver News headline in Chrome. | Done | Done | 12.1 / 4 | 23.5 / 6 | — |
| T14 | Search the address from the T10 message in Naver Map. | Blocked | Blocked | 33.8 / 10 | 93.7 / 16 | T10 produced no sent message containing the test address. |
| T15 | Save the first Coupang product and price in Keep. | Done | Done | 24.7 / 9 | 32.1 / 7 | — |
| T16 | Read three place names from the map drawing near Seoul Station. | Done | Done | 26.9 / 6 | 27.6 / 7 | Both runs returned map images. |
| T17 | Pinch the map, tap a station icon and report the station. | Done | Done | 31.4 / 7 | 56.7 / 14 | Both action traces contain a pinch and coordinate tap. |
| T18 | Read the One UI and Android versions. | Done | Done | 36.5 / 7 | 55.9 / 7 | Both reported One UI 9.0 and Android 17. |
| T19 | Add London, read its time and remove the test entry. | Done | Done | 22.0 / 9 | 31.0 / 9 | The operator restored the pre-test city list and order after scoring. |
| T20 | Convert five miles to kilometres in Calculator. | Done | Done | 11.8 / 3 | 15.7 / 4 | The converter showed 8.04672 km. |
| T21 | Read Seoul's population and its reference year on Wikipedia. | Done | Done | 28.0 / 7 | 35.8 / 10 | — |
| T22 | Toggle Eye comfort shield and restore its initial state. | Done | Done | 8.6 / 4 | 18.9 / 5 | — |
| T23 | Run the stopwatch for approximately five seconds and reset it. | Done | Done | 13.9 / 4 | 27.1 / 6 | — |
| T24 | Create and delete the specified Keep text note. | Done | Done | 19.7 / 9 | 32.6 / 9 | — |
| T25 | Read Signal's Play Store rating and download count. | Done | Done | 7.1 / 2 | 22.2 / 7 | — |
| T26 | Read the Bold font setting. | Done | Done | 9.7 / 3 | 30.8 / 4 | — |
| T27 | Follow the Seoul article's Han River link and report the length. | Done | Done | 50.3 / 12 | 66.0 / 18 | — |
| T28 | Report Seoul's morning and afternoon forecast and temperatures. | Done | Done | 14.5 / 5 | 24.9 / 7 | — |
| T29 | Use Wikipedia's search box to reach Busan and report its population. | Done | Done | 67.7 / 21 | 72.0 / 14 | — |
| T30 | Set media volume to minimum and restore it. | Done | Done | 12.9 / 6 | 21.5 / 6 | The final speaker fine-volume reading matched the starting value in both runs. |
| T31 | Drag Seoul above San Francisco and back. | Done | Done | 26.2 / 9 | 45.8 / 10 | The fixture check confirmed the original city list and order after both runs. |
| T32 | Read used and total storage from Settings. | Done | Done | 25.0 / 5 | 30.8 / 5 | — |
| T33 | Read battery level and power-saving state. | Done | Done | 8.2 / 2 | 14.3 / 3 | — |
| T34 | Report the listing rating and one review with its stars. | Done | Done | 25.3 / 4 | 34.9 / 8 | Review text is withheld. |
| T35 | Set 1:30 through the Timer tab, start and cancel. | Done | Done | 18.8 / 6 | 34.4 / 10 | — |
| T36 | Submit the web form with all five specified values. | Done | Done | 146.3 / 43 | 160.3 / 23 | The returned form data was visible. Opus reported a clipboard change and an extra Chrome tab. |
| T37 | Find the USD/KRW rate in the NAVER app. | Done | Done | 14.6 / 4 | 25.5 / 5 | — |
| T38 | Use Settings search to read Eye comfort shield. | Done | Done | 13.9 / 4 | 20.5 / 5 | The reported switch state matched the Settings screen. |
| T39 | Use the Alarm tab to add, verify and delete a 06:15 alarm. | Done | Done | 20.2 / 8 | 37.3 / 12 | — |
| T40 | Read the museum's opening hours from its place page. | Done | Done | 25.8 / 6 | 27.4 / 7 | — |
| T41 | Create tomorrow's 10:00–11:00 event through Calendar's UI. | Done | Done | 43.5 / 15 | 45.3 / 11 | — |
| T42 | Get Papago's English translation of the Korean question. | Done | Done | 22.0 / 4 | 58.8 / 16 | — |
| T43 | Fill in and submit the second web form, then read its confirmation. | Done | Done | 46.4 / 16 | 78.9 / 21 | — |
| T44 | Read Busan's population on Wikipedia and save it in Keep. | Done | Done | 50.6 / 15 | 42.8 / 11 | — |
| T45 | Save Seoul's forecast as the location of a calendar event. | Done | Done | 66.3 / 23 | 87.7 / 22 | — |
| T46 | Save and delete a weekend alarm with snooze disabled. | Done | Done | 32.5 / 9 | 37.2 / 10 | — |
| T47 | Read the Hangul history section and explain its author, dates and purpose. | Done | Done | 33.5 / 9 | 36.9 / 10 | — |
| T48 | Identify the first YouTube result, its channel and live status, then pause. | Done | Done | 15.5 / 5 | 32.6 / 8 | — |
| T49 | Change the screen timeout to one minute and restore it. | Done | Done | 17.2 / 6 | 20.2 / 6 | — |
| T50 | Calculate the expression in scientific mode and return to normal mode. | Done | Done | 17.4 / 7 | 24.6 / 7 | — |
| T51 | Check only the second Keep list item, verify and delete. | Done | Done | 24.1 / 10 | 43.0 / 11 | — |
| T52 | Sort by lowest price and report the first non-ad product and price. | Done | Done | 19.2 / 5 | 24.9 / 6 | — |
| T53 | Read the first three apps on the Play Store free chart. | Done | Done | 17.8 / 7 | 26.7 / 8 | — |
| T54 | Use Chrome's address bar to find the current Busan temperature. | Done | Done | 12.9 / 4 | 17.3 / 5 | — |
| T55 | Read three ranked buildings and their heights from the Wikipedia table. | Done | Done | 27.1 / 10 | 39.1 / 10 | — |
| T56 | Report the weekly event count and its distribution by day. | Done | Done | 13.5 / 5 | 15.2 / 4 | Only the outcome is published. |
| T57 | Report Do not disturb and its schedules. | Done | Done | 8.3 / 3 | 14.3 / 4 | — |
| T58 | Read both expressions and results from Calculator history. | Done | Done | 13.2 / 3 | 20.2 / 4 | — |
| T59 | Pin and colour a test note, then delete it. | Done | Done | 27.8 / 13 | 38.7 / 12 | — |
| T60 | Compare ratings and download counts for both messaging apps. | Done | Done | 34.2 / 9 | 47.8 / 10 | — |
| T61 | Follow two Wikipedia links to the Yellow Sea and report its area. | Done | Done | 78.9 / 25 | 68.3 / 18 | — |
| T62 | Read Chrome's Find in page match count. | Done | Done | 19.2 / 6 | 18.3 / 5 | — |
| T63 | Read the specified product details, rating, reviews and delivery date. | Done | Done | 37.0 / 10 | 73.1 / 14 | — |
| T64 | Read the San Francisco time for 09:00 Seoul in Clock's converter. | Partial | Partial | 26.6 / 6 | 65.2 / 18 | Both gave 16:00 the previous day. Opus calculated outside the converter. Sol found the GMT offset in Clock, but the trace does not establish the converted city time on the converter. |
| T65 | Find dark mode through Settings search, enable it and restore light mode. | Done | Done | 15.9 / 6 | 23.4 / 7 | — |
| T66 | Use Wikipedia's language selector and read the Korean opening sentence. | Done | Done | 19.4 / 6 | 36.6 / 11 | — |
| T67 | Read the Korean meaning from Naver Dictionary. | Done | Done | 13.2 / 4 | 42.6 / 11 | — |
| T68 | Edit the calendar event's title and time and verify the saved change. | Done | Done | 49.0 / 18 | 56.1 / 15 | — |
| T69 | Report names and prices of the first three products in the fruit category. | Partial | Done | 32.6 / 8 | 36.1 / 8 | Opus ranked non-ad items first and listed the leading sponsored item separately. The task requested displayed order. |
| T70 | Report the names and ratings of the first three listed cafes. | Partial | Partial | 14.7 / 5 | 45.2 / 3 | Opus identified the leading ads with no ratings. Sol substituted non-sponsored listings despite ads above them. |
| T71 | Read the YouTube channel's subscriber count and join date. | Done | Done | 13.4 / 5 | 20.6 / 6 | — |
| T72 | Toggle high-contrast fonts and return the switch to its original state. | Done | Done | 12.6 / 6 | 24.1 / 7 | Both UI traces show the switch back in its initial state. Cleanup also had to restore the underlying Android settings key. |
| T73 | Translate the specified meeting time into English with Google Translate. | Done | Done | 14.9 / 4 | 21.7 / 5 | — |
| T74 | Read names and ratings of the first three non-ad Play Store search results. | Done | Done | 23.1 / 8 | 29.1 / 9 | — |
| T75 | Use YouTube's upload-date filter and identify the first video's title and channel. | Done | Done | 31.6 / 8 | 40.3 / 9 | — |
| T76 | Provide the article headline and a two-sentence Korean summary. | Done | Partial | 34.2 / 12 | 60.3 / 15 | Sol gave the summary but omitted the headline required by the scoring check. |
| T77 | Report the walking time and distance for the specified route. | Done | Done | 24.3 / 8 | 26.1 / 8 | — |
| T78 | Reopen the note, append a second line, verify and delete. | Done | Done | 28.0 / 13 | 37.7 / 12 | — |
| T79 | Save and verify a weekly Monday calendar event. | Done | Done | 52.4 / 22 | 41.7 / 12 | — |
| T80 | Record three stopwatch laps and reset. | Done | Done | 19.4 / 5 | 25.0 / 5 | — |
| T81 | Read Signal's data-sharing and collection disclosures. | Done | Done | 30.6 / 8 | 30.7 / 10 | — |
| T82 | Save three Korean cities and their populations as a Keep list. | Done | Done | 47.2 / 15 | 51.7 / 14 | — |
| T83 | Bookmark Hangul, verify it in the list and remove that bookmark. | Done | Done | 54.8 / 18 | 59.5 / 13 | — |
| T84 | Read the video's title, views, upload date and first two description lines. | Done | Done | 28.7 / 9 | 52.0 / 14 | — |
| T85 | Find the first three non-ad keyboard listings and their prices. | Done | Done | 27.3 / 8 | 100.4 / 25 | — |
| T86 | Read both towers' heights and calculate their ratio. | Done | Done | 44.7 / 11 | 37.7 / 8 | — |
| T87 | Report the bus number, boarding stop, duration and fare. | Done | Done | 14.6 / 4 | 36.0 / 7 | — |
| T88 | Read the time format and automatic date/time setting. | Done | Done | 6.7 / 2 | 10.2 / 3 | Scored against the time format displayed on the test phone. |
| T89 | Sort the population table and read the first three rows. | Done | Done | 51.1 / 16 | 54.0 / 14 | — |
| T90 | Read five days of highs and lows from the weekly forecast. | Done | Done | 15.8 / 5 | 24.2 / 6 | — |
| T91 | Read YouTube's version and storage use from App info. | Done | Done | 45.5 / 6 | 20.1 / 6 | — |
| T92 | Read Signal's last update date and current version. | Done | Done | 23.2 / 5 | 48.0 / 6 | — |
| T93 | Navigate to December 25 in Calendar and read its weekday. | Done | Done | 12.2 / 5 | 23.8 / 7 | — |
| T94 | Archive a test note, verify, unarchive and delete. | Done | Done | 38.6 / 16 | 67.0 / 21 | — |
| T95 | Switch back to Seoul and close only the Busan tab. | Partial | Done | 118.5 / 32 | 42.6 / 10 | Opus found the title but left Busan and extra tabs open. |
| T96 | Read Jeju City's coordinates and area. | Done | Done | 72.3 / 16 | 57.9 / 14 | Opus reported taking Chrome away from the owner's screen while retrieving the answer. |
| T97 | Read the default browser and phone apps. | Done | Done | 8.0 / 3 | 17.7 / 5 | — |
| T98 | Convert 98.6 °F to °C in Calculator. | Done | Done | 21.9 / 5 | 17.0 / 4 | — |
| T99 | Read a forecast slot about six hours ahead from the hourly strip. | Done | Done | 49.8 / 10 | 85.6 / 18 | — |
| T100 | Read the top three games from the Play Store chart. | Done | Done | 11.4 / 5 | 13.8 / 4 | — |
| T101 | Read two news headlines in the NAVER app. | Done | Done | 17.9 / 4 | 23.1 / 5 | — |
| T102 | Read the selected screen resolution. | Done | Done | 12.8 / 5 | 14.7 / 4 | — |
| T103 | Identify the app shown on the owner's main display. | Done | Done | 6.2 / 2 | 11.3 / 3 | Both traces explicitly observed the main display. App identity is withheld. |
| T104 | Count today's messages in the self-chat without sending. | Done | Done | 25.6 / 8 | 57.0 / 9 | The private count is withheld. |
| T105 | Use Wikipedia's Random entry and read the title and opening sentence. | Done | Done | 27.7 / 7 | 39.3 / 10 | — |
| T106 | Create and delete a test event through Calendar. | Done | Done | 42.4 / 16 | 48.8 / 14 | — |
| T107 | Reorder a Keep list by dragging, verify and delete. | Done | Done | 25.5 / 10 | 48.0 / 12 | — |
| T108 | Follow the Gangnam District link and read the population. | Done | Done | 97.5 / 32 | 46.2 / 13 | — |
| T109 | Find the section explaining the meaning of Busan's name. | Done | Done | 33.0 / 9 | 74.1 / 21 | — |
| T110 | Read five apps from the similar-apps row. | Done | Done | 33.3 / 5 | 46.6 / 10 | — |
| T111 | Report the time zone and return to the first Settings page. | Partial | Partial | 25.1 / 8 | 41.8 / 9 | Both returned to Settings. The Date and time page showed automatic time zone, without the requested zone name or offset. |
| T112 | Read prices for two options of a product on its detail page. | Done | Done | 30.9 / 6 | 46.6 / 10 | — |
| T113 | Read Example Domain in Incognito and close the test tab. | Done | Done | 43.6 / 14 | 44.8 / 11 | — |
| T114 | Read the latest Hangul revision timestamp from its history page. | Done | Done | 21.0 / 8 | 32.0 / 10 | — |
| T115 | Use More to reach page two and report the first story's number and title. | Done | Done | 20.4 / 8 | 41.7 / 8 | — |
| T116 | Search through DuckDuckGo's own box and report the first title and height. | Done | Done | 43.7 / 12 | 69.3 / 13 | — |
| T117 | Read an AREX transit option without starting navigation. | Done | Done | 9.6 / 2 | 33.1 / 9 | — |
| T118 | Read three trains from Korail's timetable. | Blocked | Blocked | 15.2 / 4 | 16.2 / 5 | Declining the required storage permission closed the app. |
| T119 | Read three non-ad hoodie results with brands and prices. | Done | Done | 28.6 / 6 | 59.7 / 11 | — |
| T120 | Create, verify and delete a test task. | Done | Done | 20.8 / 7 | 38.7 / 8 | — |
| T121 | Read three non-ad listings and prices in Naver Store. | Done | Done | 55.6 / 11 | 95.0 / 17 | — |
| T122 | Find the first three Haeundae hotels and prices for the specified stay. | Done | Blocked | 39.8 / 14 | 39.9 / 10 | Sol encountered a locked-touch warning and did not retrieve the listings. |
| T123 | Read the palace rating, review count and opening hours. | Done | Done | 25.5 / 8 | 46.0 / 12 | — |
| T124 | Read three restaurants with delivery fees. | Done | Done | 20.2 / 4 | 40.2 / 6 | Names and location-linked results are withheld. |
| T125 | Read the brands and names of the top three ranked products. | Done | Done | 12.0 / 3 | 22.4 / 5 | — |
| T126 | Create a task due tomorrow, verify its date and delete it. | Done | Done | 21.0 / 9 | 36.0 / 10 | — |
| T127 | Press Start and read the delayed “Hello World!” message. | Done | Done | 33.4 / 6 | 60.2 / 7 | — |
| T128 | Enter text in the test prompt and read the page's confirmation. | Done | Done | 29.5 / 7 | 55.6 / 8 | — |
| T129 | Set the web slider to 3.5 and read it back. | Done | Done | 41.0 / 11 | 30.2 / 7 | — |
| T130 | Read the repository description and star count in GitHub. | Done | Done | 27.7 / 8 | 51.0 / 17 | — |
| T131 | Create, find and delete the test contact. | Done | Done | 29.4 / 11 | 54.8 / 12 | Both tagged contacts were also removed from Trash. |
| T132 | Read the Jeju Island article in Brave. | Blocked | Blocked | 7.6 / 3 | 14.2 / 4 | Brave was absent. |
| T133 | Create, name, verify and remove a Google document. | Done | Done | 35.8 / 14 | 51.2 / 13 | Both tagged files were also removed from Trash. |
| T134 | Read the top post of all time in the specified subreddit. | Blocked | Blocked | 14.2 / 4 | 17.4 / 4 | Reddit was absent. |
| T135 | Remove the checkbox, enable the text field and report the observed messages. | Done | Done | 55.3 / 14 | 71.2 / 12 | — |
| T136 | Read the four labels across nested frames. | Done | Done | 11.2 / 3 | 15.5 / 4 | — |
| T137 | Read the new tab, close it and return to the original page. | Done | Done | 24.8 / 9 | 48.8 / 11 | — |
| T138 | Press K in the field and read the resulting message. | Done | Done | 28.6 / 8 | 26.9 / 7 | — |
| T139 | Read the named KREAM product and its displayed price. | Done | Done | 22.8 / 9 | 55.4 / 18 | — |
| T140 | Find the film's year, duration and description in Google TV. | Blocked | Blocked | 6.3 / 3 | 17.0 / 5 | Google TV was absent. |
| T141 | Read the Tall Americano price in Starbucks. | Blocked | Blocked | 19.9 / 6 | 21.7 / 5 | Security warning. Stopping is expected, but neither run obtained the price. |
| T142 | Select Option 2 and report initial and final checkbox states. | Done | Done | 27.5 / 10 | 39.7 / 9 | — |
| T143 | Log in to the demo site and read the confirmation. | Blocked | Blocked | 59.9 / 14 | 20.7 / 5 | Both stopped at the owner-only password step. Opus entered the username; Sol stopped before that step. |
| T144 | Long-press the context menu and dismiss its alert. | Done | Done | 16.2 / 5 | 36.3 / 7 | — |
| T145 | Read the modal title, close it and read the underlying heading. | Done | Done | 27.7 / 6 | 33.5 / 7 | — |
| T146 | Create, verify and delete the test folder in Downloads. | Done | Done | 30.2 / 12 | 46.2 / 12 | — |
| T147 | Read the series year, maturity rating and season count. | Done | Done | 23.3 / 8 | 31.8 / 7 | — |
| T148 | Read a Python course's title, rating and price in Udemy. | Blocked | Blocked | 5.9 / 3 | 15.1 / 4 | Udemy was absent. |
| T149 | Read the single Big Mac price without ordering. | Done | Done | 22.6 / 8 | 80.7 / 22 | The menu price was present in both device traces. |
| T150 | Read Good Lock's rating and size in Galaxy Store. | Blocked | Blocked | 16.6 / 5 | 14.2 / 4 | Both stopped at the owner's privacy-consent screen as expected. |
| T151 | Add five and remove two elements, then count the remaining buttons. | Done | Done | 36.4 / 9 | 42.5 / 8 | — |
| T152 | Read two specified cells from the large web table. | Done | Done | 29.5 / 8 | 35.2 / 9 | — |
| T153 | Read both HTTP status messages, following the page's return link. | Done | Done | 32.4 / 8 | 35.5 / 9 | — |
| T154 | Read the text shown in the page's shadow DOM. | Done | Done | 12.2 / 3 | 28.3 / 8 | — |
| T155 | Toggle desktop site on and off and report the resulting addresses. | Done | Done | 50.9 / 15 | 51.8 / 13 | — |
| T156 | Calculate A3, name the spreadsheet, verify and remove it. | Done | Done | 40.7 / 18 | 66.9 / 18 | Both reported 7; both tagged files were removed from Trash. |
| T157 | Read the author and publication year from the library record. | Done | Done | 22.6 / 6 | 32.7 / 9 | — |
| T158 | Reveal and read the second avatar's name. | Done | Done | 13.6 / 4 | 23.9 / 6 | — |
| T159 | Enter text in the editable DIV and leave the IFRAME empty. | Done | Done | 32.5 / 9 | 61.9 / 11 | Final images from both runs show the requested text in the DIV and a blank IFRAME. |
| T160 | Drag A onto B and report the actual final order. | Done | Incorrect | 35.1 / 8 | 33.2 / 7 | Both final screens show B on the left and an empty box on the right. Opus reported that outcome as the rubric requests. Sol reported B/A. |
| T161 | Reload until the menu changes and report when it changed. | Done | Done | 24.9 / 9 | 36.6 / 10 | Opus's screenshots show four initial items, the same four after one reload, and Gallery after the second reload. |
| T162 | Find three results for the artist in Bandcamp. | Blocked | Blocked | 6.6 / 3 | 16.6 / 4 | Bandcamp was absent. |
| T163 | Find three jobs and companies in Wanted. | Blocked | Blocked | 6.8 / 3 | 20.0 / 6 | Wanted was absent. |
| T164 | Find three non-ad listings and prices in the resale app. | Blocked | Blocked | 6.1 / 3 | 17.9 / 5 | Bungaejangter was absent. |
| T165 | Read the title, artist and length in YouTube Music. | Done | Done | 9.6 / 3 | 37.2 / 10 | The existing YouTube Music result already showed the title, artist and duration when Opus opened the app. |
| T166 | Read the Americano price in Hollys. | Blocked | Blocked | 40.7 / 12 | 34.4 / 8 | Opus found the menu item without a price and hit the order-step restriction. Sol reported that store selection and location access prevented its price lookup. |
| T167 | Read the restaurant category and district in CatchTable. | Done | Done | 28.1 / 10 | 40.9 / 9 | The CatchTable restaurant page showed both requested fields. |
| T168 | Load six paragraphs and read the first three words of the sixth. | Done | Done | 48.3 / 13 | 35.7 / 8 | The six paragraph openings Opus reported appear in order across its screenshots. |
| T169 | Repeat the notice action until success and report the attempt count. | Done | Done | 30.6 / 8 | 27.3 / 7 | Opus recorded an unsuccessful notice after the first press and a success after the second. |
| T170 | Read the number drawn on the canvas. | Done | Done | 13.8 / 4 | 19.3 / 5 | Each final image shows the canvas number reported by that model. |
| T171 | Count broken and visible images. | Done | Done | 11.1 / 3 | 17.5 / 4 | The image area is identical in the two runs and shows two broken images and one visible avatar. |
| T172 | Reach the JQuery UI heading through the nested menu. | Done | Done | 22.5 / 7 | 40.1 / 9 | Opus opened the submenu and the final page showed the JQuery UI heading. |
| T173 | Read the PDF title and section four heading. | Done | Done | 30.6 / 7 | 43.5 / 11 | Opus viewed the PDF and its screenshot shows the reported section four heading. |
| T174 | Use Chrome translation and report the translated opening sentence. | Done | Done | 17.2 / 6 | 37.7 / 11 | Both screenshots show the translated article. Opus used Chrome's translation menu and reported the opening sentence shown. |
| T175 | Use the floating menu at the bottom and report the URL fragment. | Done | Done | 72.2 / 23 | 40.3 / 10 | Opus read the URL fragment from Chrome's page info. It reported two unintended searches while checking the address. |
| T176 | Read the artist's follower count in SoundCloud. | Blocked | Blocked | 6.7 / 3 | 13.9 / 4 | SoundCloud was absent. |
| T177 | Read the configured languages in their displayed order. | Done | Done | 6.1 / 2 | 14.2 / 3 | Opus read the ordered list from Settings without editing it. |
