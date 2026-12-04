import { defineConfig } from "vitest/config";

// Unit tests of web/src without a browser (#328): tests/*.test.ts run in Node in seconds, through the same transform as the build
// (extensionless imports, JSON, import.meta.env). Browser tests are tests/*.spec.ts, run by Playwright through tests/e2e.sh.
// Own file instead of vite.config.ts: the build's plugins (glyphs, operator) have nothing to do here.
export default defineConfig({
  test: {
    include: ["tests/**/*.test.ts"],
    environment: "node",
    // One zone on every machine, so a result never depends on where the tests run; the page itself shows Europe/Berlin
    // whatever zone the browser is in (transit.ts).
    env: { TZ: "UTC" },
  },
});
