#!/usr/bin/env python3
"""Closes the browser tabs that tasks leave open in the owner's Chrome, and no others.

Chrome answers on a debugging socket while it has a window, so cleanup.sh opens it on the agent screen first. A tab
is closed only when it can be tied to a task:
  - it is on a site that exists for testing (the-internet.herokuapp.com, httpbin.org, Selenium's test pages,
    example.com, the smoke pages served from this computer), or
  - its address is written in a task, or
  - it is a search or a translation whose words are quoted in a task ("서울 날씨"), or
  - it is a Wikipedia article whose name is written in a task.
Everything else stays, also other pages on the same sites. Prints how many it closed, never their addresses.
Usage: close-test-tabs.py [--dry-run]
"""
import json, os, re, subprocess, sys, time, urllib.parse, urllib.request

PORT = 9333
TEST_SITES = ('the-internet.herokuapp.com', 'httpbin.org', 'example.com', 'www.example.com', 'localhost:8767')
QUERY_KEYS = ('q', 'query', 'text', 'st', 'search', 'search_query')

def adb(*args):
    return subprocess.run(['adb', *args], capture_output=True, text=True).stdout

def get(path):
    with urllib.request.urlopen(f'http://127.0.0.1:{PORT}{path}', timeout=5) as r:
        return r.read().decode()

def from_a_task(tab, text):
    url = urllib.parse.urlparse(tab.get('url', ''))
    if url.scheme not in ('http', 'https'):
        return False
    if url.netloc in TEST_SITES or (url.netloc == 'www.selenium.dev' and url.path.startswith('/selenium/web/')):
        return True
    whole = tab['url'].split('#')[0].rstrip('/')
    if len(url.path) > 1 and (whole in text or urllib.parse.unquote(whole) in text):
        return True
    for key, values in urllib.parse.parse_qs(url.query).items():
        if key in QUERY_KEYS and any(len(v) >= 2 and f'"{v}"' in text for v in values):
            return True
    if url.netloc.endswith('.wikipedia.org') and url.path.startswith('/wiki/'):
        name = urllib.parse.unquote(url.path[len('/wiki/'):]).replace('_', ' ')
        short = re.sub(r' \(.*\)$', '', name)
        # A name of one short word ("Seoul") is in many prompts for other reasons: ask for it as a whole word.
        return any(re.search(r'(?<![\w가-힣])' + re.escape(n) + r'(?![\w가-힣])', text) for n in {name, short} if len(n) >= 3)
    return False

def main():
    dry = '--dry-run' in sys.argv
    here = os.path.dirname(os.path.abspath(__file__))
    tasks = json.load(open(os.path.join(here, 'tasks.json')))
    tasks = tasks['tasks'] if isinstance(tasks, dict) else tasks
    text = '\n'.join(t['prompt'] for t in tasks)
    adb('forward', f'tcp:{PORT}', 'localabstract:chrome_devtools_remote')
    try:
        # A window that has just opened lists its tabs a moment later (the agent's window has the tasks' tabs):
        # read until two reads in a row list as many.
        tabs, before = [], -1
        for _ in range(10):
            tabs = [t for t in json.loads(get('/json/list')) if t.get('type') == 'page']
            if len(tabs) == before:
                break
            before = len(tabs)
            time.sleep(0.7)
        mine = [t for t in tabs if from_a_task(t, text)]
        # Chrome needs one tab to stay: closing the last one leaves an empty window.
        if len(mine) == len(tabs) and mine:
            mine = mine[1:]
        if not dry:
            for t in mine:
                get('/json/close/' + t['id'])
        print(f"chrome: {'would close' if dry else 'closed'} {len(mine)} of {len(tabs)} open tabs")
    except OSError:
        print('chrome: its tabs cannot be reached (it has no window, or USB debugging of web pages is off)')
    finally:
        adb('forward', '--remove', f'tcp:{PORT}')

if __name__ == '__main__':
    main()
