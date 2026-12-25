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
  "ps -a --filter "*) echo "$STACKS" ;;
  *hash-password*) echo hash ;;
  *" port proxy 443") echo "0.0.0.0:${PROXY_PORT:-4443}" ;;
  *" logs"*) echo "log of the proxy" ;;
esac
"""
FAKE_CURL = """#!/usr/bin/env bash
echo "curl $*" >> "$CALLS"
[ -z "$SILENT" ] || [[ "$*" != *"https://$SILENT:"* ]] || { echo "curl: (7) refused" >&2; exit 7; }
"""
# In place of the browser tests: which network they get, and what the proxy's port answers there. CALLS_FILE and TESTS_END are
# filled in, as only what the real tests read reaches them through sudo.
FAKE_NPX = """#!/usr/bin/env bash
{
  echo "npx $*"
  echo "network $(readlink /proc/self/ns/net)"
  exec 3<>"/dev/tcp/127.0.0.1/$E2E_HTTPS_PORT" && echo hello >&3 && echo "answer $(cat <&3)"
} >> "CALLS_FILE" 2>/dev/null
exit TESTS_END
"""
REFUSED = "#!/bin/sh\necho not permitted >&2\nexit 1\n"


class Proxy(socketserver.StreamRequestHandler):
    def handle(self) -> None:
        self.wfile.write(b"proxy got " + self.rfile.readline())


class WebE2eTest(unittest.TestCase):
    def run_script(
        self,
        silent: str = "",
        change: tuple[str, str] = ("", ""),
        fakes: dict[str, str] | None = None,
        tests_end: int = 0,
        **variables: str,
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
        calls = folder / "calls"
        calls.write_text("")
        executable(tools / "npx", FAKE_NPX.replace("CALLS_FILE", str(calls)).replace("TESTS_END", str(tests_end)))
        executable(tools / "sleep", "#!/bin/sh\n")
        for name, script in (fakes or {}).items():
            executable(tools / name, script)
        env = os.environ | {"PATH": f"{tools}{os.pathsep}{os.environ['PATH']}", "CALLS": str(calls), "SILENT": silent}
        env |= {"E2E_HTTP_PORT": "0", "E2E_HTTPS_PORT": "0", "STACKS": "", "E2E_HOST_NETWORK": ""} | variables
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
            try:
                code, output, calls = self.run_script(PROXY_PORT=str(proxy.server_address[1]), tests_end=3)
            finally:
                proxy.shutdown()
        self.assertEqual(code, 3, output)
        network = next(call for call in calls if call.startswith("network "))
        self.assertRegex(network, r"^network net:\[\d+\]$")
        self.assertNotEqual(network, f"network {os.readlink('/proc/self/ns/net')}", output)
        self.assertIn("answer proxy got hello", calls)

    def test_where_no_own_network_is_possible_linux_ends_red_unless_the_caller_allows_the_machines_network(self) -> None:
        for system, allowed, end in (("Linux", "", 1), ("Linux", "1", 0), ("Darwin", "", 0)):
            with self.subTest(system=system, allowed=allowed):
                fakes = {"unshare": REFUSED, "sudo": REFUSED, "uname": f"#!/bin/sh\necho {system}\n"}
                code, output, calls = self.run_script(fakes=fakes, E2E_HOST_NETWORK=allowed)
                self.assertEqual(code, end)
                self.assertIn("no network of its own", output)
                self.assertIn("not permitted", output)
                self.assertEqual(bool([call for call in calls if call.startswith("npx playwright test")]), end == 0)

    def test_only_stacks_of_runs_that_are_gone_are_removed(self) -> None:
        ended = subprocess.Popen(["true"])
        ended.wait()
        gone, running = f"quervia-e2e-{ended.pid}", f"quervia-e2e-{os.getpid()}"
        stacks = [
            f"{gone}-1 2 days ago",
            f"{gone}-2 About an hour ago",
            f"{gone}-3 59 minutes ago",
            f"{running}-4 2 days ago",
            f"{gone}-5-other 2 days ago",
            f"my-{gone}-6 2 days ago",
            " 2 days ago",
        ]
        code, output, calls = self.run_script(STACKS="\n".join(stacks))
        self.assertEqual(code, 0, output)
        before_own = calls[: next(number for number, call in enumerate(calls) if call.startswith("docker network create"))]
        down = [call.split()[3] for call in before_own if " down " in call]
        networks = [call.split()[-1] for call in before_own if call.startswith("docker network rm")]
        self.assertEqual(sorted(down), [f"{gone}-1", f"{gone}-2"])
        self.assertEqual(sorted(networks), [f"{gone}-1-edge", f"{gone}-2-edge"])
        own = {call.split()[3] for call in calls[len(before_own) :] if " down " in call}
        self.assertEqual(len(own), 1)
        self.assertFalse(own & {stack.split()[0] for stack in stacks})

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
