import { element } from "./dom";
import { qrSvg } from "./qr";
import { androidIntent, routeLink, type SharedRoute } from "./share";

/** "An die App senden": the planned route as a link, a QR code and, on Android, a link that opens the app. */
export class ShareCard {
  private readonly button = element<HTMLButtonElement>("share-button");
  private readonly card = element<HTMLElement>("share");
  private readonly openApp = element<HTMLAnchorElement>("open-app");
  private readonly hint = element<HTMLParagraphElement>("share-hint");
  private readonly qr = element<HTMLDivElement>("share-qr");
  private readonly link = element<HTMLInputElement>("share-link");
  private readonly copyStatus = element<HTMLSpanElement>("copy-status");
  private readonly android = /Android/i.test(navigator.userAgent);

  constructor(
    private readonly origin: string,
    private readonly route: () => SharedRoute | null,
  ) {
    this.button.addEventListener("click", () => this.open(this.card.hidden !== false));
    this.card.addEventListener("keydown", (event) => {
      if (event.key !== "Escape") return;
      this.open(false);
      this.button.focus();
    });
    element<HTMLButtonElement>("copy-link").addEventListener("click", () => this.copy());
  }

  /** Kept up to date while open, so the code always holds the route on screen. */
  show() {
    const route = this.route();
    this.button.hidden = route === null;
    if (!route) {
      this.open(false);
      return;
    }
    if (this.card.hidden) return;
    const link = routeLink(route, this.origin);
    this.link.value = link;
    this.qr.replaceChildren(qrSvg(link));
    this.openApp.hidden = !this.android;
    this.openApp.href = androidIntent(route, this.origin);
    const start = route.start ? "" : " Start ist dort der eigene Standort, sobald er freigegeben ist.";
    this.hint.textContent =
      (this.android
        ? "Öffnet die Route in Quervia für Android; ohne App bleibt sie hier."
        : "Mit der Handykamera scannen: Die Route öffnet sich in Quervia für Android, ohne App hier auf der Website.") + start;
    this.copyStatus.textContent = "";
  }

  open(open: boolean) {
    this.card.hidden = !open;
    this.button.setAttribute("aria-expanded", String(open));
    if (open) this.show();
  }

  /** A place view hides the button; show() brings it back. */
  hide() {
    this.button.hidden = true;
  }

  private async copy() {
    try {
      await navigator.clipboard.writeText(this.link.value);
      this.copyStatus.textContent = "Link kopiert.";
    } catch {
      this.link.select();
      this.copyStatus.textContent = "Kopieren ging nicht automatisch: Der Link ist markiert, bitte selbst kopieren.";
    }
  }
}
