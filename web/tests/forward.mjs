// Runs a command and, for as long as it runs, passes raw TCP connections from one address to another; ends with the
// command's exit code. A path of a Unix socket reaches across network namespaces, a port does not (web/tests/e2e.sh).
// Usage: node forward.mjs <from> <to> <command> [args]; an address is a port on 127.0.0.1 or the path of a socket.
import { spawn } from "node:child_process";
import { connect, createServer } from "node:net";

const [from, to, command, ...args] = process.argv.slice(2);
// Without noDelay small answers would wait for the other side's acknowledgement.
const OPTIONS = { allowHalfOpen: true, noDelay: true };

function address(text) {
  return /^\d+$/.test(text) ? { host: "127.0.0.1", port: Number(text) } : { path: text };
}

const server = createServer(OPTIONS, (client) => {
  const target = connect({ ...address(to), ...OPTIONS });
  client.pipe(target).pipe(client);
  // A connection that breaks on one side must break on the other too, not stay open without an answer.
  client.on("error", () => target.destroy());
  target.on("error", () => client.destroy());
});

server.listen(address(from), () => {
  const child = spawn(command, args, { stdio: "inherit" });
  // Ctrl-C reaches the command by itself; it still needs its connections while it ends.
  process.on("SIGINT", () => {});
  for (const signal of ["SIGTERM", "SIGHUP"]) process.on(signal, () => child.kill(signal));
  child.on("error", (error) => {
    console.error(`${command}: ${error.message}`);
    process.exit(127);
  });
  child.on("exit", (code) => process.exit(code ?? 1));
});
