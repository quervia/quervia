import { existsSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";

/**
 * Who runs this instance, as the imprint and the privacy page name them (§ 5 DDG, Art. 13 GDPR). Kept in one file so
 * a fork names its own operator: $QUERVIA_OPERATOR or web/operator.json if it exists, otherwise operator.example.json with
 * placeholders. Neither real file is committed.
 */
export interface Operator {
  name: string;
  street: string;
  city: string;
  email: string;
}

// The folder of this file (web/); works in Vite's config bundle and in the Playwright tests, which run as ES modules.
const WEB = fileURLToPath(new URL(".", import.meta.url));
// QUERVIA_OPERATOR names the file (absolute path) when it lives outside the checkout; the real operator is never committed.
export const OPERATOR_FILE = process.env.QUERVIA_OPERATOR || join(WEB, "operator.json");
export const OPERATOR_EXAMPLE = join(WEB, "operator.example.json");

export function loadOperator(): Operator & { example: boolean } {
  const example = !existsSync(OPERATOR_FILE);
  const value = JSON.parse(readFileSync(example ? OPERATOR_EXAMPLE : OPERATOR_FILE, "utf8")) as Partial<Operator>;
  for (const key of ["name", "street", "city", "email"] as const) {
    if (typeof value[key] !== "string" || !value[key]!.trim()) throw new Error(`operator: "${key}" is missing`);
  }
  if (!/^[^\s@<>"]+@[^\s@<>"]+$/.test(value.email!)) throw new Error("operator: email is not an address");
  return { ...(value as Operator), example };
}

function escapeHtml(text: string): string {
  return text.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");
}

/** Replaces <!--operator:name--> and <!--operator:address--> in a page. */
export function fillOperator(html: string, operator: Operator): string {
  const address =
    [operator.name, operator.street, operator.city].map(escapeHtml).join("<br />") +
    `<br />E-Mail: <a href="mailto:${escapeHtml(operator.email)}">${escapeHtml(operator.email)}</a>`;
  return html.replace(/<!--operator:name-->/g, escapeHtml(operator.name)).replace(/<!--operator:address-->/g, address);
}
