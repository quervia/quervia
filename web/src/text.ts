/** Non-breaking space: keeps a number with its unit ("Gleis 2", "1 Umstieg", "+12 Min.") and a middot off a line's start. */
export const NBSP = "\u00A0";

/** Separating dot with a non-breaking space before it, so a wrapped line never begins with "·". */
export const DOT = `${NBSP}· `;

export function durationMinutes(total: number): string {
  if (total < 60) return `${total}${NBSP}Min.`;
  return total % 60 === 0 ? `${total / 60}${NBSP}Std.` : `${Math.floor(total / 60)}${NBSP}Std. ${total % 60}${NBSP}Min.`;
}

/** The same in full words for a screen reader: „2 Stunden 35 Minuten“. */
export function spokenMinutes(total: number): string {
  const hours = Math.floor(total / 60);
  const minutes = total % 60 === 1 ? "eine Minute" : `${total % 60} Minuten`;
  if (hours === 0) return minutes;
  const spoken = hours === 1 ? "1 Stunde" : `${hours} Stunden`;
  return total % 60 === 0 ? spoken : `${spoken} ${minutes}`;
}
