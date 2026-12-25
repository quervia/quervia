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
  if (found === null || found === undefined) throw new Error(`The page has no ${what}; index.html and the script are out of step.`);
  return found;
}

/** An element of the page by id; a missing one stops the script at once with its name, instead of failing later on null. */
export const element = <T extends HTMLElement>(id: string) => required(document.getElementById(id), `#${id}`) as T;

/** [run] at most once a frame, with the latest value given to it: a pointer reports more moves than the screen shows. */
export function oncePerFrame<T>(run: (value: T) => void): (value: T) => void {
  let next: { value: T } | null = null;
  return (value) => {
    if (next) {
      next.value = value;
      return;
    }
    const waiting = { value };
    next = waiting;
    requestAnimationFrame(() => {
      next = null;
      run(waiting.value);
    });
  };
}

export interface Action {
  label: string;
  run: () => void;
}

/** [text] in a message line, with an optional button. */
export function say(box: HTMLElement, text: string, error = false, action?: Action) {
  box.textContent = text;
  box.classList.toggle("error", error);
  if (action) {
    const next = button(null, action.label);
    next.addEventListener("click", action.run);
    // A space, not a margin: it stays on the line it ends, so a wrapped button starts where the text does.
    box.append("\u2002", next);
  }
}

export const retryWith = (run: () => void): Action => ({ label: "Erneut versuchen", run });
