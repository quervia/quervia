/** Non-breaking space: keeps a number with its unit ("Gleis 2", "1 Umstieg", "+12 Min.") and a middot off a line's start. */
export const NBSP = "\u00A0";

/** Separating dot with a non-breaking space before it, so a wrapped line never begins with "·". */
export const DOT = `${NBSP}· `;
