// The page about Quervia (index.html): parts fade in as they scroll into view, and the switch on the photo of the
// app's planning shows bicycle, transit or car. Without this script the page shows everything at once and the bicycle.

const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)");

/** Each `.reveal` comes in once when it scrolls into view; with reduced motion nothing moves. */
function revealOnScroll() {
  if (reducedMotion.matches || !("IntersectionObserver" in window)) return;
  const parts = [...document.querySelectorAll<HTMLElement>(".reveal")];
  const observer = new IntersectionObserver(
    (entries) => {
      for (const entry of entries) {
        if (!entry.isIntersecting) continue;
        entry.target.classList.add("shown");
        observer.unobserve(entry.target);
      }
    },
    { rootMargin: "0px 0px -8% 0px" },
  );
  // What is already on the first screen stays as it is, so nothing blinks on opening the page.
  for (const part of parts) {
    if (part.getBoundingClientRect().top < window.innerHeight) part.classList.add("shown");
    else observer.observe(part);
  }
  document.documentElement.classList.add("reveal-ready");
}

const MODES = ["bicycle", "transit", "car"] as const;
type ShownMode = (typeof MODES)[number];
/** How long each mode stays on the photo while nobody has chosen one. */
const TOUR_MS = 4500;

/** The three fields on the photo are the app's own switch: a tap shows that mode's planning. */
function phoneSwitch() {
  const phone = document.querySelector<HTMLElement>(".hero-shot");
  const tabs = phone?.querySelector<HTMLElement>(".phone-switch");
  if (!phone || !tabs) return;
  const screens = [...phone.querySelectorAll<HTMLElement>(".screen")];
  const buttons = [...tabs.querySelectorAll<HTMLButtonElement>("button")];
  let current: ShownMode = "bicycle";

  const show = (mode: ShownMode) => {
    current = mode;
    for (const screen of screens) {
      const on = screen.dataset.mode === mode;
      screen.classList.toggle("current", on);
      screen.setAttribute("aria-hidden", String(!on));
    }
    for (const button of buttons) {
      const on = button.dataset.mode === mode;
      button.setAttribute("aria-selected", String(on));
      button.tabIndex = on ? 0 : -1;
    }
  };

  // While nobody has picked one, the photo goes through the three modes, but only on screen and without reduced motion.
  let tour: number | undefined;
  let visible = false;
  const stopTour = () => {
    window.clearInterval(tour);
    tour = undefined;
  };
  const startTour = () => {
    if (tour !== undefined || reducedMotion.matches || !visible) return;
    tour = window.setInterval(() => show(MODES[(MODES.indexOf(current) + 1) % MODES.length]), TOUR_MS);
  };
  let chosen = false;
  const choose = (mode: ShownMode) => {
    chosen = true;
    stopTour();
    show(mode);
  };

  for (const button of buttons) {
    button.addEventListener("click", () => choose(button.dataset.mode as ShownMode));
    // Arrow keys move along the switch, as in any tab list.
    button.addEventListener("keydown", (event) => {
      const step = event.key === "ArrowRight" ? 1 : event.key === "ArrowLeft" ? -1 : 0;
      if (!step) return;
      event.preventDefault();
      const next = buttons[(buttons.indexOf(button) + step + buttons.length) % buttons.length];
      choose(next.dataset.mode as ShownMode);
      next.focus();
    });
  }
  if ("IntersectionObserver" in window) {
    new IntersectionObserver(([entry]) => {
      visible = entry.isIntersecting;
      if (visible && !chosen) startTour();
      else stopTour();
    }).observe(phone);
  }

  for (const screen of screens) screen.hidden = false;
  tabs.hidden = false;
  const hint = phone.querySelector<HTMLElement>(".switch-hint");
  if (hint) hint.hidden = false;
  show(current);
}

revealOnScroll();
phoneSwitch();
