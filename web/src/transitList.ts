import type { Connection } from "./api";
import { connectionRow, tripView } from "./connections";
import { element } from "./dom";
import { type PageDirection, punctuality } from "./transit";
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

/** Listed connections and how far below the top of the window each one's row starts. */
type Place = [Connection, number][];

/**
 * The connections as rows with their line bands: in departure order including bicycle suggestions.
 * An open trip takes their place. The map follows the row under the pointer or the keyboard.
 */
export class TransitList {
  private readonly card = element<HTMLElement>("connections");
  private readonly header = element<HTMLDivElement>("transit-header");
  private readonly list = element<HTMLOListElement>("connection-list");
  private readonly trip = element<HTMLElement>("trip");
  private readonly pageButtons: Record<PageDirection, HTMLButtonElement> = { earlier: element("earlier"), later: element("later") };
  private readonly pageNotices: Record<PageDirection, HTMLSpanElement> = {
    earlier: element("earlier-notice"),
    later: element("later-notice"),
  };
  /** The row of each listed connection, so pointing at one marks it without drawing the list anew (which would lose the focus). */
  private readonly rows = new Map<Connection, HTMLLIElement>();
  private rowTheme = false;
  private hasLiveColumn = false;
  private hasLive = false;
  /** The row under the pointer or the keyboard. */
  private pointed: Connection | null = null;
  /** Rides of the open trip whose passed stops are shown. */
  private openStops = new Set<number>();
  /** Where the list stood when the trip opened, so going back lands at the same place, also when rows joined it meanwhile. */
  private listScroll = 0;
  private listPlace: Place = [];
  /** The row a pointer went down on, and where it stood then. */
  private pressed: { connection: Connection; box: DOMRect; mouse: boolean } | null = null;

  constructor(
    private readonly search: TransitSearch,
    private readonly content: HTMLElement,
    private readonly host: ListHost,
  ) {
    for (const direction of DIRECTIONS) this.pageButtons[direction].addEventListener("click", () => this.loadMore(direction));
    this.list.addEventListener("pointerdown", (event) => this.press(event));
    this.list.addEventListener("click", (event) => this.release(event), { capture: true });
    this.trip.addEventListener("keydown", (event) => {
      if (event.key === "Escape" && search.state.open) this.closeTrip();
    });
  }

  /** The open trip; else, while the list is shown, the row under the pointer or the keyboard, else the first that runs. */
  shown(): Connection | null {
    const { connections, open } = this.search.state;
    if (!this.host.transitShown() || !connections) return null;
    return open ?? this.pointed ?? this.search.state.preview;
  }

  /** Drops what the list showed; the search was cleared or asks anew. */
  clear() {
    this.pointed = null;
    this.pressed = null;
    this.rows.clear();
    this.list.replaceChildren();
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
    this.keep(this.listPlace);
    if (!connection) return;
    // A suggestion no longer faster by the timetable has no row to go back to.
    const item = this.rows.get(connection) ?? this.list.firstElementChild;
    item?.querySelector<HTMLButtonElement>(".row")?.focus();
  }

  private hidePageNotices() {
    for (const notice of Object.values(this.pageNotices)) notice.hidden = true;
  }

  /** The captured pointer finds its row again wherever that is when it is released. */
  private press(event: PointerEvent) {
    const button = (event.target as Element).closest("button");
    const connection = button && [...this.rows].find(([, item]) => item.contains(button))?.[0];
    this.pressed = null;
    if (!button || !connection) return;
    const mouse = event.pointerType === "mouse";
    if (mouse) button.setPointerCapture(event.pointerId);
    this.pressed = { connection, box: button.getBoundingClientRect(), mouse };
  }

  /**
   * A press opens the row it went down on: a tap would open the row that an arriving suggestion pushed under the finger. A mouse
   * dragged off its row opens nothing, as with any button, although the captured pointer still clicks it.
   */
  private release(event: MouseEvent) {
    const pressed = this.pressed;
    this.pressed = null;
    // The keyboard and screen readers click without a pointer.
    if (!pressed || event.detail === 0) return;
    const { box, connection, mouse } = pressed;
    const inside = event.clientX >= box.left && event.clientX <= box.right && event.clientY >= box.top && event.clientY <= box.bottom;
    if (!inside && !mouse) return;
    event.stopPropagation();
    if (inside && this.rows.has(connection)) this.openTrip(connection);
  }

  /** The rows in view or below it, from the top; none while the list stands at its top, where a new first row is to be seen. */
  private place(): Place {
    if (this.content.scrollTop <= 0) return [];
    const top = this.content.getBoundingClientRect().top;
    return [...this.rows]
      .map(([connection, item]) => ({ connection, box: item.getBoundingClientRect() }))
      .filter(({ box }) => box.bottom > top)
      .map(({ connection, box }): Place[number] => [connection, box.top])
      .sort(([, a], [, b]) => a - b);
  }

  /** Scrolls the first row of [place] that is still listed back to where it stood. */
  private keep(place: Place) {
    const kept = place.find(([connection]) => this.rows.has(connection));
    if (kept) this.content.scrollTop += this.rows.get(kept[0])!.getBoundingClientRect().top - kept[1];
  }

  /** "Früher" was asked for with the first row in view: its rows are to be seen, not kept above the view. */
  private showsEarlier(all: Connection[]): boolean {
    const first = this.list.firstElementChild;
    if (!first || first.getBoundingClientRect().top < this.content.getBoundingClientRect().top) return false;
    const added = all.slice(
      0,
      all.findIndex((it) => this.rows.has(it)),
    );
    return added.some((it) => this.search.state.connections?.includes(it));
  }

  /** Rows whose connection has a new live state keep their place, focus and pointer under the new one; gives those to draw anew. */
  private renew(): Set<Connection> {
    const latest = (connection: Connection) => this.search.latest(connection);
    const renewed = new Set<Connection>();
    for (const [connection, item] of [...this.rows]) {
      const now = latest(connection);
      if (now === connection) continue;
      this.rows.delete(connection);
      this.rows.set(now, item);
      renewed.add(now);
    }
    if (this.pointed) this.pointed = latest(this.pointed);
    if (this.pressed) this.pressed.connection = latest(this.pressed.connection);
    this.listPlace = this.listPlace.map(([connection, top]) => [latest(connection), top]);
    return renewed;
  }

  /** Keep existing buttons mounted so an insertion preserves focus, screen reader position and pointer capture. */
  private showList() {
    const found = this.search.state;
    const renewed = this.renew();
    const connections = found.connections ?? [];
    const listed = this.host.transitShown();
    const trip = found.open !== null && listed;
    const all = [...connections, ...this.shownSuggestions()].sort((a, b) => a.departure - b.departure || a.arrival - b.arrival);
    const liveColumn = all.some((connection) => punctuality(connection) !== null);
    const live = all.some((connection) => connection.live);
    const visible = new Set(all);
    if (this.pointed && !visible.has(this.pointed)) this.pointed = null;
    const place = trip || this.showsEarlier(all) ? [] : this.place();
    for (const [connection, item] of this.rows) {
      if (!visible.has(connection)) {
        item.remove();
        this.rows.delete(connection);
      }
    }
    const dark = this.host.dark();
    // The tint links the row to the map; with a single row there is nothing to tell apart.
    const marked = all.length > 1 ? this.shown() : null;
    const anew = this.rowTheme !== dark || this.hasLiveColumn !== liveColumn || this.hasLive !== live;
    const row = (connection: Connection) => {
      const existing = this.rows.get(connection);
      if (existing) {
        existing.classList.toggle("shown", connection === marked);
        if (!anew && !renewed.has(connection)) return existing;
      }
      const item = connectionRow(connection, {
        reference: found.query?.at ?? 0,
        shown: connection === marked,
        liveColumn,
        live,
        dark,
        note: connection === found.rental ? rentalNote(connection) : null,
        open: () => this.openTrip(this.search.latest(connection)),
        point: (on) => this.pointAt(on ? this.search.latest(connection) : null),
      });
      if (existing) {
        existing.classList.toggle("cancelled", item.classList.contains("cancelled"));
        existing.querySelector("button")!.replaceChildren(...item.querySelector("button")!.childNodes);
        return existing;
      }
      if (connection === found.bikeAndRide || connection === found.rental) item.classList.add("suggestion");
      this.rows.set(connection, item);
      return item;
    };
    all.forEach((connection, index) => {
      const item = row(connection);
      const next = this.list.children.item(index);
      if (next !== item) this.list.insertBefore(item, next);
    });
    this.rowTheme = dark;
    this.hasLiveColumn = liveColumn;
    this.hasLive = live;
    this.keep(place);
    this.showPaging();
    this.pageButtons.earlier.hidden = connections.length === 0 || trip;
    this.pageNotices.earlier.hidden ||= trip;
    this.card.hidden = connections.length === 0 || trip || !listed;
    this.showHeader();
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
    this.listPlace = this.place();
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
    this.tripClosed(connection && this.search.latest(connection));
  }

  /** "Früher" / "Später": adds earlier or later connections to the shown ones; the open one stays open. */
  private loadMore(direction: PageDirection) {
    if (!this.host.transitShown() || !this.search.more(direction)) return;
    this.hidePageNotices();
    this.show();
  }
}

function rentalNote(connection: Connection) {
  const systems = [...new Set(connection.legs.flatMap((leg) => (leg.rental?.system ? [leg.rental.system] : [])))].join(", ");
  return systems ? `Braucht ein Konto bei ${systems}.` : null;
}
