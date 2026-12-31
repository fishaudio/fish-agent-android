#!/usr/bin/env python3
"""Writes the tests that failed, each with its message, as Markdown for a job's summary.

    failed-tests.py <folder with JUnit XML reports>...

Gradle writes such reports for the JVM tests and for the tests on a device.
"""
import pathlib
import sys
import xml.etree.ElementTree as ET

# A summary is for reading: a message longer than this is cut.
MESSAGE_LIMIT = 4000


def failures(folder):
    for report in sorted(pathlib.Path(folder).rglob("*.xml")):
        try:
            suite = ET.parse(report).getroot()
        except ET.ParseError:
            continue
        for case in suite.iter("testcase"):
            for problem in case.findall("failure") + case.findall("error"):
                # The message, or without one the first line of the stack trace.
                message = problem.get("message") or (problem.text or "").strip().split("\n")[0]
                yield case.get("classname", "").split(".")[-1], case.get("name", ""), message


def main(folders):
    failed = [failure for folder in folders for failure in failures(folder)]
    if not failed:
        print("No test failed: the build stopped before or after them. See the step's log.")
        return
    for test_class, test, message in failed:
        print(f"**{test_class}** > {test.strip()}\n")
        if len(message) > MESSAGE_LIMIT:
            message = message[:MESSAGE_LIMIT] + "\n… (cut, the rest is in the test report)"
        # Indented, so that nothing in a message can end the block.
        print("\n".join("    " + line for line in message.splitlines()) + "\n")


if __name__ == "__main__":
    main(sys.argv[1:])
