import type { Connection } from "./api";
import { connectionRow, pendingRow, tripView } from "./connections";
import { element } from "./dom";
import { cancelled, type PageDirection, punctuality } from "./transit";
import type { TransitSearch } from "./transitSearch";

const DIRECTIONS = ["earlier", "later"] as const;
const PAGE_LABELS: Record<PageDirection, { idle: string; busy: string }> = {
  earlier: { idle: "Früher", busy: "Frühere Verbindungen werden gesucht …" },
  later: { idle: "Später", busy: "Spätere Verbindungen werden gesucht …" },
};

export interface ListHost {
  transitShown(): boolean;
  names(): { start: string; destination: string };
  dark(): boolean;
  /** The column follows the state. */
  render(): void;
  /** The map shows the shown connection. */
  draw(): void;
  /** The map frames the shown connection. */
  frame(): void;
  /** The notes below the connections follow. */
  notes(): void;
}

/**
 * The connections as rows with their line bands: Bike & Ride and the rental bicycle at the end of them, a quiet stand-in while
 * they are asked; or, once one is opened, the trip in its place. The map follows the row under the pointer or the keyboard.
 */
export class TransitList {
  private readonly card = element<HTMLElement>("connections");
  private readonly header = element<HTMLDivElement>("transit-header");
  private readonly list = element<HTMLOListElement>("connection-list");
  private readonly suggestions = element<HTMLOListElement>("suggestion-list");
  private readonly trip = element<HTMLElement>("trip");
  private readonly pageButtons: Record<PageDirection, HTMLButtonElement> = { earlier: element("earlier"), later: element("later") };
  private readonly pageNotices: Record<PageDirection, HTMLSpanElement> = {
    earlier: element("earlier-notice"),
    later: element("later-notice"),
  };
  /** The row of each listed connection, so pointing at one marks it without drawing the list anew (which would lose the focus). */
  private readonly rows = new Map<Connection, HTMLLIElement>();
  /** The row under the pointer or the keyboard. */
  private pointed: Connection | null = null;
  /** Rides of the open trip whose passed stops are shown. */
  private openStops = new Set<number>();
  /** Where the list was scrolled when the trip opened, so going back lands at the same place. */
  private listScroll = 0;

  constructor(
    private readonly search: TransitSearch,
    private readonly content: HTMLElement,
    private readonly host: ListHost,
  ) {
    for (const direction of DIRECTIONS) this.pageButtons[direction].addEventListener("click", () => this.loadMore(direction));
    this.trip.addEventListener("keydown", (event) => {
      if (event.key === "Escape" && search.state.open) this.closeTrip();
    });
  }

  /** The open trip; else, while the list is shown, the row under the pointer or the keyboard, else the first that runs. */
  shown(): Connection | null {
    const { connections, open } = this.search.state;
    if (!this.host.transitShown() || !connections) return null;
    return open ?? this.pointed ?? connections.find((connection) => !cancelled(connection)) ?? null;
  }

  /** Drops what the list showed; the search was cleared or asks anew. */
  clear() {
    this.pointed = null;
    this.rows.clear();
    this.list.replaceChildren();
    this.suggestions.replaceChildren();
    this.trip.replaceChildren();
    this.trip.hidden = true;
    this.hidePageNotices();
  }

  showCard(shown: boolean) {
    this.card.hidden = !shown;
  }

  showHeader() {
    this.header.hidden = !this.host.transitShown() || this.search.state.open !== null;
  }

  /** The rows, and the open trip in their place. */
  show() {
    this.showList();
    const open = this.search.state.open;
    this.trip.hidden = !(open !== null && this.host.transitShown());
    if (open) {
      // A live refresh draws the trip anew; the keyboard stays on the same control.
      const controls = () => [...this.trip.querySelectorAll<HTMLElement>("button, a")];
      const focused = controls().indexOf(document.activeElement as HTMLElement);
      const names = this.host.names();
      this.trip.replaceChildren(
        ...tripView(open, {
          reference: this.search.state.query?.at ?? 0,
          dark: this.host.dark(),
          openStops: this.openStops,
          startName: names.start,
          destinationName: names.destination,
          back: () => this.closeTrip(),
        }),
      );
      if (focused >= 0) controls()[focused]?.focus({ preventScroll: true });
    } else {
      this.trip.replaceChildren();
    }
    this.host.notes();
  }

  /** A suggestion's answer draws only the rows; an open trip stays as it is. */
  showSuggestion() {
    this.showList();
    if (this.search.state.open === null) this.host.draw();
    this.host.notes();
  }

  /** What the last page in each direction found nothing new or failed with. */
  showPageNotices() {
    const notice = this.search.state.pageNotice;
    for (const direction of DIRECTIONS) {
      const text = notice?.direction === direction ? notice.text : null;
      this.pageNotices[direction].textContent = text ?? "";
      this.pageNotices[direction].hidden = text === null;
    }
  }

  /** The list again after the trip closed; [connection], where the keyboard was in the trip, gets it back on its row. */
  tripClosed(connection: Connection | null) {
    this.host.render();
    this.show();
    this.host.draw();
    this.content.scrollTop = this.listScroll;
    if (!connection) return;
    const index = this.search.state.connections?.indexOf(connection) ?? -1;
    const suggestion = this.shownSuggestions().indexOf(connection);
    const item = index >= 0 ? this.list.children[index] : suggestion >= 0 ? this.suggestions.children[suggestion] : null;
    item?.querySelector<HTMLButtonElement>(".row")?.focus();
  }

  private hidePageNotices() {
    for (const notice of Object.values(this.pageNotices)) notice.hidden = true;
  }

  /** The rows, drawn anew with the focus kept on the row that had it. */
  private showList() {
    const found = this.search.state;
    const connections = found.connections ?? [];
    const listed = this.host.transitShown();
    const trip = found.open !== null && listed;
    const focused = [...this.rows].find(([, item]) => item.contains(document.activeElement))?.[0] ?? null;
    const all = [...connections, ...this.shownSuggestions()];
    const liveColumn = all.some((connection) => punctuality(connection) !== null);
    // The tint links the row to the map; with a single row there is nothing to tell apart.
    const marked = all.length > 1 ? this.shown() : null;
    const row = (connection: Connection, note: string | null = null) => {
      const item = connectionRow(connection, {
        reference: found.query?.at ?? 0,
        shown: connection === marked,
        liveColumn,
        dark: this.host.dark(),
        note,
        open: () => this.openTrip(connection),
        point: (on) => this.pointAt(on ? connection : null),
      });
      this.rows.set(connection, item);
      return item;
    };
    this.rows.clear();
    this.list.replaceChildren(...connections.map((connection) => row(connection)));
    this.suggestions.replaceChildren(...this.suggestionRows(row));
    this.suggestions.hidden = this.suggestions.childElementCount === 0;
    if (focused) this.rows.get(focused)?.querySelector<HTMLButtonElement>(".row")?.focus({ preventScroll: true });
    this.showPaging();
    this.pageButtons.earlier.hidden = connections.length === 0 || trip;
    this.pageNotices.earlier.hidden ||= trip;
    this.card.hidden = connections.length === 0 || trip || !listed;
    this.showHeader();
  }

  /** Bike & Ride and the rental bicycle as rows, or their quiet stand-ins while they are asked. */
  private suggestionRows(row: (connection: Connection, note?: string | null) => HTMLLIElement): HTMLLIElement[] {
    const { bikeAndRide, rental, askingBikeAndRide, askingRental } = this.search.state;
    const rows: HTMLLIElement[] = [];
    if (askingBikeAndRide) rows.push(pendingRow("Rad + Öffis wird gesucht …"));
    else if (bikeAndRide) rows.push(row(bikeAndRide));
    if (askingRental) rows.push(pendingRow("Leihrad + Öffis wird gesucht …"));
    else if (rental) {
      // No own bicycle is needed, but an account with each system on the way.
      const systems = [...new Set(rental.legs.flatMap((leg) => (leg.rental?.system ? [leg.rental.system] : [])))].join(", ");
      rows.push(row(rental, systems ? `Braucht ein Konto bei ${systems}.` : null));
    }
    return rows;
  }

  /** "Früher" and "Später" wait while either is asked; the one asked says so. */
  private showPaging() {
    const { paging } = this.search.state;
    for (const direction of DIRECTIONS) {
      const button = this.pageButtons[direction];
      button.disabled = paging !== null;
      button.textContent = PAGE_LABELS[direction][paging === direction ? "busy" : "idle"];
    }
  }

  /** Bike & Ride and the rental bicycle while they are faster than every connection in the list. */
  private shownSuggestions(): Connection[] {
    const { bikeAndRide, rental } = this.search.state;
    return [bikeAndRide, rental].filter((it): it is Connection => it !== null);
  }

  /** The map follows the row under the pointer or the keyboard while the list is shown; it is not framed anew, so nothing jumps. */
  private pointAt(connection: Connection | null) {
    if (this.search.state.open || this.pointed === connection) return;
    // Leaving a row only returns to the first one when no other row took over.
    this.pointed = connection;
    this.host.draw();
    const marked = this.rows.size > 1 ? this.shown() : null;
    for (const [listed, item] of this.rows) item.classList.toggle("shown", listed === marked);
  }

  /** Opens a connection as the trip in the column, framed on the map; the list keeps its place for the way back. */
  private openTrip(connection: Connection) {
    this.listScroll = this.content.scrollTop;
    this.search.open(connection);
    this.pointed = null;
    this.openStops = new Set();
    this.host.render();
    this.show();
    this.host.draw();
    this.host.frame();
    this.content.scrollTop = 0;
    this.trip.querySelector<HTMLButtonElement>(".trip-back")?.focus();
  }

  /** Back to all connections, at the same place; the keyboard returns to the row of the trip that was open. */
  private closeTrip() {
    const connection = this.search.state.open;
    this.search.close();
    this.tripClosed(connection);
  }

  /** "Früher" / "Später": adds earlier or later connections to the shown ones; the open one stays open. */
  private loadMore(direction: PageDirection) {
    if (!this.host.transitShown() || !this.search.more(direction)) return;
    this.hidePageNotices();
    this.show();
  }
}
