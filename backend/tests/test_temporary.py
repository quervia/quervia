import re
import unittest
from pathlib import Path

import temporary

HERE = Path(__file__).resolve().parent


class TemporaryFolderTest(unittest.TestCase):
    def test_the_folder_and_its_contents_are_gone_after_a_passing_and_a_failing_test(self):
        made = []

        class Scratch(unittest.TestCase):
            def test_passes(self):
                path = temporary.folder(self)
                (path / "inner").mkdir()
                (path / "inner" / "manifest.json").write_text("{}")
                made.append(path)

            def test_fails(self):
                made.append(temporary.folder(self))
                self.fail("on purpose")

        result = unittest.TestResult()
        unittest.defaultTestLoader.loadTestsFromTestCase(Scratch).run(result)
        self.assertEqual((2, 1), (result.testsRun, len(result.failures)))
        self.assertEqual(2, len(made))
        self.assertEqual([], [path for path in made if path.exists()])

    def test_no_test_makes_a_temporary_folder_or_file_it_does_not_remove(self):
        # What tempfile makes outlives the test unless removed, and the CI runner's /tmp is a small RAM disk.
        leaking = re.compile(r"^\s*(import|from)\s.*\btempfile\b")
        found = [
            f"{path.relative_to(HERE)}:{number}"
            for path in sorted(HERE.rglob("*.py"))
            if path.name != "temporary.py"
            for number, line in enumerate(path.read_text().splitlines(), 1)
            if leaking.search(line)
        ]
        self.assertEqual([], found, "use temporary.folder(self)")


if __name__ == "__main__":
    unittest.main()
