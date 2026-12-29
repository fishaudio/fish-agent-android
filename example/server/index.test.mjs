// The token backend as a process of its own, the way the README starts it.
// Nothing here reaches the Fish API: every request is one the backend
// answers by itself.
//
//   node --test example/server/index.test.mjs
import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { networkInterfaces } from "node:os";
import { createInterface } from "node:readline";
import { after, before, test } from "node:test";
import { fileURLToPath } from "node:url";

/** Starts a backend with [env] and gives it with the address its first line names. */
async function start(env) {
  const child = spawn(process.execPath, [fileURLToPath(new URL("index.mjs", import.meta.url))], {
    // Port 0: any free port, which the backend names in its first line.
    env: { ...process.env, FISH_API_KEY: "not-a-key", FISH_AGENT_ID: "not-an-agent", PORT: "0", ...env },
    stdio: ["ignore", "pipe", "inherit"],
  });
  const [line] = await Promise.race([
    createInterface({ input: child.stdout })[Symbol.asyncIterator]().next().then((it) => [it.value]),
    new Promise((_, reject) => child.once("exit", (code) => reject(new Error(`the backend ended with ${code}`)))),
  ]);
  const address = /token backend on (http:\/\/\S+)/.exec(line)?.[1];
  assert.ok(address, `the backend's first line names no address: ${line}`);
  return { process: child, url: address };
}

let backend;
let url;

before(async () => {
  // An empty LISTEN_HOST, as a line `LISTEN_HOST=` in an env file gives, has
  // to count as none. HOST is not the backend's: it is here what conda sets it to.
  ({ process: backend, url } = await start({ LISTEN_HOST: "", HOST: "x86_64-conda-linux-gnu" }));
});

after(() => backend?.kill());

const post = (body) => fetch(`${url}/agent-session`, { method: "POST", body });

test("it listens on this machine only, unless a host is set, whatever HOST says", () => {
  assert.equal(new URL(url).hostname, "127.0.0.1");
});

test("with LISTEN_HOST it listens there", async (t) => {
  const everywhere = await start({ LISTEN_HOST: "0.0.0.0" });
  t.after(() => everywhere.process.kill());
  assert.equal(new URL(everywhere.url).hostname, "0.0.0.0");
});

test("an IPv6 address is named the way a URL writes it", async (t) => {
  const hasIpv6 = Object.values(networkInterfaces()).flat().some((it) => it.address === "::1");
  if (!hasIpv6) return t.skip("this machine has no IPv6 loopback");
  const onIpv6 = await start({ LISTEN_HOST: "::1" });
  t.after(() => onIpv6.process.kill());
  assert.equal(new URL(onIpv6.url).hostname, "[::1]");
  assert.equal((await fetch(`${onIpv6.url}/agent-session`)).status, 404);
});

for (const body of ["null", "[]", "3", '"text"', "{"]) {
  test(`a body that is not a JSON object is refused: ${body}`, async () => {
    assert.equal((await post(body)).status, 400);
  });
}

test("anything but POST /agent-session is not found", async () => {
  assert.equal((await fetch(`${url}/agent-session`)).status, 404);
  assert.equal((await fetch(`${url}/elsewhere`, { method: "POST", body: "{}" })).status, 404);
});

test("after all of that it is still running", async () => {
  assert.equal(backend.exitCode, null);
  assert.equal((await post("null")).status, 400);
});
