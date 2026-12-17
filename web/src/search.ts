import { type Place, type Point, search } from "./api";
import { button, el, element, retryWith, say } from "./dom";
import { ServiceError } from "./failures";
import { placeKind } from "./places";
import { DOT } from "./text";

// Same thresholds as the app's PlannerViewModel.
const SUGGEST_FROM = 3;
const SEARCH_FROM = 2;
const SUGGEST_PAUSE_MS = 300;

export type Target = "start" | "destination";

export interface SearchHost {
  /** Where hits are looked for first. */
  near(): Point;
  /** A field got the focus: the next hit or map click goes there. */
  focused(target: Target): void;
  /** A hit was chosen, by pointer or [keyboard]. */
  chosen(target: Target, place: Place, keyboard: boolean): void;
  /** Hits were listed or closed. */
  changed(): void;
}

/**
 * The search in the start and destination fields: hits while typing, Enter at once, arrow keys through the hits. Every new search
 * drops the answer of the one before, so a late answer never replaces a newer one.
 */
export class PlaceSearch {
  readonly inputs: Record<Target, HTMLInputElement> = { start: element("start-query"), destination: element("query") };
  readonly form = element<HTMLFormElement>("search-form");
  private readonly message = element<HTMLDivElement>("search-message");
  private readonly results = element<HTMLUListElement>("results");
  private pause: number | undefined;
  private pending: AbortController | null = null;
  /** The field whose hits are listed. */
  private target: Target = "destination";
  /** The field and text whose hits are listed; Enter on the same text keeps them instead of searching again. */
  private searched = { target: "destination" as Target, text: "" };

  constructor(private readonly host: SearchHost) {
    for (const target of ["start", "destination"] as const) this.listen(target);
    // With two fields a form no longer submits on Enter by itself, so each field handles Enter.
    this.form.addEventListener("submit", (event) => event.preventDefault());
    this.results.addEventListener("keydown", (event) => this.moveThroughHits(event));
  }

  get listing(): boolean {
    return !this.results.hidden;
  }

  /** Stops the search: no request runs, no hits are listed, nothing is said. */
  stop() {
    this.cancel();
    this.close();
    this.say("");
    this.searched = { target: this.target, text: "" };
  }

  fill(labels: Record<Target, string | undefined>) {
    for (const target of ["start", "destination"] as const) this.inputs[target].value = labels[target] ?? "";
  }

  say(text: string, error = false) {
    say(this.message, text, error);
  }

  close() {
    this.results.hidden = true;
    this.results.replaceChildren();
    this.host.changed();
  }

  private cancel() {
    window.clearTimeout(this.pause);
    this.pending?.abort();
    this.pending = null;
  }

  private listen(target: Target) {
    const input = this.inputs[target];
    input.addEventListener("focus", () => this.host.focused(target));
    input.addEventListener("input", () => {
      const text = input.value.trim();
      window.clearTimeout(this.pause);
      if (text.length < SUGGEST_FROM) {
        this.stop();
        return;
      }
      this.pause = window.setTimeout(() => this.find(target, text), SUGGEST_PAUSE_MS);
    });
    input.addEventListener("keydown", (event) => {
      if (event.key === "Enter" && !event.isComposing) {
        event.preventDefault();
        this.searchNow(target);
      }
      if (event.key === "Escape") this.close();
      if (event.key === "ArrowDown" && this.listing && this.target === target) {
        event.preventDefault();
        this.results.querySelector("button")?.focus();
      }
    });
  }

  /** Enter searches at once; hits already shown for exactly this text stay. */
  private searchNow(target: Target) {
    const text = this.inputs[target].value.trim();
    if (text.length < SEARCH_FROM || (this.searched.target === target && text === this.searched.text && this.listing)) return;
    this.find(target, text);
  }

  private async find(target: Target, text: string) {
    this.cancel();
    const controller = new AbortController();
    this.pending = controller;
    this.target = target;
    this.say("Suche …");
    try {
      const places = await search(text, this.host.near(), controller.signal);
      if (this.pending !== controller) return;
      this.pending = null;
      this.searched = { target, text };
      this.show(target, text, places);
    } catch (error) {
      if (this.pending !== controller || (error as Error).name === "AbortError") return;
      this.pending = null;
      this.close();
      const failure = ServiceError.of(error, "search");
      say(this.message, failure.message, true, failure.recovery === "retry" ? retryWith(() => this.find(target, text)) : undefined);
    }
  }

  private show(target: Target, text: string, places: Place[]) {
    this.results.replaceChildren();
    if (places.length === 0) {
      this.close();
      this.say(`Nichts gefunden zu „${text}“. Anders schreiben oder einen Ort in der Nähe dazunehmen.`);
      return;
    }
    this.say(places.length === 1 ? "1 Treffer" : `${places.length} Treffer`);
    for (const place of places) {
      const hit = button(
        null,
        el("span", null, place.name),
        el("br", null),
        el("span", "muted", [placeKind(place.category, place.type), place.locality].filter(Boolean).join(DOT)),
      );
      // From the keyboard (no pointer, detail 0) the focus has to go on, since the hit itself goes away.
      hit.addEventListener("click", (event) => this.host.chosen(target, place, event.detail === 0));
      this.results.append(el("li", null, hit));
    }
    // A search field may not say "expanded" (axe: aria-allowed-attr); the hits are announced through the status line instead.
    this.results.hidden = false;
    this.host.changed();
  }

  private moveThroughHits(event: KeyboardEvent) {
    const buttons = [...this.results.querySelectorAll("button")];
    const index = buttons.indexOf(document.activeElement as HTMLButtonElement);
    if (event.key === "ArrowDown") buttons[Math.min(index + 1, buttons.length - 1)]?.focus();
    else if (event.key === "ArrowUp") (index <= 0 ? this.inputs[this.target] : buttons[index - 1]).focus();
    else if (event.key === "Escape") {
      this.close();
      this.inputs[this.target].focus();
    } else return;
    event.preventDefault();
  }
}
