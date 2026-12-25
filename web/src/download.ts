import { qrSvg } from "./qr";

/**
 * The Android download page (quervia.de/app); downloadPage.ts starts it. The APK is not part of the website's build: scripts/publish-apk.sh uploads
 * it with `latest.json` next to it, so a website deploy never touches it and a new version needs no website deploy.
 */
export const RELEASE_PATH = "/downloads/latest.json";

/** What scripts/release-apk.sh writes into `latest.json`. */
export interface Release {
  version: string;
  versionCode: number;
  /** The build day, YYYY-MM-DD. */
  date: string;
  /** A file name next to `latest.json`, e.g. quervia-0.1.1.apk. */
  file: string;
  bytes: number;
  sha256: string;
  /** The row "Neu" of docs/tester.md for this version. */
  changes: string;
}

/** The release in an answer, or null when it is not one: the page then offers no download rather than a wrong link. */
export function parseRelease(value: unknown): Release | null {
  if (typeof value !== "object" || value === null) return null;
  const release = value as Record<string, unknown>;
  const { version, versionCode, date, file, bytes, sha256, changes } = release;
  if (typeof version !== "string" || !/^[0-9A-Za-z.+-]{1,40}$/.test(version)) return null;
  if (typeof versionCode !== "number" || !Number.isInteger(versionCode) || versionCode < 1) return null;
  if (typeof date !== "string" || !/^\d{4}-\d{2}-\d{2}$/.test(date)) return null;
  // Only a plain file name in the same folder: never a link elsewhere, whatever the file says.
  if (typeof file !== "string" || !/^quervia-[0-9A-Za-z.+-]{1,40}\.apk$/.test(file)) return null;
  if (typeof bytes !== "number" || !Number.isInteger(bytes) || bytes <= 0) return null;
  if (typeof sha256 !== "string" || !/^[0-9a-f]{64}$/.test(sha256)) return null;
  return { version, versionCode, date, file, bytes, sha256, changes: typeof changes === "string" ? changes.trim() : "" };
}

export const megabytes = (bytes: number) =>
  `${(bytes / 1_000_000).toLocaleString("de-DE", { maximumFractionDigits: 1, minimumFractionDigits: 1 })} MB`;

export function germanDate(date: string): string {
  const [year, month, day] = date.split("-");
  return `${Number(day)}.${Number(month)}.${year}`;
}

function element<T extends HTMLElement>(id: string): T {
  const found = document.getElementById(id);
  if (!found) throw new Error(`#${id} fehlt`);
  return found as T;
}

async function load(): Promise<Release | null | "unavailable"> {
  try {
    const answer = await fetch(RELEASE_PATH, { cache: "no-cache" });
    if (answer.status === 404) return null;
    if (!answer.ok) return "unavailable";
    return parseRelease(await answer.json()) ?? "unavailable";
  } catch {
    return "unavailable";
  }
}

async function showRelease() {
  const message = element<HTMLParagraphElement>("release-message");
  const release = await load();
  if (release === null) {
    message.textContent = "Gerade gibt es hier keine Testversion. Bitte später noch einmal nachsehen.";
    return;
  }
  if (release === "unavailable") {
    message.textContent = "Die Version lässt sich gerade nicht laden. Bitte später noch einmal versuchen.";
    return;
  }
  element("release-version").textContent = `Version ${release.version}`;
  element("release-date").textContent = germanDate(release.date);
  const download = element<HTMLAnchorElement>("download");
  download.href = `/downloads/${release.file}`;
  download.textContent = `APK herunterladen (${megabytes(release.bytes)})`;
  element("release-sha256").textContent = release.sha256;
  if (release.changes) {
    element("release-changes").textContent = release.changes;
    element("release-changes-block").hidden = false;
  }
  message.hidden = true;
  element("release").hidden = false;
}

export function showDownloadPage() {
  // On a computer the APK is no use: the page offers itself to the phone instead.
  if (!/Android/i.test(navigator.userAgent)) {
    element("phone-qr").replaceChildren(qrSvg(`${location.origin}/app`));
    element("phone").hidden = false;
  }
  void showRelease();
}
