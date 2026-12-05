import { element, required } from "./dom";
import { shortTimeLabel, type TransitTime, timeChoice, timeLabel, wallOf } from "./transit";

export interface TimeHost {
  current(): TransitTime;
  chosen(time: TransitTime): void;
}

/** The form for the transit time: now, a departure or an arrival, on a day and at a time in Köln. */
export class TimeForm {
  readonly button = element<HTMLButtonElement>("time-button");
  private readonly label = element<HTMLSpanElement>("time-label");
  private readonly form = element<HTMLFormElement>("time-form");
  private readonly fields = element<HTMLDivElement>("time-fields");
  private readonly date = element<HTMLInputElement>("time-date");
  private readonly time = element<HTMLInputElement>("time-time");
  private readonly error = element<HTMLDivElement>("time-error");

  constructor(private readonly host: TimeHost) {
    this.button.addEventListener("click", () => this.open(this.form.hidden !== false));
    element("time-cancel").addEventListener("click", () => this.close());
    this.form.addEventListener("change", () => this.showFields());
    this.form.addEventListener("submit", (event) => {
      event.preventDefault();
      this.submit();
    });
  }

  /** Short as in the app ("Ab jetzt", "An morgen 09:30"), so "Früher" still fits beside it; in full on hover. */
  showLabel() {
    const time = this.host.current();
    this.label.textContent = shortTimeLabel(time, wallOf(Date.now()).date);
    this.button.title = timeLabel(time);
  }

  open(open: boolean) {
    this.form.hidden = !open;
    this.button.setAttribute("aria-expanded", String(open));
    if (!open) return;
    const time = this.host.current();
    const wall = time.kind === "now" ? wallOf(Date.now()) : time.wall;
    required(this.kindInput(`[value=${time.kind}]`), `time choice "${time.kind}"`).checked = true;
    this.date.value = wall.date;
    this.time.value = wall.time;
    this.error.hidden = true;
    this.showFields();
    this.kindInput(":checked")?.focus();
  }

  private close() {
    this.open(false);
    this.button.focus();
  }

  private kindInput(which: string) {
    return this.form.querySelector<HTMLInputElement>(`input[name=time-kind]${which}`);
  }

  private selectedKind(): TransitTime["kind"] {
    return (this.kindInput(":checked")?.value ?? "now") as TransitTime["kind"];
  }

  private showFields() {
    this.fields.hidden = this.selectedKind() === "now";
  }

  private submit() {
    const time = timeChoice(this.selectedKind(), { date: this.date.value, time: this.time.value });
    if ("error" in time) {
      this.error.textContent = time.error;
      this.error.hidden = false;
      return;
    }
    this.close();
    this.host.chosen(time);
  }
}
