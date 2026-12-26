"""That parallel.py, which runs the backend tests for verify.sh, ends red whenever a module did not run its tests to a green end."""

import contextlib
import io
import unittest
from unittest import mock

import parallel
import temporary

GREEN = "import unittest\nclass T(unittest.TestCase):\n    def test_a(self): pass\n    def test_b(self): pass\n"
RED = GREEN.replace("test_b(self): pass", "test_b(self): self.fail('here')")


class ParallelTest(unittest.TestCase):
    def run_modules(self, modules: dict[str, str]) -> tuple[int, str]:
        folder = temporary.folder(self)
        for name, source in modules.items():
            module = folder / name
            module.parent.mkdir(exist_ok=True)
            module.write_text(source)
        output = io.StringIO()
        with mock.patch.object(parallel, "HERE", folder), contextlib.redirect_stdout(output):
            return parallel.main(), output.getvalue()

    def test_counts_the_tests_of_all_modules(self) -> None:
        code, output = self.run_modules({"test_one.py": GREEN, "test_two.py": GREEN})
        self.assertEqual(0, code, output)
        self.assertIn("4 tests in 2 modules\n", output)

    def test_ends_red_and_shows_the_output_of_the_module(self) -> None:
        broken = {
            "a failure": RED,
            "no import": "import nothing_of_that_name\n",
            "no test": "import unittest\n",
            "an exit": GREEN + "import os\nos._exit(0)\n",
        }
        for what, source in broken.items():
            with self.subTest(what):
                code, output = self.run_modules({"test_one.py": GREEN, "test_two.py": source})
                self.assertEqual(1, code, output)
                self.assertIn("not green: test_two.py", output)
        self.assertEqual(1, self.run_modules({})[0], "no module at all")

    def test_runs_every_module_that_unittest_discovery_finds(self) -> None:
        for name in ("testRegression.py", "package/test_two.py", "package/test_one.py"):
            for what, source in (("a failure", RED), ("no import", "import nothing_of_that_name\n")):
                with self.subTest(name, what=what):
                    code, output = self.run_modules({"test_one.py": GREEN, "package/__init__.py": "", name: source})
                    self.assertEqual(1, code, output)
                    self.assertIn(f"not green: {name.split('/')[-1]}", output)
        everywhere = {"test_one.py": GREEN, "testTwo.py": GREEN, "package/__init__.py": "", "package/test_one.py": GREEN}
        # Discovery enters only packages: a folder of data may hold anything.
        code, output = self.run_modules(everywhere | {"data/test_sample.py": RED, "helper.py": RED})
        self.assertEqual(0, code, output)
        self.assertIn("6 tests in 2 modules\n", output)


if __name__ == "__main__":
    unittest.main()
