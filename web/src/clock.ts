/** Time and the page's visibility: the browser's in the page, a stand-in in the tests. */
export interface Clock {
  now(): number;
  /** Milliseconds that only grow, for ages: setting the device clock back takes nothing off them, and sleep counts. */
  elapsed(): number;
  /** Runs [run] every [ms] until the returned function is called. */
  every(ms: number, run: () => void): () => void;
  /** Runs [run] once after [ms] unless the returned function is called before. */
  after(ms: number, run: () => void): () => void;
  /** Whether the page is on screen; nothing is asked for again while it is not. */
  visible(): boolean;
}

/** The larger step of both clocks each time: the device clock can be set back, and the page's own may stand still in sleep. */
function forward(): () => number {
  let elapsed = 0;
  let last = { wall: Date.now(), page: performance.now() };
  return () => {
    const now = { wall: Date.now(), page: performance.now() };
    elapsed += Math.max(now.wall - last.wall, now.page - last.page, 0);
    last = now;
    return elapsed;
  };
}

export const browserClock: Clock = {
  now: () => Date.now(),
  elapsed: forward(),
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
