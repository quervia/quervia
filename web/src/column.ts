import { type Action, element, required, retryWith, say } from "./dom";
import type { ColumnView, PlanMessage } from "./view";

/** What the plan message's buttons do. */
export interface MessageActions {
  retry(): void;
  chooseTime(): void;
  takeTransit(): void;
}

/**
 * The column's own parts: the route header with its buttons, the start's parts, the saved destinations and links, and the line
 * above the answer. On a phone it also measures its bars, so the map fills exactly the room between them (style.css); on a
 * computer the column lies beside the map and they are 0.
 */
export class Column {
  readonly content = element<HTMLDivElement>("content");
  readonly closeButton = element<HTMLButtonElement>("close-route");
  readonly usePosition = element<HTMLButtonElement>("use-position");
  readonly routeEdit = element<HTMLButtonElement>("route-edit");
  private readonly startField = element<HTMLDivElement>("start-field");
  private readonly destinationMark = element<HTMLSpanElement>("destination-mark");
  private readonly routeBar = element<HTMLDivElement>("route-bar");
  private readonly routeTitle = element<HTMLElement>("route-title");
  private readonly routeFrom = element<HTMLSpanElement>("route-from");
  private readonly modesBar = element<HTMLDivElement>("modes");
  private readonly appHint = element<HTMLParagraphElement>("app-hint");
  private readonly legalLinks = element<HTMLParagraphElement>("legal-links");
  private readonly saved = element<HTMLElement>("saved");
  private readonly sheet = element<HTMLDivElement>("sheet");
  private readonly message = element<HTMLDivElement>("plan-message");
  /** The place view's bar and the search take the route header's place on a phone; the one shown is measured. */
  private readonly placeBar = element<HTMLDivElement>("place-bar");
  private readonly searchForm = element<HTMLFormElement>("search-form");
  private readonly phone = window.matchMedia("(max-width: 699px)");
  /** What the message line says, so it is drawn anew only when that changes. */
  private shownMessage: string | null = null;

  constructor() {
    const measure = () => this.measure();
    new ResizeObserver(measure).observe(required(document.querySelector<HTMLElement>(".panel"), ".panel"));
    for (const box of [this.searchForm, this.routeBar, this.placeBar, this.modesBar, this.content]) {
      new ResizeObserver(measure).observe(box);
    }
    this.phone.addEventListener("change", measure);
  }

  show(view: ColumnView) {
    this.routeBar.hidden = !view.header;
    this.startField.hidden = !view.startField;
    this.destinationMark.hidden = !view.destinationMark;
    this.closeButton.hidden = !view.close.shown;
    this.closeButton.setAttribute("aria-label", view.close.label);
    this.closeButton.title = view.close.label;
    this.usePosition.hidden = !view.usePosition;
    this.modesBar.hidden = !view.modes;
    this.sheet.hidden = !view.sheet;
    this.saved.hidden = !view.saved;
    this.appHint.hidden = !view.appHint;
    this.legalLinks.hidden = !view.legal;
    if (view.title) {
      this.routeTitle.textContent = view.title.destination;
      this.routeFrom.textContent = view.title.from;
    }
    for (const [name, on] of Object.entries(view.body)) document.body.classList.toggle(name, on);
  }

  say(text: string, error = false) {
    this.shownMessage = null;
    say(this.message, text, error);
  }

  /** The line above the answer; drawn anew only when it changed, so a focused "Erneut versuchen" keeps the focus. */
  showMessage(message: PlanMessage, actions: MessageActions) {
    const key = JSON.stringify(message);
    if (this.shownMessage === key) return;
    const action: Action | undefined =
      message.recovery === "retry"
        ? retryWith(actions.retry)
        : message.recovery === "time"
          ? { label: "Andere Zeit wählen", run: actions.chooseTime }
          : message.recovery === "transit"
            ? { label: "Mit Bus und Bahn", run: actions.takeTransit }
            : undefined;
    say(this.message, message.text, message.error, action);
    this.shownMessage = key;
  }

  measure() {
    const height = (box: HTMLElement) => (this.phone.matches && !box.hidden ? `${box.getBoundingClientRect().height}px` : "0px");
    const shownBar = [this.placeBar, this.routeBar, this.searchForm].find((bar) => !bar.hidden) ?? this.searchForm;
    const root = document.documentElement.style;
    root.setProperty("--bar-h", height(shownBar));
    root.setProperty("--content-h", height(this.content));
    root.setProperty("--modes-h", height(this.modesBar));
  }
}
