const REGIONAL_ONLY = "quervia.regionalOnly";

/** "Nur Nahverkehr" stays in this browser like the saved destinations; without storage it is simply off. */
export function loadRegionalOnly(): boolean {
  try {
    return window.localStorage.getItem(REGIONAL_ONLY) === "true";
  } catch {
    return false;
  }
}

export function storeRegionalOnly(value: boolean) {
  try {
    if (value) window.localStorage.setItem(REGIONAL_ONLY, "true");
    else window.localStorage.removeItem(REGIONAL_ONLY);
  } catch {
    // The choice then holds only until the page is left.
  }
}
