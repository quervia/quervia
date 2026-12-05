import { readFileSync } from "node:fs";
import { expect, test } from "vitest";
import { localTime, OpeningHours, openStateShort, openStateText, openWithoutWarning } from "../src/hours";

// The website reads opening hours itself; the app's WebOpeningHoursTest writes what the app makes of each case.
type Moment = { at: string; state: string | null; short: [string, string | null] | null; warn: boolean | null };
type Case = {
  text: string;
  read: boolean;
  holidays: boolean;
  moments: Moment[];
  weeks: { day: string; week: [string, string, boolean][] }[];
};
const { cases } = JSON.parse(readFileSync(new URL("../src/generated/opening-hours.json", import.meta.url), "utf8")) as { cases: Case[] };

test("opening hours read as the app reads them, for every case of the app", () => {
  const differences: string[] = [];
  for (const shared of cases) {
    const hours = OpeningHours.parse(shared.text);
    const got = {
      read: hours !== null,
      holidays: hours?.mentionsHolidays ?? false,
      moments:
        hours === null
          ? []
          : shared.moments.map(({ at }) => {
              const now = localTime(at.slice(0, 10), at.slice(11, 16));
              const state = hours.stateAt(now);
              return {
                at,
                state: state && openStateText(state, now),
                short: state && openStateShort(state, now),
                warn: state && !openWithoutWarning(state, now),
              };
            }),
      weeks:
        hours === null
          ? []
          : shared.weeks.map(({ day }) => ({
              day,
              week: hours.week(localTime(day, "00:00").day).map((entry) => [entry.days, entry.text, entry.today]),
            })),
    };
    const want = { read: shared.read, holidays: shared.holidays, moments: shared.moments, weeks: shared.weeks };
    if (JSON.stringify(got) !== JSON.stringify(want))
      differences.push(`${shared.text}\n  App:     ${JSON.stringify(want)}\n  Website: ${JSON.stringify(got)}`);
  }
  expect(cases.length).toBeGreaterThan(200);
  expect(differences.join("\n\n")).toBe("");
});
