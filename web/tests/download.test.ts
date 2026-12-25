import { describe, expect, test } from "vitest";
import { germanDate, megabytes, parseRelease } from "../src/download";

// What the download page makes of latest.json. Imported without a page: the module must not touch one by itself.

const RELEASE = {
  version: "0.1.7",
  versionCode: 7,
  date: "2026-12-05",
  file: "quervia-0.1.7.apk",
  bytes: 23_456_789,
  sha256: "a1".repeat(32),
  changes: " Neue Suche ",
};

describe("parseRelease", () => {
  test("keeps what scripts/release-apk.sh writes, and only that", () => {
    expect(parseRelease({ ...RELEASE, extra: 1 })).toEqual({ ...RELEASE, changes: "Neue Suche" });
    expect(parseRelease({ ...RELEASE, changes: undefined })?.changes).toBe("");
  });

  test("anything else is no release, so no wrong link is offered", () => {
    for (const wrong of [
      null,
      "0.1.7",
      [],
      { ...RELEASE, version: "0.1.7 <b>" },
      { ...RELEASE, versionCode: 0 },
      { ...RELEASE, versionCode: 1.5 },
      { ...RELEASE, date: "5.12.2026" },
      { ...RELEASE, file: "https://example.org/quervia-0.1.7.apk" },
      { ...RELEASE, file: "../quervia-0.1.7.apk" },
      { ...RELEASE, bytes: 0 },
      { ...RELEASE, bytes: "23456789" },
      { ...RELEASE, sha256: "A1".repeat(32) },
    ])
      expect(parseRelease(wrong), JSON.stringify(wrong)).toBeNull();
  });
});

test("size and date read as in German", () => {
  expect(megabytes(23_456_789)).toBe("23,5 MB");
  expect(megabytes(1_000_000)).toBe("1,0 MB");
  expect(germanDate("2026-12-05")).toBe("5.12.2026");
});
