import { readFileSync } from "node:fs";
import type { BicycleRoute } from "../src/api";

/** Walks between landmarks as the gateway answers them, recorded once for the app's tests and these (TestWalks.kt). */
const recorded = (name: string): BicycleRoute =>
  JSON.parse(readFileSync(new URL(`../../app/src/test/resources/walks/${name}.json`, import.meta.url), "utf8"));

/** From the cathedral through the inner city: 1.3 km, 19 minutes, three short flights of stairs. */
export const KOELN = recorded("koeln_dom_neumarkt");
/** Up to the castle: two flights of stairs with a landing between them. */
export const HEIDELBERG = recorded("heidelberg_schloss");
/** Flights of stairs with names of their own, and one on a street. */
export const WUPPERTAL = recorded("wuppertal_toelleturm");
