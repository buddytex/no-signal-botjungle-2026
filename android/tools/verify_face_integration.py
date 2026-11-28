#!/usr/bin/env python3
"""Smoke-test an installed debug build on an unlocked Android phone with ADB."""

import re
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = "com.overthinker.bot"
ACTIVITY = PACKAGE + "/.OverthinkerActivity"
UI_DUMP = "/data/local/tmp/overthinker-integration.xml"


def adb(*args):
    return subprocess.check_output(("adb", *args), text=True).strip()


def shell(*args):
    return adb("shell", *args)


def bounds(node):
    return tuple(map(int, re.findall(r"\d+", node.get("bounds"))))


def screen():
    shell("uiautomator", "dump", UI_DUMP)
    nodes = list(ET.fromstring(adb("exec-out", "cat", UI_DUMP)).iter("node"))
    assert any(node.get("package") == PACKAGE for node in nodes), (
        "OVERTHINKER is not visible. Unlock the phone and return to the app."
    )
    return nodes


def find(nodes, text):
    return next((node for node in nodes if node.get("text") == text), None)


def tap(text, nodes=None):
    node = find(screen() if nodes is None else nodes, text)
    assert node is not None, f"Could not find {text!r}"
    left, top, right, bottom = bounds(node)
    shell("input", "tap", str((left + right) // 2), str((top + bottom) // 2))


def scroll_to(text, attempts=10):
    for _ in range(attempts):
        nodes = screen()
        if find(nodes, text) is not None:
            return nodes
        left, top, right, bottom = bounds(nodes[0])
        x = right - (right - left) // 6
        height = bottom - top
        shell("input", "swipe", str(x), str(top + height * 4 // 5),
              str(x), str(top + height // 3), "500")
    raise AssertionError(f"Could not scroll to {text!r}")


def tts_logs(pid):
    return adb("logcat", "-d", "-v", "threadtime", f"--pid={pid}",
               "-s", "OVERTHINKER_TTS:D").splitlines()


def verify_diagnostic():
    tap("ENGINEERING STATUS", scroll_to("ENGINEERING STATUS"))
    nodes = scroll_to("TEST BOTH VOICES")
    pid = shell("pidof", PACKAGE)
    previous = set(tts_logs(pid))
    tap("TEST BOTH VOICES", nodes)
    for _ in range(15):
        logs = [line for line in tts_logs(pid) if line not in previous and "responseId=local" in line]
        if any("state=COMPLETED" in line for line in logs):
            break
        time.sleep(1)
    else:
        raise AssertionError("The diagnostic did not complete both utterances")
    expected = ("mainLength=36 monologueLength=49", "started utterance=.*-main",
                "completed utterance=.*-main", "state=PAUSING", "started utterance=.*-monologue",
                "completed utterance=.*-monologue", "state=COMPLETED")
    sequences = iter(logs)
    for event in expected:
        assert any(re.search(event, line) for line in sequences), f"Missing TTS event {event}"
    print("PASS diagnostic speech completed in sequence", flush=True)


def main():
    shell("am", "force-stop", PACKAGE)
    shell("am", "start", "-W", "-n", ACTIVITY)
    nodes = screen()
    left, top, right, bottom = bounds(nodes[0])
    assert right - left > bottom - top, "Expected landscape orientation"
    assert any(node.get("content-desc", "").startswith("OVERTHINKER, ") for node in nodes)
    print("PASS landscape face is the landing screen", flush=True)

    tap("Operation demo", nodes)
    nodes = screen()
    assert find(nodes, "FICTIONAL OPERATION") is not None
    tap("STOP", nodes)
    for _ in range(3):
        nodes = screen()
        if find(nodes, "FICTIONAL OPERATION") is None:
            break
    assert find(nodes, "FICTIONAL OPERATION") is None
    assert find(nodes, "Operation demo") is not None
    print("PASS STOP cancels the fictional operation", flush=True)

    tap("Chat", nodes)
    nodes = screen()
    assert find(nodes, "Mic") is not None
    assert any(node.get("class") == "android.widget.EditText" for node in nodes)
    tap("Controls", nodes)
    nodes = scroll_to("SPEECH SETTINGS")
    tap("Diagnostics", nodes)
    print("PASS Chat, Controls and Diagnostics navigation", flush=True)
    verify_diagnostic()


if __name__ == "__main__":
    main()
