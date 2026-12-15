import { readdirSync, readFileSync, statSync } from "node:fs";
import { join, relative, sep } from "node:path";
import { defineConfig, type Plugin } from "vite";
import { fillOperator, loadOperator } from "./operator";

// The app's bundled glyphs (Noto Sans, OFL) are the website's too: served in development, copied into the build.
const GLYPHS = join(__dirname, "../app/src/main/assets/glyphs");

function files(dir: string): string[] {
  return readdirSync(dir).flatMap((name) => {
    const path = join(dir, name);
    return statSync(path).isDirectory() ? files(path) : [path];
  });
}

function glyphs(): Plugin {
  return {
    name: "quervia-glyphs",
    configureServer(server) {
      server.middlewares.use("/glyphs/", (request, response, next) => {
        const path = join(GLYPHS, decodeURIComponent((request.url ?? "").split("?")[0]));
        if (!path.startsWith(GLYPHS + sep) || !path.endsWith(".pbf")) return next();
        try {
          response.setHeader("Content-Type", "application/x-protobuf");
          response.end(readFileSync(path));
        } catch {
          next();
        }
      });
    },
    generateBundle() {
      for (const path of files(GLYPHS)) {
        this.emitFile({ type: "asset", fileName: `glyphs/${relative(GLYPHS, path).split(sep).join("/")}`, source: readFileSync(path) });
      }
    },
  };
}

// The imprint and the privacy page name the operator from $QUERVIA_OPERATOR or web/operator.json (operator.ts). Without
// one they would name the placeholders of operator.example.json, and such a site must not go online: a build then stops,
// unless QUERVIA_EXAMPLE_OPERATOR=1 says it is only for checks (CI, verify.sh, any checkout without the file).
function operator(): Plugin {
  return {
    name: "quervia-operator",
    buildStart() {
      if (!loadOperator().example) return;
      const message =
        "No operator file ($QUERVIA_OPERATOR or web/operator.json): imprint and privacy page would name the placeholders of operator.example.json";
      if (process.env.QUERVIA_EXAMPLE_OPERATOR === "1") this.warn(message);
      else
        this.error(
          `${message}. Point QUERVIA_OPERATOR at the operator file (copy operator.example.json), or set QUERVIA_EXAMPLE_OPERATOR=1 for a build only for checks.`,
        );
    },
    transformIndexHtml(html) {
      return fillOperator(html, loadOperator());
    },
  };
}

export default defineConfig({
  plugins: [glyphs(), operator()],
  build: {
    // The page about Quervia (index.html, served as /), the map (karte.html, served as /karte and /route), the Android
    // download page (app.html, served as /app), the Play test page (testen.html, served as /testen), the privacy page and
    // the imprint (datenschutz.html and impressum.html, served as /datenschutz and /impressum; backend/Caddyfile).
    rollupOptions: {
      input: {
        main: join(__dirname, "index.html"),
        karte: join(__dirname, "karte.html"),
        app: join(__dirname, "app.html"),
        testen: join(__dirname, "testen.html"),
        datenschutz: join(__dirname, "datenschutz.html"),
        impressum: join(__dirname, "impressum.html"),
      },
    },
    // No inline scripts or styles: the Content-Security-Policy in backend/Caddyfile allows only own files.
    assetsInlineLimit: 0,
    modulePreload: { polyfill: false },
    chunkSizeWarningLimit: 1500,
  },
  server: {
    // During development the gateway runs locally (backend/compose.yaml publishes it on loopback port 18750).
    proxy: { "/api": { target: "http://127.0.0.1:18750", rewrite: (path) => path.replace(/^\/api/, "") } },
  },
});
