import { afterEach, beforeEach, expect, test, vi } from "vitest";
import type { DataStatus } from "../src/api";
import { browserClock } from "../src/clock";
import { StatusReader } from "../src/statusReader";

// The service's status on page load: asked again until it is known, but never in quick succession.

const STATUS = { walk: true } as DataStatus;

beforeEach(() => {
  vi.useFakeTimers({ now: 0 });
});
afterEach(() => {
  vi.useRealTimers();
});

function setUp() {
  const page = { visible: true };
  const service: { answer: DataStatus | null } = { answer: null };
  /** Seconds after the start at which the service was asked. */
  const asked: number[] = [];
  const answers: (DataStatus | null)[] = [];
  const reader = new StatusReader(
    async () => {
      asked.push(Date.now() / 1000);
      return service.answer;
    },
    { after: browserClock.after, visible: () => page.visible },
    (status) => answers.push(status),
  );
  return { reader, page, service, asked, answers };
}
const seconds = (count: number) => vi.advanceTimersByTimeAsync(count * 1000);

test("a status that failed is asked again, ever more rarely, until it is known", async () => {
  const { reader, service, asked, answers } = setUp();
  reader.read();
  await seconds(700);
  expect(asked).toEqual([0, 5, 20, 80, 380, 680]);
  service.answer = STATUS;
  await seconds(3600);
  expect(asked).toEqual([0, 5, 20, 80, 380, 680, 980]);
  expect(answers).toEqual([null, null, null, null, null, null, STATUS]);
});

test("a status known from the start is asked for once, and a later failure is not repeated", async () => {
  const { reader, service, asked } = setUp();
  service.answer = STATUS;
  reader.read();
  await seconds(3600);
  service.answer = null;
  reader.read();
  await seconds(3600);
  expect(asked).toEqual([0, 3600]);
});

test("a hidden page waits until it is on screen again", async () => {
  const { reader, page, asked } = setUp();
  reader.read();
  page.visible = false;
  await seconds(60);
  reader.resume();
  expect(asked).toEqual([0, 60]);
  await seconds(0);
  reader.resume();
  expect(asked).toEqual([0, 60]);
});

test("asked for otherwise meanwhile, the waiting attempt goes; while one runs no second starts", async () => {
  const { reader, asked } = setUp();
  reader.read();
  reader.read();
  expect(reader.asking).toBe(true);
  await seconds(3);
  expect(reader.asking).toBe(false);
  reader.read();
  await seconds(16);
  expect(asked).toEqual([0, 3, 18]);
});
