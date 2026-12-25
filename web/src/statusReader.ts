import type { DataStatus } from "./api";
import type { Clock } from "./clock";

/** How long the page waits before it asks again for a status it never got; the last wait repeats. */
export const STATUS_RETRY_MS = [5_000, 15_000, 60_000, 300_000];

/**
 * The service's status, one request at a time. Until the first answer the page does not know what the service plans, so a failed
 * request is asked again, ever more rarely and only while the page is on screen. Once a status is known, a failed one changes
 * nothing and is not repeated.
 */
export class StatusReader {
  #asking = false;
  #known = false;
  #failures = 0;
  /** The next attempt fell due while the page was hidden. */
  #due = false;
  #cancelRetry = () => {};

  constructor(
    private readonly ask: () => Promise<DataStatus | null>,
    private readonly clock: Pick<Clock, "after" | "visible">,
    /** Every answer, null where the status could not be read. */
    private readonly answered: (status: DataStatus | null) => void,
  ) {}

  get asking(): boolean {
    return this.#asking;
  }

  /** Asks for the status; a second call while it is asked for joins the running request. */
  read() {
    if (this.#asking) return;
    this.#cancelRetry();
    this.#due = false;
    this.#asking = true;
    void this.ask().then((status) => {
      this.#asking = false;
      if (status) this.#known = true;
      else if (!this.#known) this.#retryLater();
      this.answered(status);
    });
  }

  /** The page is on screen again. */
  resume() {
    if (this.#due) this.read();
  }

  #retryLater() {
    const wait = STATUS_RETRY_MS[Math.min(this.#failures, STATUS_RETRY_MS.length - 1)];
    this.#failures += 1;
    this.#cancelRetry = this.clock.after(wait, () => {
      if (this.clock.visible()) this.read();
      else this.#due = true;
    });
  }
}
