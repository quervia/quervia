/** Time and the page's visibility: the browser's in the page, a stand-in in the tests. */
export interface Clock {
  now(): number;
  /** Runs [run] every [ms] until the returned function is called. */
  every(ms: number, run: () => void): () => void;
  /** Runs [run] once after [ms] unless the returned function is called before. */
  after(ms: number, run: () => void): () => void;
  /** Whether the page is on screen; nothing is asked for again while it is not. */
  visible(): boolean;
}

export const browserClock: Clock = {
  now: () => Date.now(),
  every: (ms, run) => {
    const timer = setInterval(run, ms);
    return () => clearInterval(timer);
  },
  after: (ms, run) => {
    const timer = setTimeout(run, ms);
    return () => clearTimeout(timer);
  },
  visible: () => !document.hidden,
};
