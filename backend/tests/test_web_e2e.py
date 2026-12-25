"""When web/tests/e2e.sh starts the browser tests: only against a proxy that answers, in the image that production runs."""

import os
import re
import shutil
import socketserver
import subprocess
import threading
import unittest
from pathlib import Path

import temporary
from test_hang_guard import executable

ROOT = Path(__file__).resolve().parents[2]
FILES = ("web/tests/e2e.sh", "web/tests/compose.e2e.yaml", "web/tests/forward.mjs", "backend/compose.proxy.yaml")

FAKE_DOCKER = """#!/usr/bin/env bash
echo "docker $*" >> "$CALLS"
case "$*" in
  *hash-password*) echo hash ;;
  *" port proxy 443") echo "0.0.0.0:${PROXY_PORT:-4443}" ;;
  *" logs"*) echo "log of the proxy" ;;
esac
"""
FAKE_CURL = """#!/usr/bin/env bash
echo "curl $*" >> "$CALLS"
[ -z "$SILENT" ] || [[ "$*" != *"https://$SILENT:"* ]] || { echo "curl: (7) refused" >&2; exit 7; }
"""
# In place of the browser tests: which network they get, and what the proxy's port answers there.
FAKE_NPX = """#!/usr/bin/env bash
{
  echo "npx $*"
  echo "network $(readlink /proc/self/ns/net)"
  exec 3<>"/dev/tcp/127.0.0.1/$E2E_HTTPS_PORT" && echo hello >&3 && echo "answer $(cat <&3)"
} >> "$CALLS" 2>/dev/null
exit "${TESTS_END:-0}"
"""
REFUSED = "#!/bin/sh\necho not permitted >&2\nexit 1\n"


class Proxy(socketserver.StreamRequestHandler):
    def handle(self) -> None:
        self.wfile.write(b"proxy got " + self.rfile.readline())


class WebE2eTest(unittest.TestCase):
    def run_script(
        self, silent: str = "", change: tuple[str, str] = ("", ""), fakes: dict[str, str] | None = None, **variables: str
    ) -> tuple[int, str, list[str]]:
        """Runs the script while the host SILENT does not answer; returns its exit code, its output and the calls it made."""
        folder = temporary.folder(self)
        for name in FILES:
            (folder / name).parent.mkdir(parents=True, exist_ok=True)
            shutil.copy(ROOT / name, folder / name)
        proxy = folder / "backend/compose.proxy.yaml"
        proxy.write_text(proxy.read_text().replace(*change))
        (folder / "web/dist").mkdir()
        (folder / "web/dist/index.html").write_text("")
        tools = folder / "bin"
        tools.mkdir()
        executable(tools / "docker", FAKE_DOCKER)
        executable(tools / "curl", FAKE_CURL)
        executable(tools / "npx", FAKE_NPX)
        executable(tools / "sleep", "#!/bin/sh\n")
        for name, script in (fakes or {}).items():
            executable(tools / name, script)
        calls = folder / "calls"
        calls.write_text("")
        env = os.environ | {"PATH": f"{tools}{os.pathsep}{os.environ['PATH']}", "CALLS": str(calls), "SILENT": silent}
        env |= {"E2E_HTTP_PORT": "0", "E2E_HTTPS_PORT": "0"} | variables
        run = subprocess.run([str(folder / "web/tests/e2e.sh")], env=env, capture_output=True, text=True, timeout=60)
        return run.returncode, run.stdout + run.stderr, calls.read_text().splitlines()

    def test_the_browser_tests_start_once_both_sites_answer(self) -> None:
        code, _, calls = self.run_script()
        self.assertEqual(code, 0)
        browser = next(number for number, call in enumerate(calls) if call.startswith("npx playwright test"))
        for host in ("api.localhost", "web.localhost"):
            self.assertTrue([call for call in calls[:browser] if f"https://{host}:4443" in call])
        self.assertTrue([call for call in calls[browser:] if " down " in call])

    def test_a_proxy_that_never_answers_ends_red_with_its_log_and_without_browser_tests(self) -> None:
        for host in ("api.localhost", "web.localhost"):
            with self.subTest(host):
                code, output, calls = self.run_script(silent=host)
                self.assertEqual(code, 1)
                self.assertIn(f"https://{host}:4443", output)
                self.assertIn("refused", output)
                self.assertIn("log of the proxy", output)
                self.assertFalse([call for call in calls if call.startswith("npx")])

    @unittest.skipUnless(Path("/proc/self/ns/net").exists(), "network namespaces exist only on Linux")
    def test_the_browser_tests_have_their_own_network_and_reach_the_proxy_from_it(self) -> None:
        with socketserver.ThreadingTCPServer(("127.0.0.1", 0), Proxy) as proxy:
            threading.Thread(target=proxy.serve_forever, daemon=True).start()
            code, output, calls = self.run_script(PROXY_PORT=str(proxy.server_address[1]), TESTS_END="3")
            proxy.shutdown()
        self.assertEqual(code, 3, output)
        network = next(call for call in calls if call.startswith("network "))
        self.assertRegex(network, r"^network net:\[\d+\]$")
        self.assertNotEqual(network, f"network {os.readlink('/proc/self/ns/net')}", output)
        self.assertIn("answer proxy got hello", calls)

    def test_where_no_own_network_is_possible_it_says_so_and_ends_red_if_the_check_is_required(self) -> None:
        for required, end in (("", 0), ("1", 1)):
            with self.subTest(required=required):
                fakes = {"unshare": REFUSED, "sudo": REFUSED}
                code, output, calls = self.run_script(fakes=fakes, VERIFY_REQUIRE_WEB=required)
                self.assertEqual(code, end)
                self.assertIn("no network of its own", output)
                self.assertIn("not permitted", output)
                self.assertEqual(bool([call for call in calls if call.startswith("npx playwright test")]), not required)

    def test_the_image_is_the_one_of_the_production_proxy(self) -> None:
        image = re.search(r"image: (\S+)", (ROOT / "backend/compose.proxy.yaml").read_text())
        assert image
        _, _, calls = self.run_script(change=(image[1], "caddy:9-test@sha256:0"))
        self.assertIn("docker run --rm caddy:9-test@sha256:0 caddy hash-password", calls[0])
        self.assertNotIn("sha256:", (ROOT / "web/tests/compose.e2e.yaml").read_text())

    def test_without_an_image_it_ends_red_and_starts_nothing(self) -> None:
        code, _, calls = self.run_script(change=("image:", "picture:"))
        self.assertEqual((code, calls), (1, []))


if __name__ == "__main__":
    unittest.main()
