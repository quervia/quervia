import { defineConfig } from "@playwright/test";

// Run through tests/e2e.sh, which starts the proxy with the repository's Caddyfile in Docker.
const port = process.env.E2E_HTTPS_PORT ?? "18444";

export default defineConfig({
  testDir: "tests",
  timeout: 30_000,
  retries: 0,
  reporter: [["list"]],
  use: {
    baseURL: `https://web.localhost:${port}`,
    ignoreHTTPSErrors: true,
    httpCredentials: { username: "e2e", password: process.env.E2E_PASSWORD ?? "" },
    trace: "off",
    launchOptions: { args: ["--host-resolver-rules=MAP *.localhost 127.0.0.1"] },
  },
});
