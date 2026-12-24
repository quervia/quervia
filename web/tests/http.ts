import { request as httpsRequest } from "node:https";

export const port = Number(process.env.E2E_HTTPS_PORT ?? "18444");
/** Host name of the website behind the local proxy. */
export const WEB = "web.localhost";
export const password = process.env.E2E_PASSWORD ?? "";

export interface Answer {
  status: number;
  headers: Record<string, string | string[] | undefined>;
  body: string;
}

/** HTTPS straight to the local proxy for a given host name, without relying on *.localhost resolving in Node. */
export function get(
  host: string,
  path: string,
  options: { auth?: boolean; method?: string; headers?: Record<string, string> } = {},
): Promise<Answer> {
  const headers: Record<string, string> = { ...options.headers };
  if (options.auth) headers.Authorization = `Basic ${Buffer.from(`e2e:${password}`).toString("base64")}`;
  return new Promise((resolve, reject) => {
    const req = httpsRequest(
      {
        host: "127.0.0.1",
        port,
        path,
        method: options.method,
        servername: host,
        headers: { Host: `${host}:${port}`, ...headers },
        rejectUnauthorized: false,
      },
      (res) => {
        let body = "";
        res.setEncoding("utf8");
        res.on("data", (chunk) => (body += chunk));
        res.on("end", () => resolve({ status: res.statusCode ?? 0, headers: res.headers, body }));
      },
    );
    req.on("error", reject);
    req.end();
  });
}
