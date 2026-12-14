import { readFileSync } from "node:fs";
import { expect, test } from "@playwright/test";
import { fillOperator, loadOperator } from "../operator";
import { get } from "./http";

const WEB = "web.localhost";
const API = "api.localhost";

test.describe("app endpoint stays as it was", () => {
  test("gateway answers without a password", async () => {
    const status = await get(API, "/status");
    expect(status.status).toBe(200);
    expect(JSON.parse(status.body).release.id).toBe("e2e-stub");
    expect(status.headers["www-authenticate"]).toBeUndefined();
  });

  test("paths reach the gateway unchanged and without website headers", async () => {
    const tile = await get(API, "/tiles/3/4/2");
    expect(JSON.parse(tile.body).path).toBe("/tiles/3/4/2");
    expect(tile.headers["content-security-policy"]).toBeUndefined();
    expect(tile.headers["x-robots-tag"]).toBeUndefined();
    expect(tile.headers["cache-control"]).toBe("no-store");
  });
});

test.describe("public website", () => {
  // Public: no password and nothing that keeps search engines out, except for the tester page (download.spec.ts).
  test("page, robots.txt and /api answer without a password", async () => {
    for (const path of ["/", "/karte", "/robots.txt", "/sitemap.xml", "/api/status"]) {
      const answer = await get(WEB, path);
      expect(answer.status, path).toBe(200);
      expect(answer.headers["www-authenticate"], path).toBeUndefined();
    }
  });

  test("the page about Quervia and the map are served for search engines and with a strict content security policy", async () => {
    for (const [path, title] of [
      ["/", "<title>Quervia – mit Rad, Öffis oder Auto durch ganz Deutschland</title>"],
      ["/karte", "<title>Karte · Quervia</title>"],
    ]) {
      const page = await get(WEB, path);
      expect(page.status, path).toBe(200);
      expect(page.body, path).toContain(title);
      expect(page.headers["x-robots-tag"], path).toBeUndefined();
      expect(page.body, path).not.toMatch(/<meta name="robots"/);
      expect(page.headers["content-security-policy"], path).toContain("default-src 'self'");
      expect(page.headers["cache-control"], path).toBe("no-cache");
      expect(page.headers.server, path).toBeUndefined();
    }
  });

  test("/karte/ leads to the map's own address", async () => {
    const answer = await get(WEB, "/karte/");
    expect(answer.status).toBe(302);
    expect(answer.headers.location).toBe("/karte");
  });

  test("robots.txt lets crawlers in, except for the tester page and its downloads", async () => {
    const robots = await get(WEB, "/robots.txt");
    const rules = robots.body.split("\n").filter((line) => line && !line.startsWith("#"));
    expect(rules).toEqual([
      "User-agent: *",
      "Disallow: /app$",
      "Disallow: /app.html",
      "Disallow: /app/",
      "Disallow: /downloads/",
      "Sitemap: https://quervia.de/sitemap.xml",
    ]);
  });

  test("hashed assets are cached for good", async () => {
    const page = await get(WEB, "/karte");
    const script = page.body.match(/src="(\/assets\/[^"]+\.js)"/)?.[1];
    expect(script).toBeTruthy();
    const asset = await get(WEB, script!);
    expect(asset.status).toBe(200);
    expect(asset.headers["cache-control"]).toBe("public, max-age=31536000, immutable");
  });

  test("/api reaches the gateway with the prefix removed and the sender forwarded", async () => {
    const status = await get(WEB, "/api/status");
    expect(status.status).toBe(200);
    expect(JSON.parse(status.body)).toMatchObject({ release: { id: "e2e-stub" }, path: "/status" });
    // The gateway's rate limit keys on the last X-Forwarded-For entry; a value sent by the client must not win.
    const other = await get(WEB, "/api/route", { headers: { "X-Forwarded-For": "203.0.113.9" } });
    expect(JSON.parse(other.body).path).toBe("/route");
    expect(JSON.parse(other.body).forwardedFor.split(",").pop().trim()).not.toBe("203.0.113.9");
  });

  test("tiles stay in the browser for a day, a refusal never", async () => {
    const tile = await get(WEB, "/api/tiles/3/4/2");
    expect(tile.status).toBe(200);
    expect(JSON.parse(tile.body).path).toBe("/tiles/3/4/2");
    expect(tile.headers["cache-control"]).toBe("public, max-age=86400");
    expect(tile.headers.server).toBeUndefined();
    const refused = await get(WEB, "/api/tiles/14/0/0");
    expect(refused.status).toBe(429);
    expect(refused.headers["cache-control"]).toBe("no-store");
  });

  test("glyphs are served as protobuf", async () => {
    const glyph = await get(WEB, "/glyphs/Noto%20Sans%20Regular/0-255.pbf");
    expect(glyph.status).toBe(200);
    expect(glyph.headers["content-type"]).toBe("application/x-protobuf");
  });

  test("a route link opens the map without a password", async () => {
    const page = await get(WEB, "/route");
    expect(page.status).toBe(200);
    expect(page.body).toContain("<title>Karte · Quervia</title>");
    expect(page.headers["cache-control"]).toBe("no-cache");
  });

  test("Android reads the app's keys without a password, and only that file is there", async () => {
    const links = await get(WEB, "/.well-known/assetlinks.json");
    expect(links.status).toBe(200);
    expect(links.headers["content-type"]).toMatch(/^application\/json/);
    const statements = JSON.parse(links.body) as {
      relation: string[];
      target: { package_name: string; sha256_cert_fingerprints: string[] };
    }[];
    // The release app is named with the key it is signed with (app/release-cert.sha256, docs/release.md).
    const release = readFileSync(new URL("../../app/release-cert.sha256", import.meta.url), "utf8").trim();
    expect(statements.find((statement) => statement.target.package_name === "de.quervia.app")?.target.sha256_cert_fingerprints).toEqual([
      release,
    ]);
    for (const statement of statements) {
      expect(statement.relation).toEqual(["delegate_permission/common.handle_all_urls"]);
      for (const print of statement.target.sha256_cert_fingerprints) expect(print).toMatch(/^([0-9A-F]{2}:){31}[0-9A-F]{2}$/);
    }
    for (const path of ["/.well-known/", "/.well-known/other.json", "/.well-known/assetlinks.json/x"]) {
      expect((await get(WEB, path)).status, path).toBe(404);
    }
  });

  test("the privacy page and the imprint name the provider, link each other and share one stylesheet and typeface", async () => {
    // Google Play opens the privacy page from the store listing; the provider has to be named openly (§ 5 DDG).
    const pages = [
      { path: "/datenschutz", title: "Datenschutz – Quervia" },
      { path: "/impressum", title: "Impressum – Quervia" },
    ];
    const styles = new Set<string>();
    const operator = loadOperator();
    for (const { path, title } of pages) {
      const page = await get(WEB, path);
      expect(page.status, path).toBe(200);
      expect(page.body).toContain(`<title>${title}</title>`);
      expect(page.headers["www-authenticate"]).toBeUndefined();
      expect(page.headers["cache-control"]).toBe("no-cache");
      expect(page.headers["content-security-policy"]).toContain("default-src 'self'");
      // Filled in before it goes out: both have to name who is responsible, with an address and a way to write.
      expect(page.body).not.toMatch(/\[(Name|E-Mail|PLZ Ort|Straße Hausnummer)\]/);
      expect(page.body).toContain(fillOperator("<!--operator:address-->", operator));
      expect(page.body).not.toContain("<!--operator:");
      expect(page.body).not.toMatch(/<script/);
      // Each links to the other.
      expect(page.body).toContain(path === "/datenschutz" ? 'href="/impressum"' : 'href="/datenschutz"');
      const style = page.body.match(/href="(\/assets\/legal-[^"]+\.css)"/)?.[1];
      expect(style, path).toMatch(/^\/assets\/legal-[A-Za-z0-9_-]+\.css$/);
      styles.add(style!);
    }
    expect(styles.size).toBe(1);
    const [style] = styles;
    const css = await get(WEB, style);
    expect(css.status).toBe(200);
    expect(css.headers["content-type"]).toMatch(/^text\/css/);
    // Its typeface too: every font the stylesheet names, as a font, without a password.
    const fonts = [...css.body.matchAll(/url\("?(\/assets\/barlow-[^")]+\.woff2)"?\)/g)].map((match) => match[1]);
    expect(fonts).toHaveLength(5);
    for (const font of fonts) {
      const answer = await get(WEB, font);
      expect(answer.status, font).toBe(200);
      expect(answer.headers["content-type"], font).toBe("font/woff2");
    }
  });

  test("www redirects to the website", async () => {
    const answer = await get(`www.${WEB}`, "/some/path?x=1");
    expect(answer.status).toBe(301);
    expect(answer.headers.location).toBe(`https://${WEB}/some/path?x=1`);
  });
});
