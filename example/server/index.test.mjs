// The token backend as a process of its own, the way the README starts it.
// Nothing here reaches the Fish API: every request is one the backend
// answers by itself.
//
//   node --test example/server/index.test.mjs
import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { createInterface } from "node:readline";
import { after, before, test } from "node:test";
import { fileURLToPath } from "node:url";

let backend;
let url;

before(async () => {
  backend = spawn(process.execPath, [fileURLToPath(new URL("index.mjs", import.meta.url))], {
    // Port 0: any free port, which the backend names in its first line. An
    // empty HOST, as a line `HOST=` in an env file gives, has to count as none.
    env: { ...process.env, FISH_API_KEY: "not-a-key", FISH_AGENT_ID: "not-an-agent", PORT: "0", HOST: "" },
    stdio: ["ignore", "pipe", "inherit"],
  });
  const [line] = await Promise.race([
    createInterface({ input: backend.stdout })[Symbol.asyncIterator]().next().then((it) => [it.value]),
    new Promise((_, reject) => backend.once("exit", (code) => reject(new Error(`the backend ended with ${code}`)))),
  ]);
  url = /token backend on (http:\/\/\S+)/.exec(line)?.[1];
  assert.ok(url, `the backend's first line names no address: ${line}`);
});

after(() => backend?.kill());

const post = (body) => fetch(`${url}/agent-session`, { method: "POST", body });

test("it listens on this machine only, unless a host is set", () => {
  assert.equal(new URL(url).hostname, "127.0.0.1");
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
