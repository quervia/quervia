import type { Endpoint } from "./api";
import { button, el, element, icon } from "./dom";
import {
  isFavorite,
  loadSaved,
  type SavedDestinations,
  storeSaved,
  withFavorite,
  withoutFavorite,
  withoutRecents,
  withRecent,
} from "./saved";

export interface SavedHost {
  /** The planned destination, whose star the planning shows. */
  destination(): Endpoint | null;
  /** A saved destination was chosen, by pointer or [keyboard]. */
  chosen(endpoint: Endpoint, keyboard: boolean): void;
  /** A favourite was added or removed. */
  favoritesChanged(): void;
  /** Where the keyboard goes when the list it was in is gone. */
  focusSearch(): void;
}

const starIcon = () => icon(["path", { d: "M12 3l2.7 5.6 6.1.8-4.5 4.2 1.1 6-5.4-3-5.4 3 1.1-6L3.2 9.4l6.1-.8z" }]);
const recentIcon = () => icon(["circle", { cx: "12", cy: "12", r: "8" }], ["path", { d: "M12 8v4l3 2" }]);

/** A favourite star: pressed for a favourite; its title says what a click does. */
export function showStar(star: HTMLButtonElement, pressed: boolean, add: string) {
  star.setAttribute("aria-pressed", String(pressed));
  star.title = pressed ? "Favorit entfernen" : add;
}

/** Favourites and recent destinations, only in this browser (as the app's SavedDestinations). */
export class SavedView {
  private saved: SavedDestinations = loadSaved();
  /** False where the browser keeps nothing. */
  private storing = true;
  private readonly note = element<HTMLParagraphElement>("saved-note");
  private readonly favorites = element<HTMLUListElement>("favorites");
  private readonly recents = element<HTMLUListElement>("recents");
  private readonly noFavorites = element<HTMLParagraphElement>("no-favorites");
  private readonly noRecents = element<HTMLParagraphElement>("no-recents");
  private readonly clearRecents = element<HTMLButtonElement>("clear-recents");
  private readonly star = element<HTMLButtonElement>("favorite");

  constructor(private readonly host: SavedHost) {
    this.clearRecents.addEventListener("click", () => {
      this.update(withoutRecents);
      host.focusSearch();
    });
    this.star.addEventListener("click", () => {
      const destination = host.destination();
      if (destination) this.toggle(destination);
    });
    this.show();
  }

  isFavorite(endpoint: Endpoint): boolean {
    return isFavorite(this.saved, endpoint);
  }

  /** The star of the planning and of the place: both show the same favourites, so both follow. */
  toggle(endpoint: Endpoint) {
    this.update((current) => (isFavorite(current, endpoint) ? withoutFavorite(current, endpoint) : withFavorite(current, endpoint)));
    this.host.favoritesChanged();
  }

  remember(destination: Endpoint) {
    this.update((current) => withRecent(current, destination));
  }

  /** The planning's star for the destination. */
  showStar() {
    const destination = this.host.destination();
    this.star.hidden = destination === null;
    showStar(this.star, destination !== null && isFavorite(this.saved, destination), "Ziel merken");
  }

  private update(change: (current: SavedDestinations) => SavedDestinations) {
    this.saved = change(this.saved);
    this.storing = storeSaved(this.saved);
    this.show();
  }

  private show() {
    const { favorites, recents } = this.saved;
    this.favorites.replaceChildren(
      ...favorites.map((favorite) => el("li", null, this.choice(favorite, "favorite"), this.remove(favorite))),
    );
    this.recents.replaceChildren(...recents.map((recent) => el("li", null, this.choice(recent, "recent"))));
    this.noFavorites.hidden = favorites.length > 0;
    this.favorites.hidden = favorites.length === 0;
    this.noRecents.hidden = recents.length > 0;
    this.recents.hidden = recents.length === 0;
    this.clearRecents.hidden = recents.length === 0;
    this.note.textContent = this.storing
      ? "Nur in diesem Browser gespeichert, nicht auf dem Server."
      : "Dieser Browser speichert gerade nichts (etwa im privaten Fenster): Favoriten und letzte Ziele gehen beim Schließen verloren.";
    this.note.classList.toggle("warning", !this.storing);
    this.showStar();
  }

  private choice(endpoint: Endpoint, kind: "favorite" | "recent"): HTMLButtonElement {
    const choose = button(`place ${kind}`, kind === "favorite" ? starIcon() : recentIcon(), el("span", null, endpoint.label));
    // From the keyboard (no pointer, detail 0) the focus goes on to the field still to fill, since the button itself goes away.
    choose.addEventListener("click", (event) => this.host.chosen(endpoint, event.detail === 0));
    return choose;
  }

  private remove(favorite: Endpoint): HTMLButtonElement {
    const remove = button("remove", icon(["path", { d: "M6 6l12 12M18 6L6 18" }]));
    remove.setAttribute("aria-label", `${favorite.label} aus Favoriten entfernen`);
    remove.title = "Aus Favoriten entfernen";
    remove.addEventListener("click", () => {
      const index = this.saved.favorites.indexOf(favorite);
      this.update((current) => withoutFavorite(current, favorite));
      // The focus moves on to the next entry instead of falling back to the page.
      const buttons = this.favorites.querySelectorAll<HTMLButtonElement>("button.remove");
      const next = buttons[Math.min(index, buttons.length - 1)];
      if (next) next.focus();
      else this.host.focusSearch();
    });
    return remove;
  }
}
