// The example app on a device, with no backend and no key: both builds
// install, start and survive a call that fails.
//
//   node --test example/device-tests/smoke.test.mjs
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { after, before, describe, test } from "node:test";
import {
  DEBUG_APK,
  Logcat,
  RELEASE_APK,
  awaitNetwork,
  callService,
  command,
  foregroundCallService,
  inForeground,
  install,
  launch,
  noCallService,
  pid,
  poll,
  pressHome,
  sleep,
} from "./lib/device.mjs";
import { startFakeBackend } from "./lib/fake-backend.mjs";

const properties = await readFile(new URL("../../gradle.properties", import.meta.url), "utf8");
const sdkVersion = /^VERSION_NAME=(.+)$/m.exec(properties)[1].trim();

const builds = [
  { name: "debug", apk: DEBUG_APK },
  // Minified with R8, so this is also where a missing keep rule shows.
  { name: "release", apk: RELEASE_APK },
];

/** Per test. */
const LIMIT = { timeout: 120_000 };

for (const { name, apk } of builds) {
  describe(`the ${name} build`, () => {
    const logcat = new Logcat();
    let backend;
    let appPid;

    before(async () => {
      backend = await startFakeBackend();
      await install(apk);
      await awaitNetwork();
      logcat.start();
    });

    after(async () => {
      logcat.stop();
      await logcat.save(`smoke-${name}`);
      await backend?.close();
    });

    test("starts idle", LIMIT, async () => {
      await launch();
      await logcat.waitFor(/^launch mutedSpeechDetection=false$/);
      await logcat.waitFor(/^state status=IDLE /);
      appPid = await pid();
      assert.ok(appPid, "the app is not running");
    });

    test("a public agent request carries the Origin it was given", LIMIT, async () => {
      const mark = logcat.mark();
      await command("start-public", `forbidden|${backend.url}|https://device-test.example`);
      await logcat.waitFor(/^cmd cmd=start-public /, { from: mark, timeoutMs: 10_000 });
      await logcat.waitFor(/^shown-error message=origin_forbidden: /, { from: mark, errorsFail: false });

      const request = backend.requests.at(-1);
      assert.equal(request.headers.origin, "https://device-test.example");
      assert.equal(request.headers["x-fish-sdk"], `agent-android/${sdkVersion}`);
      assert.equal(JSON.parse(request.body).agent_id, "forbidden");
      await logcat.settled("IDLE");
      await noCallService();
    });

    // The session is created and LiveKit's room with it, which loads its
    // native library. Joining then fails, since the room is not a real one.
    test("a public agent request carries no Origin by default, and a room that cannot be reached fails the start", LIMIT, async () => {
      const mark = logcat.mark();
      await command("start-public", `unreachable|${backend.url}`);
      await logcat.waitFor(/^shown-error message=connection_failed: /, { from: mark, timeoutMs: 60_000, errorsFail: false });

      const request = backend.requests.find((it) => it.method === "POST" && it.body.includes("unreachable"));
      assert.ok(request, "the session request did not arrive");
      assert.equal(request.headers.origin, undefined);
      await logcat.settled("IDLE");
      await noCallService();
    });

    // A start with the microphone runs the call service from its first
    // moment, so a room that never answers is enough to see the service.
    test("the call service runs in the foreground while a call connects, and stops when the start fails", LIMIT, async () => {
      const mark = logcat.mark();
      await command("start-public", `hanging|${backend.url}`);
      const service = await foregroundCallService();
      assert.notEqual(service.microphone, false, "the service is not a microphone service");

      await pressHome();
      await poll("the app to leave the foreground", async () => !(await inForeground()));
      await sleep(2_000);
      assert.equal((await callService())?.foreground, true, "the call service did not stay in the foreground");

      await logcat.waitFor(/^shown-error message=connection_failed: /, { from: mark, timeoutMs: 90_000, errorsFail: false });
      await logcat.settled("IDLE");
      await noCallService();
    });

    test("hanging up while a call connects ends it and stops the service", LIMIT, async () => {
      const mark = logcat.mark();
      const joins = backend.roomConnections();
      await command("start-public", `hanging|${backend.url}`);
      await foregroundCallService();
      // Once the app is joining the room, so the hangup lands at the same point of the start every time.
      await poll("the app to start joining the room", () => backend.roomConnections() > joins);

      await command("hangup");
      await logcat.waitFor(/^state status=ENDED /, { from: mark, timeoutMs: 10_000 });
      await noCallService();
      assert.deepEqual(logcat.events.slice(mark).filter((event) => event.startsWith("shown-error ")), []);
    });

    test("hanging up while the session request is on its way ends the call and shows no error", LIMIT, async () => {
      const mark = logcat.mark();
      const requests = backend.requests.length;
      await command("start-public", `slow|${backend.url}`);
      await poll("the session request to arrive", () => backend.requests.length > requests);

      await command("hangup");
      await logcat.waitFor(/^state status=ENDED /, { from: mark, timeoutMs: 10_000 });
      // Well before the backend gives up on the request. The hangup does not wait for it.
      await noCallService({ timeoutMs: 6_000 });
      assert.deepEqual(logcat.events.slice(mark).filter((event) => event.startsWith("shown-error ")), []);
    });

    test("the app is still running and did not crash", LIMIT, async () => {
      assert.equal(logcat.crashed(), false, "the app crashed, see the logcat artifact");
      assert.equal(await pid(), appPid);
    });

    // Last, since it starts the app again. What the option does to a call needs a real one.
    test("a launch can turn muted-speech detection on", LIMIT, async () => {
      const mark = logcat.mark();
      await launch({ mutedSpeechDetection: true });
      await logcat.waitFor(/^launch mutedSpeechDetection=true$/, { from: mark });
      await logcat.waitFor(/^state status=IDLE /, { from: mark });
      assert.equal(logcat.crashed(), false, "the app crashed, see the logcat artifact");
    });
  });
}
