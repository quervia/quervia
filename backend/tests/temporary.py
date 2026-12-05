"""Scratch folders for tests that are gone once the test ends: the CI runner's /tmp is a small RAM disk with a quota."""

import shutil
import tempfile
import unittest
from pathlib import Path


def folder(test: unittest.TestCase) -> Path:
    """A new empty folder, removed with everything in it when the test ends, passed or failed."""
    path = Path(tempfile.mkdtemp(prefix="quervia-test-"))
    test.addCleanup(shutil.rmtree, path, ignore_errors=True)
    return path
