/** Small helpers to build the page's elements without HTML strings, so nothing from a service is ever read as markup. */

/** An element with a class and children; text children become text nodes. */
export function el<K extends keyof HTMLElementTagNameMap>(
  tag: K,
  className: string | null,
  ...children: (Node | string | null)[]
): HTMLElementTagNameMap[K] {
  const node = document.createElement(tag);
  if (className) node.className = className;
  node.append(...children.filter((child): child is Node | string => child !== null));
  return node;
}

/** A button that only acts on a click (never submits a form). */
export function button(className: string | null, ...children: (Node | string | null)[]): HTMLButtonElement {
  const node = el("button", className, ...children);
  node.type = "button";
  return node;
}

const SVG = "http://www.w3.org/2000/svg";

/** A line icon as the app's Glyphs: drawn in the text colour, hidden from screen readers. */
export function icon(...shapes: [string, Record<string, string>][]): SVGSVGElement {
  const svg = document.createElementNS(SVG, "svg");
  svg.setAttribute("viewBox", "0 0 24 24");
  svg.setAttribute("aria-hidden", "true");
  for (const [tag, attributes] of shapes) {
    const shape = document.createElementNS(SVG, tag);
    for (const [name, value] of Object.entries(attributes)) shape.setAttribute(name, value);
    svg.append(shape);
  }
  return svg;
}

/** [found], or a clear failure at start when the page lacks what the script needs ([what], e.g. "#query"). */
export function required<T>(found: T | null | undefined, what: string): T {
  if (found === null || found === undefined) throw new Error(`The page has no ${what}; index.html and main.ts are out of step.`);
  return found;
}
