import { afterEach, expect, test, vi } from "vitest";
import { oncePerFrame } from "../src/dom";

afterEach(() => {
  vi.unstubAllGlobals();
});

test("many pointer moves within a frame are one look at the map, at the last place", () => {
  const frames: (() => void)[] = [];
  vi.stubGlobal("requestAnimationFrame", (run: () => void) => frames.push(run));
  const seen: number[] = [];
  const move = oncePerFrame((x: number) => seen.push(x));
  for (const x of [1, 2, 3]) move(x);
  expect(seen).toEqual([]);
  expect(frames).toHaveLength(1);
  frames[0]();
  expect(seen).toEqual([3]);
  move(4);
  expect(frames).toHaveLength(2);
  frames[1]();
  expect(seen).toEqual([3, 4]);
});
