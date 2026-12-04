import type { Leg } from "./api";
import shared from "./generated/line-colors.json";

/**
 * The colours a ride is drawn in, as the app's LineColors.kt (#208, #233): [background] for its line number, its piece of the line
 * band and its course on the map, [content] for the line number on it. The colour of each vehicle type comes from the app through
 * line-colors.json (its WebLineColorsTest); the rules below are the app's, and the e2e tests check them against the cases there.
 */
export interface LineColors {
  background: string;
  content: string;
}

const WHITE = 0xffffff;
const BLACK = 0x000000;
/** The ink of the light design, also on line colours in the dark one. */
const INK = 0x111418;
const TEXT_CONTRAST = 4.5;
/** Below this a line colour is hard to tell from white ground (WCAG's 3:1 for shapes). */
const EDGE_BELOW = 3;
/** The surface of the dark design (theme.css); its vehicle type colours lie at 2.0 to 3.0:1 to it and need no edge. */
const DARK_SURFACE = 0x20252b;
const DARK_EDGE_BELOW = 1.5;

const modes = shared.modes as Record<string, string>;

const number = (hex: string) => parseInt(hex.slice(1), 16);
const hex = (rgb: number) => `#${rgb.toString(16).padStart(6, "0")}`;

/** "#rrggbb" as the gateway sends it; anything else is no colour. */
export function parseLineColor(value: unknown): string | null {
  return typeof value === "string" && /^#[0-9a-fA-F]{6}$/.test(value.trim()) ? value.trim().toLowerCase() : null;
}

/** One colour per vehicle type for lines whose data has none; each takes white text at 4.5:1 or more. */
export function modeColor(mode: string, service: string | null): string {
  return (mode === "RAIL" && service ? modes[`RAIL/${service}`] : undefined) ?? modes[mode] ?? modes["*"];
}

function luminance(rgb: number): number {
  const channel = (shift: number) => {
    const c = ((rgb >> shift) & 0xff) / 255;
    return c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
  };
  return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0);
}

/** WCAG contrast ratio of two colours, from 1 to 21. */
function contrast(a: number, b: number): number {
  const la = luminance(a);
  const lb = luminance(b);
  return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
}

/** White or ink, whichever stands out more on [background]; pure black on mid greys such as #777777, where neither reaches 4.5:1. */
function readableOn(background: number): number {
  const better = contrast(WHITE, background) >= contrast(INK, background) ? WHITE : INK;
  return contrast(better, background) >= TEXT_CONTRAST ? better : BLACK;
}

/** The colour of the operator's timetable data where it has one, else that of the vehicle type; the text on it always readable. */
export function lineColors(leg: Pick<Leg, "mode" | "service" | "color" | "textColor">): LineColors {
  const background = number(leg.color ?? modeColor(leg.mode, leg.service));
  const text = leg.textColor === null ? null : number(leg.textColor);
  const content = text !== null && contrast(text, background) >= TEXT_CONTRAST ? text : readableOn(background);
  return { background: hex(background), content: hex(content) };
}

/**
 * A line colour that would vanish in the surface gets a fine edge: on white a light one such as yellow (below 3:1), in the dark
 * design only a nearly black one (below 1.5:1 to its surface), so the colours of the vehicle types stay without one.
 */
export function edged(colors: LineColors, dark: boolean): boolean {
  const background = number(colors.background);
  return dark ? contrast(background, DARK_SURFACE) < DARK_EDGE_BELOW : contrast(background, WHITE) < EDGE_BELOW;
}
