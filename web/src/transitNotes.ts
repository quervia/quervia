import type { Connection, DataStatus } from "./api";
import { element } from "./dom";
import { DOT } from "./text";
import { timetableNotice, wallOf } from "./transit";
import type { Mode } from "./view";

export interface NoticeState {
  mode: Mode;
  regionalOnly: boolean;
  status: DataStatus | null;
  connections: Connection[] | null;
  /** A rental bicycle is offered, so its source is named. */
  rental: boolean;
}

/** The line below every answer: what the estimate leaves out, or the sources of transit. */
export function footnote({ mode, status, rental }: NoticeState): string {
  if (mode === "bicycle") return "Entfernung und Fahrzeit sind Schätzungen.";
  if (mode === "walk") return "Entfernung und Gehzeit sind Schätzungen.";
  if (mode === "car") return "Entfernung und Fahrzeit sind Schätzungen, ohne aktuelle Verkehrslage, Staus und Baustellen.";
  return [
    status?.transitAttribution ? `${status.transitAttribution}${status.feedVersion ? `${DOT}${status.feedVersion}` : ""}.` : null,
    rental && status?.rentalAttribution ? `${status.rentalAttribution}.` : null,
  ]
    .filter(Boolean)
    .join(" ");
}

/** Whether the answer has live data: the connections say so, or before any the service's status. */
export function hasLiveData({ connections, status }: NoticeState): boolean {
  return connections ? connections.some((connection) => connection.live) : status?.realtime === true;
}

/** "Nur Nahverkehr", the live and timetable lines below the connections and the footnote; only a timetable warning stays above. */
export class TransitNotes {
  readonly regionalOnly = element<HTMLButtonElement>("regional-only");
  private readonly regionalOnlyNote = element<HTMLElement>("regional-only-note");
  private readonly timetableWarning = element<HTMLSpanElement>("timetable-warning");
  private readonly transitNotes = element<HTMLDivElement>("transit-notes");
  private readonly live = element<HTMLSpanElement>("live-notice");
  private readonly timetable = element<HTMLSpanElement>("timetable-notice");
  private readonly footnote = element<HTMLSpanElement>("footnote");

  show(state: NoticeState) {
    // Offered where the service can plan it, and always while it is on, so it can be switched off again.
    this.regionalOnly.hidden = !state.regionalOnly && state.status?.regionalOnly !== true;
    this.regionalOnly.setAttribute("aria-pressed", String(state.regionalOnly));
    this.regionalOnlyNote.hidden = !state.regionalOnly;
    const live = hasLiveData(state);
    const text = live
      ? "Mit Live-Daten, wo Verkehrsbetriebe sie liefern. Ausgefallene Fahrten sind als solche markiert."
      : "Gerade keine Live-Daten – nach Fahrplan, Verspätungen sind nicht berücksichtigt.";
    // A status region: written only when it changes, so it is read out when live data stop or come back and not on every refresh.
    if (this.live.textContent !== text) this.live.textContent = text;
    this.live.classList.toggle("live", live);
    const timetable = timetableNotice(state.status, wallOf(Date.now()).date);
    this.timetableWarning.hidden = timetable?.warning !== true;
    this.timetableWarning.textContent = timetable?.warning ? timetable.text : "";
    this.timetable.hidden = !timetable || timetable.warning;
    this.timetable.textContent = timetable && !timetable.warning ? timetable.text : "";
    this.transitNotes.hidden = state.mode !== "transit";
    this.footnote.textContent = footnote(state);
  }
}
