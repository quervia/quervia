import { required } from "./dom";
import { MODES, type Mode, type ModeField } from "./view";

interface Field {
  tab: HTMLButtonElement;
  time: HTMLElement;
  said: Element;
}

/** The mode fields as a tab list: a click or the arrow keys choose, each shows its mode's duration. */
export class ModeSwitch {
  private readonly tabs = [...document.querySelectorAll<HTMLButtonElement>("[role=tab][data-mode]")];
  private readonly fields = Object.fromEntries(MODES.map((mode) => [mode, this.field(mode)])) as Record<Mode, Field>;

  constructor(select: (mode: Mode) => void) {
    for (const tab of this.tabs) tab.addEventListener("click", () => select(tab.dataset.mode as Mode));
    required(this.tabs[0]?.parentElement, "list of mode fields").addEventListener("keydown", (event) => {
      const visible = this.tabs.filter((tab) => !tab.hidden);
      const index = visible.indexOf(document.activeElement as HTMLButtonElement);
      if (index < 0 || (event.key !== "ArrowRight" && event.key !== "ArrowLeft")) return;
      const next = visible[(index + (event.key === "ArrowRight" ? 1 : visible.length - 1)) % visible.length];
      next.focus();
      next.click();
      event.preventDefault();
    });
  }

  show(fields: ModeField[]) {
    const focused = fields.find((field) => this.fields[field.mode].tab === document.activeElement);
    for (const field of fields) {
      const { tab, time, said } = this.fields[field.mode];
      tab.hidden = field.hidden;
      tab.setAttribute("aria-selected", String(field.selected));
      // Only the chosen field is in the Tab order; the arrow keys move between them.
      tab.tabIndex = field.selected ? 0 : -1;
      time.textContent = field.time;
      time.classList.toggle("reason", field.reason);
      said.textContent = field.said;
    }
    // A field that goes while it has the focus passes it on, so the keyboard does not fall back to the page start.
    const chosen = fields.find((field) => field.selected);
    if (focused?.hidden && chosen) this.focus(chosen.mode);
  }

  focus(mode: Mode) {
    this.fields[mode].tab.focus();
  }

  private field(mode: Mode): Field {
    const tab = required(
      this.tabs.find((it) => it.dataset.mode === mode),
      `mode field "${mode}"`,
    );
    return {
      tab,
      time: required(tab.querySelector<HTMLElement>(".time"), `.time in the "${mode}" field`),
      said: required(tab.querySelector(".time-said"), `.time-said in the "${mode}" field`),
    };
  }
}
