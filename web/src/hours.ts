/**
 * A place's OSM `opening_hours`, read in the browser as the app's OpeningHours.kt reads them: open or closed at a
 * moment in Köln time, the week as the place view lists it, and the app's wording. The app uses Simon Poole's parser; this file
 * reads the same syntax itself, as leniently as that parser does, and applies the same rules: a later rule for a day replaces
 * the earlier ones, "," adds, "off" closes, "||" applies only to days no rule named. What needs more than the text gives
 * (sunrise, school holidays, "every 30 minutes", offsets of weekdays, Easter) is not guessed: [parseHours] returns null and the
 * place view shows the text as it is. web/src/generated/opening-hours.json holds the app's own answers for many hours and
 * moments; the website's tests check this file against every one (the app's WebOpeningHoursTest keeps it current).
 */

/** A local date and time in Köln: the day as days since 1970-01-01 and the minutes after its midnight. */
export interface LocalTime {
  day: number;
  minute: number;
}

export type OpenState = { open: true; until: number | null } | { open: false; opens: number | null };

export interface OpeningDay {
  days: string;
  text: string;
  today: boolean;
}

interface Span {
  start: number;
  end: number;
  openEnded: boolean;
}

interface DateSpec {
  year: number | null;
  month: number | null;
  day: number | null;
}

interface DateRange {
  start: DateSpec;
  end: DateSpec | null;
}

interface Rule {
  years: { start: number; end: number; interval: number }[];
  dates: DateRange[];
  weeks: { start: number; end: number; interval: number }[];
  days: { start: number; end: number; nths: [number, number][] }[];
  holidays: number[];
  times: Span[];
  allDay: boolean;
  modifier: "open" | "closed" | "off" | "unknown" | null;
  comment: boolean;
  additive: boolean;
  fallback: boolean;
}

const MINUTES_PER_DAY = 1440;
/** How far ahead the next opening or closing is looked for; a day before is included for hours past midnight. */
const HORIZON_DAYS = 8;
/** How soon before closing the place view warns "Schließt bald". */
export const CLOSING_SOON_MINUTES = 30;
const DAY_NAMES = ["Mo", "Di", "Mi", "Do", "Fr", "Sa", "So"];
const WEEKDAY_WORDS: Record<string, number> = { mo: 0, tu: 1, we: 2, th: 3, fr: 4, sa: 5, su: 6, di: 1, mi: 2, do: 3, so: 6 };
const MONTH_WORDS = ["jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"];
const MODIFIERS = new Set(["open", "closed", "off", "unknown"]);

// --- Calendar ---------------------------------------------------------------------------------------------------------

function civil(day: number): { year: number; month: number; date: number; weekday: number } {
  const d = new Date(day * 86_400_000);
  return { year: d.getUTCFullYear(), month: d.getUTCMonth() + 1, date: d.getUTCDate(), weekday: (d.getUTCDay() + 6) % 7 };
}

export function dayNumber(year: number, month: number, date: number): number {
  return Math.round(Date.UTC(year, month - 1, date) / 86_400_000);
}

function monthLength(year: number, month: number): number {
  return new Date(Date.UTC(year, month, 0)).getUTCDate();
}

function isoWeek(day: number): number {
  const { weekday } = civil(day);
  const thursday = day - weekday + 3;
  const { year } = civil(thursday);
  return Math.floor((thursday - dayNumber(year, 1, 1)) / 7) + 1;
}

/** Gauss's rule for the Gregorian calendar (anonymous Gregorian algorithm). */
function easterSunday(year: number): number {
  const a = year % 19;
  const b = Math.floor(year / 100);
  const c = year % 100;
  const d = Math.floor(b / 4);
  const e = b % 4;
  const f = Math.floor((b + 8) / 25);
  const g = Math.floor((b - f + 1) / 3);
  const h = (19 * a + b - d - g + 15) % 30;
  const i = Math.floor(c / 4);
  const k = c % 4;
  const l = (32 + 2 * e + 2 * i - h - k) % 7;
  const m = Math.floor((a + 11 * h + 22 * l) / 451);
  const month = Math.floor((h + l - 7 * m + 114) / 31);
  const date = ((h + l - 7 * m + 114) % 31) + 1;
  return dayNumber(year, month, date);
}

/** The public holidays of all of Germany. */
export function isPublicHoliday(day: number): boolean {
  const { year, month, date } = civil(day);
  if (
    [
      [1, 1],
      [5, 1],
      [10, 3],
      [12, 25],
      [12, 26],
    ].some(([m, d]) => m === month && d === date)
  )
    return true;
  return [-2, 1, 39, 50].includes(day - easterSunday(year));
}

// --- Reading the text -------------------------------------------------------------------------------------------------

type Token =
  | { kind: "number"; value: number; text: string }
  | { kind: "word"; value: string }
  | { kind: "comment" }
  | { kind: "symbol"; value: string };

class Unreadable extends Error {}

function tokens(text: string): Token[] {
  const out: Token[] = [];
  let i = 0;
  while (i < text.length) {
    const char = text[i];
    if (/\s/.test(char)) {
      i++;
    } else if (/[0-9]/.test(char)) {
      let j = i;
      while (j < text.length && /[0-9]/.test(text[j])) j++;
      out.push({ kind: "number", value: Number(text.slice(i, j)), text: text.slice(i, j) });
      i = j;
    } else if (/[A-Za-z]/.test(char)) {
      let j = i;
      while (j < text.length && /[A-Za-z]/.test(text[j])) j++;
      out.push({ kind: "word", value: text.slice(i, j).toLowerCase() });
      i = j;
    } else if (char === '"') {
      const end = text.indexOf('"', i + 1);
      if (end < 0) throw new Unreadable();
      out.push({ kind: "comment" });
      i = end + 1;
    } else if (text.startsWith("||", i)) {
      out.push({ kind: "symbol", value: "||" });
      i += 2;
    } else if ("-–;,:.+/[]".includes(char)) {
      out.push({ kind: "symbol", value: char === "–" ? "-" : char });
      i++;
    } else {
      throw new Unreadable();
    }
  }
  return out;
}

class Reader {
  private at = 0;
  constructor(private readonly list: Token[]) {}

  peek(offset = 0): Token | undefined {
    return this.list[this.at + offset];
  }

  next(): Token {
    const token = this.list[this.at++];
    if (!token) throw new Unreadable();
    return token;
  }

  done(): boolean {
    return this.at >= this.list.length;
  }

  isSymbol(value: string, offset = 0): boolean {
    const token = this.peek(offset);
    return token?.kind === "symbol" && token.value === value;
  }

  take(value: string): boolean {
    if (!this.isSymbol(value)) return false;
    this.at++;
    return true;
  }

  expect(value: string) {
    if (!this.take(value)) throw new Unreadable();
  }

  number(): number {
    const token = this.next();
    if (token.kind !== "number") throw new Unreadable();
    return token.value;
  }
}

const isWord = (token: Token | undefined, test: (word: string) => boolean) => token?.kind === "word" && test(token.value);
const isMonth = (token: Token | undefined) => isWord(token, (word) => MONTH_WORDS.includes(word));
const isWeekday = (token: Token | undefined) => isWord(token, (word) => word in WEEKDAY_WORDS);
const isYear = (token: Token | undefined) => token?.kind === "number" && token.text.length === 4;

/** A number at [offset] that is a day of a month, not the hour of a time ("Dec 24 10:00", "Jan 01: off"). */
function isDay(reader: Reader, offset: number): boolean {
  const token = reader.peek(offset);
  if (token?.kind !== "number" || isYear(token)) return false;
  const clock = (reader.isSymbol(":", offset + 1) || reader.isSymbol(".", offset + 1)) && reader.peek(offset + 2)?.kind === "number";
  return !clock;
}

/** A selector that only the app's parser reads but the app does not evaluate (school holidays, sunrise, Easter, …). */
class Unsupported extends Error {}

function readDate(reader: Reader, previous: DateSpec | null): DateSpec {
  let year: number | null = null;
  if (isYear(reader.peek()) && isMonth(reader.peek(1))) year = reader.number();
  if (isMonth(reader.peek())) {
    const month = MONTH_WORDS.indexOf((reader.next() as { value: string }).value) + 1;
    const day = isDay(reader, 0) ? reader.number() : null;
    return { year, month, day };
  }
  if (isWord(reader.peek(), (word) => word === "easter")) throw new Unsupported();
  // A day without its month takes the one before it ("Dec 24-26,31").
  if (reader.peek()?.kind === "number" && previous) return { year: previous.year, month: previous.month, day: reader.number() };
  throw new Unreadable();
}

function readDates(reader: Reader): DateRange[] {
  const ranges: DateRange[] = [];
  let previous: DateSpec | null = null;
  for (;;) {
    const start = readDate(reader, previous);
    let end: DateSpec | null = null;
    if (
      reader.isSymbol("-") &&
      (isMonth(reader.peek(1)) || isYear(reader.peek(1)) || (reader.peek(1)?.kind === "number" && start.day !== null))
    ) {
      reader.next();
      if (isMonth(reader.peek()) || isYear(reader.peek())) end = readDate(reader, null);
      else end = { year: null, month: null, day: reader.number() };
    }
    ranges.push({ start, end });
    previous = end?.month ? end : start;
    if (reader.isSymbol(",") && (isMonth(reader.peek(1)) || isDay(reader, 1))) {
      reader.next();
      continue;
    }
    return ranges;
  }
}

function readNumberRanges(reader: Reader): { start: number; end: number; interval: number }[] {
  const ranges: { start: number; end: number; interval: number }[] = [];
  for (;;) {
    const start = reader.number();
    let end = start;
    let interval = 0;
    if (reader.take("-")) end = reader.number();
    else if (reader.take("+")) end = Number.MAX_SAFE_INTEGER;
    if (reader.take("/")) interval = reader.number();
    ranges.push({ start, end, interval });
    if (reader.isSymbol(",") && reader.peek(1)?.kind === "number") {
      reader.next();
      continue;
    }
    return ranges;
  }
}

function readNth(reader: Reader): number {
  const negative = reader.take("-");
  const value = reader.number();
  if (value < 1 || value > 5) throw new Unreadable();
  return negative ? -value : value;
}

function readWeekdays(reader: Reader, rule: Rule) {
  for (;;) {
    const token = reader.next() as { kind: "word"; value: string };
    if (token.value === "ph") {
      let offset = 0;
      if (
        (reader.isSymbol("+") || reader.isSymbol("-")) &&
        reader.peek(1)?.kind === "number" &&
        isWord(reader.peek(2), (w) => w === "day" || w === "days")
      ) {
        let sign = 1;
        if (reader.take("-")) sign = -1;
        else reader.next();
        offset = sign * reader.number();
        reader.next();
      }
      rule.holidays.push(offset);
    } else if (token.value === "sh") {
      throw new Unsupported();
    } else {
      const start = WEEKDAY_WORDS[token.value];
      let end = start;
      if (reader.isSymbol("-") && isWeekday(reader.peek(1))) {
        reader.next();
        end = WEEKDAY_WORDS[(reader.next() as { value: string }).value];
      }
      const nths: [number, number][] = [];
      if (reader.take("[")) {
        do {
          const first = readNth(reader);
          let last = first;
          if (reader.take("-")) last = readNth(reader);
          nths.push([first, last]);
        } while (reader.take(","));
        reader.expect("]");
      }
      // "Mo +1 day": an offset of weekdays is read by the app's parser but not evaluated.
      if (
        (reader.isSymbol("+") || reader.isSymbol("-")) &&
        reader.peek(1)?.kind === "number" &&
        isWord(reader.peek(2), (w) => w === "day" || w === "days")
      ) {
        throw new Unsupported();
      }
      rule.days.push({ start, end, nths });
    }
    const day = (token: Token | undefined) => isWeekday(token) || isWord(token, (w) => w === "ph" || w === "sh");
    if (reader.isSymbol(",") && day(reader.peek(1))) {
      reader.next();
      continue;
    }
    // "PH Mo-Fr": holidays and weekdays also follow each other without a comma.
    if (day(reader.peek())) continue;
    return;
  }
}

/** Minutes of a clock time: "9", "09:00", "9.30". */
function readClock(reader: Reader): number {
  if (reader.peek()?.kind === "word") throw new Unsupported(); // sunrise, sunset, dawn, dusk
  const token = reader.next();
  if (token.kind !== "number" || token.text.length > 2) throw new Unreadable();
  let minutes = 0;
  if ((reader.isSymbol(":") || reader.isSymbol(".")) && reader.peek(1)?.kind === "number") {
    reader.next();
    const part = reader.next() as { value: number; text: string };
    if (part.text.length !== 2 || part.value > 59) throw new Unreadable();
    minutes = part.value;
  }
  return token.value * 60 + minutes;
}

function readTimes(reader: Reader, rule: Rule) {
  for (;;) {
    const start = readClock(reader);
    if (start > MINUTES_PER_DAY) throw new Unreadable();
    if (reader.take("+")) {
      rule.times.push({ start, end: 0, openEnded: true });
    } else if (reader.take("-")) {
      const end = readClock(reader);
      if (end > 2 * MINUTES_PER_DAY) throw new Unreadable();
      if (reader.take("+")) rule.times.push({ start, end: 0, openEnded: true });
      else if (reader.isSymbol("/")) throw new Unsupported();
      else rule.times.push({ start, end, openEnded: false });
    } else {
      // A point in time, as for a departure, says nothing about being open.
      throw new Unsupported();
    }
    if (reader.isSymbol(",") && reader.peek(1)?.kind === "number" && !isYear(reader.peek(1))) {
      reader.next();
      continue;
    }
    return;
  }
}

function readRule(reader: Reader, additive: boolean, fallback: boolean): Rule {
  const rule: Rule = {
    years: [],
    dates: [],
    weeks: [],
    days: [],
    holidays: [],
    times: [],
    allDay: false,
    modifier: null,
    comment: false,
    additive,
    fallback,
  };
  if (reader.done() || reader.isSymbol(";") || reader.isSymbol("||") || reader.isSymbol(",")) return rule;
  // 24/7
  if (reader.peek()?.kind === "number" && (reader.peek() as { value: number }).value === 24 && reader.isSymbol("/", 1)) {
    reader.next();
    reader.next();
    if (reader.number() !== 7) throw new Unreadable();
    rule.allDay = true;
  } else {
    if (isYear(reader.peek()) && !isMonth(reader.peek(1))) {
      for (const range of readNumberRanges(reader)) rule.years.push(range);
    }
    if (isMonth(reader.peek()) || (isYear(reader.peek()) && isMonth(reader.peek(1))) || isWord(reader.peek(), (w) => w === "easter")) {
      rule.dates = readDates(reader);
    }
    if (isWord(reader.peek(), (w) => w === "week")) {
      reader.next();
      rule.weeks = readNumberRanges(reader);
    }
    if (rule.years.length || rule.dates.length || rule.weeks.length) reader.take(":");
    if (isWeekday(reader.peek()) || isWord(reader.peek(), (w) => w === "ph" || w === "sh")) {
      readWeekdays(reader, rule);
      reader.take(":");
    }
    if (reader.peek()?.kind === "number" || isWord(reader.peek(), (w) => /^(sunrise|sunset|dawn|dusk)$/.test(w))) readTimes(reader, rule);
  }
  if (isWord(reader.peek(), (w) => MODIFIERS.has(w))) rule.modifier = (reader.next() as { value: string }).value as Rule["modifier"];
  if (reader.peek()?.kind === "comment") {
    reader.next();
    rule.comment = true;
  }
  return rule;
}

function readRules(text: string): Rule[] {
  const reader = new Reader(tokens(text));
  const rules: Rule[] = [];
  let additive = false;
  let fallback = false;
  for (;;) {
    rules.push(readRule(reader, additive, fallback));
    if (reader.done()) return rules;
    const separator = reader.next() as { kind: string; value: string };
    if (separator.kind !== "symbol" || ![";", ",", "||"].includes(separator.value)) throw new Unreadable();
    additive = separator.value === ",";
    fallback = separator.value === "||";
  }
}

// --- The rules applied ------------------------------------------------------------------------------------------------

type Range = [number, number];

function inYears(rule: Rule, day: number): boolean {
  if (!rule.years.length) return true;
  const { year } = civil(day);
  return rule.years.some(({ start, end, interval }) => year >= start && year <= end && (interval <= 1 || (year - start) % interval === 0));
}

function inWeeks(rule: Rule, day: number): boolean {
  if (!rule.weeks.length) return true;
  const week = isoWeek(day);
  return rule.weeks.some(({ start, end, interval }) => week >= start && week <= end && (interval <= 1 || (week - start) % interval === 0));
}

function inDates(rule: Rule, day: number): boolean {
  if (!rule.dates.length) return true;
  const { year, month, date } = civil(day);
  const key = (y: number, m: number, d: number) => y * 10_000 + m * 100 + d;
  return rule.dates.some(({ start, end }) => {
    const startMonth = start.month!;
    const startDay = start.day ?? 1;
    const endMonth = end ? (end.month ?? startMonth) : startMonth;
    const endDay = end ? (end.day ?? 31) : (start.day ?? 31);
    const endYear = end?.year ?? start.year;
    if (start.year !== null) {
      const today = key(year, month, date);
      return today >= key(start.year, startMonth, startDay) && today <= key(endYear ?? start.year, endMonth, endDay);
    }
    const today = month * 100 + date;
    const from = startMonth * 100 + startDay;
    const to = endMonth * 100 + endDay;
    return from <= to ? today >= from && today <= to : today >= from || today <= to;
  });
}

function inDays(rule: Rule, day: number): boolean {
  if (!rule.days.length && !rule.holidays.length) return true;
  const { year, month, date, weekday } = civil(day);
  const weekdays = rule.days.some(({ start, end, nths }) => {
    const inRange = start <= end ? weekday >= start && weekday <= end : weekday >= start || weekday <= end;
    if (!inRange) return false;
    if (!nths.length) return true;
    const fromStart = Math.floor((date - 1) / 7) + 1;
    const fromEnd = -(Math.floor((monthLength(year, month) - date) / 7) + 1);
    return nths.some(([first, last]) => (fromStart >= first && fromStart <= last) || (fromEnd >= first && fromEnd <= last));
  });
  return weekdays || rule.holidays.some((offset) => isPublicHoliday(day - offset));
}

function spans(rule: Rule): Range[] {
  if (rule.allDay || !rule.times.length) return [[0, MINUTES_PER_DAY]];
  return rule.times.filter((span) => !span.openEnded).map(({ start, end }) => [start, end <= start ? end + MINUTES_PER_DAY : end]);
}

/** Open ranges less the closed ones, both as [start, end) in minutes of one day. */
function minus(ranges: Range[], removed: Range[]): Range[] {
  return ranges.flatMap((range) =>
    removed.reduce<Range[]>(
      (pieces, [cutStart, cutEnd]) =>
        pieces.flatMap(([start, end]) => {
          if (cutEnd <= start || cutStart >= end) return [[start, end]];
          return [
            [start, cutStart],
            [cutEnd, end],
          ].filter(([a, b]) => b > a) as Range[];
        }),
      [range],
    ),
  );
}

function merged(ranges: Range[]): Range[] {
  const result: Range[] = [];
  for (const [start, end] of ranges.filter(([a, b]) => a < b).sort((a, b) => a[0] - b[0])) {
    const last = result[result.length - 1];
    if (last && start <= last[1]) last[1] = Math.max(last[1], end);
    else result.push([start, end]);
  }
  return result;
}

export class OpeningHours {
  private constructor(
    readonly text: string,
    private readonly rules: Rule[],
  ) {}

  /** The hours, or null when the text cannot be read or needs more than it gives (see the file). */
  static parse(text: string | null | undefined): OpeningHours | null {
    if (!text?.trim() || text.length > 255) return null;
    try {
      const rules = readRules(text.trim());
      return rules.length ? new OpeningHours(text.trim(), rules) : null;
    } catch {
      return null;
    }
  }

  /** "PH" appears: holidays of single states may differ. */
  get mentionsHolidays(): boolean {
    return this.rules.some((rule) => rule.holidays.length > 0);
  }

  private schedule(day: number): { open: Range[]; unknown: Range[] } {
    let open: Range[] = [];
    let unknown: Range[] = [];
    let matched = false;
    for (const rule of this.rules) {
      if (rule.fallback && matched) continue;
      if (!(inYears(rule, day) && inWeeks(rule, day) && inDates(rule, day) && inDays(rule, day))) continue;
      const times = spans(rule);
      const closing = rule.modifier === "off" || rule.modifier === "closed";
      // A day without times but with a remark ("nach Vereinbarung") says nothing certain.
      const commentOnly = !rule.times.length && !rule.allDay && !closing && rule.comment;
      const kind = commentOnly || rule.modifier === "unknown" ? "unknown" : closing ? "closed" : "open";
      const openEnded: Range[] = rule.times.filter((span) => span.openEnded).map((span) => [span.start, MINUTES_PER_DAY]);
      if (!rule.additive || !matched) {
        if (kind === "open") {
          open = times;
          unknown = openEnded;
        } else if (kind === "unknown") {
          open = [];
          unknown = times;
        } else if (!rule.times.length) {
          open = [];
          unknown = [];
        } else {
          open = minus(open, times);
          unknown = minus(unknown, times);
        }
      } else if (kind === "open") {
        open = [...open, ...times];
        unknown = [...unknown, ...openEnded];
      } else if (kind === "unknown") {
        unknown = [...unknown, ...times];
      } else {
        open = minus(open, times);
        unknown = minus(unknown, times);
      }
      matched = true;
    }
    return { open, unknown };
  }

  /** Open or closed at [time]; null where the hours are unknown then. Times in the result are absolute minutes (day × 1440 + minute). */
  stateAt(time: LocalTime): OpenState | null {
    const now = time.day * MINUTES_PER_DAY + time.minute;
    const from = time.day - 1;
    const open: Range[] = [];
    const unknown: Range[] = [];
    for (let day = from; day <= from + HORIZON_DAYS; day++) {
      const { open: o, unknown: u } = this.schedule(day);
      for (const [a, b] of o) open.push([day * MINUTES_PER_DAY + a, day * MINUTES_PER_DAY + b]);
      for (const [a, b] of u) unknown.push([day * MINUTES_PER_DAY + a, day * MINUTES_PER_DAY + b]);
    }
    const openMerged = merged(open);
    if (unknown.some(([a, b]) => now >= a && now < b)) return null;
    const horizon = (from + HORIZON_DAYS) * MINUTES_PER_DAY;
    const current = openMerged.find(([a, b]) => now >= a && now < b);
    if (current) return { open: true, until: current[1] < horizon ? current[1] : null };
    // A closing day may still be unknown in parts; the next opening is then not certain either.
    const next = openMerged.find(([a]) => a > now)?.[0] ?? null;
    const later = unknown.filter(([a]) => a > now).map(([a]) => a);
    const nextUnknown = later.length ? Math.min(...later) : null;
    return { open: false, opens: next !== null && (nextUnknown === null || next < nextUnknown) ? next : null };
  }

  /** The week from [today]'s Monday, days with the same hours joined ("Mo–Fr 08:00–18:00"). */
  week(today: number): OpeningDay[] {
    const monday = today - civil(today).weekday;
    const days = [0, 1, 2, 3, 4, 5, 6].map((i) => dayText(this.schedule(monday + i)));
    const result: OpeningDay[] = [];
    let first = 0;
    for (let index = 0; index < 7; index++) {
      if (index !== 6 && days[index + 1] === days[index]) continue;
      const label = first === index ? DAY_NAMES[first] : `${DAY_NAMES[first]}${index - first === 1 ? ", " : "–"}${DAY_NAMES[index]}`;
      result.push({ days: label, text: days[index], today: today >= monday + first && today <= monday + index });
      first = index + 1;
    }
    return result;
  }
}

function clockText(minutes: number): string {
  const inDay = minutes === MINUTES_PER_DAY ? MINUTES_PER_DAY : minutes % MINUTES_PER_DAY;
  return `${String(Math.floor(inDay / 60)).padStart(2, "0")}:${String(inDay % 60).padStart(2, "0")}`;
}

function dayText({ open, unknown }: { open: Range[]; unknown: Range[] }): string {
  if (unknown.length && !open.length) return "unbekannt";
  if (!open.length) return "geschlossen";
  return (
    merged(open.map(([a, b]) => [a, b] as Range))
      .map(([start, end]) => (start === 0 && end >= MINUTES_PER_DAY ? "24 Stunden" : `${clockText(start)}–${clockText(end)}`))
      .join(", ") + (unknown.length ? ", sonst unbekannt" : "")
  );
}

// --- Wording, as the app's -------------------------------------------------------------------------------------------

const clock = (absolute: number) => clockText(((absolute % MINUTES_PER_DAY) + MINUTES_PER_DAY) % MINUTES_PER_DAY);
const dayOf = (absolute: number) => Math.floor(absolute / MINUTES_PER_DAY);

function dayWord(day: number, today: number): string {
  return day === today + 1 ? "morgen" : DAY_NAMES[civil(day).weekday];
}

/** "18:00", "02:00" past midnight for the evening's opening, else with the day: "morgen 18:00", "Mo 18:00". */
function closingText(until: number, now: LocalTime): string {
  const day = dayOf(until);
  const minute = until - day * MINUTES_PER_DAY;
  if (day === now.day || (day === now.day + 1 && minute <= 6 * 60)) return clock(until);
  return `${dayWord(day, now.day)} ${clock(until)}`;
}

const minutesBetween = (now: LocalTime, absolute: number) => absolute - (now.day * MINUTES_PER_DAY + now.minute);

function opensText(opens: number, now: LocalTime): string {
  return `öffnet ${dayOf(opens) === now.day ? "" : `${dayWord(dayOf(opens), now.day)} `}um ${clock(opens)}`;
}

/** The status line of the place view, e.g. "Geöffnet · bis 18:00" or "Geschlossen · öffnet morgen um 09:00". */
export function openStateText(state: OpenState, now: LocalTime): string {
  if (state.open) {
    if (state.until === null) return "Geöffnet";
    if (minutesBetween(now, state.until) <= CLOSING_SOON_MINUTES) return `Schließt bald · um ${clock(state.until)}`;
    return `Geöffnet · bis ${closingText(state.until, now)}`;
  }
  return state.opens === null ? "Geschlossen" : `Geschlossen · ${opensText(state.opens, now)}`;
}

/** The planning's line to its destination, short: the coloured word and what follows it. */
export function openStateShort(state: OpenState, now: LocalTime): [string, string | null] {
  if (state.open) {
    if (state.until === null) return ["Geöffnet", null];
    if (minutesBetween(now, state.until) <= CLOSING_SOON_MINUTES) return ["Schließt bald", `um ${clock(state.until)}`];
    return ["Geöffnet", `bis ${closingText(state.until, now)}`];
  }
  // "öffnet", not "ab": "Geschlossen ab 06:00" would read as closing at six.
  return ["Geschlossen", state.opens === null ? null : `· ${opensText(state.opens, now)}`];
}

/** Open without a warning: closing soon counts as a warning like closed. */
export function openWithoutWarning(state: OpenState, now: LocalTime): boolean {
  return state.open && (state.until === null || minutesBetween(now, state.until) > CLOSING_SOON_MINUTES);
}

/** "2026-11-25" and "10:00" as a [LocalTime]. */
export function localTime(date: string, time: string): LocalTime {
  const [y, m, d] = date.split("-").map(Number);
  const [h, min] = time.split(":").map(Number);
  return { day: dayNumber(y, m, d), minute: h * 60 + min };
}
