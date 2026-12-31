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
  OTHER_APK,
  OTHER_APP,
  RELEASE_APK,
  awaitNetwork,
  callService,
  command,
  commandFromOtherApp,
  foregroundCallService,
  inForeground,
  install,
  launch,
  noCallService,
  pid,
  poll,
  pressBack,
  pressHome,
  rotate,
  screenshot,
  shell,
  showing,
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
      await install(OTHER_APK, OTHER_APP);
      await awaitNetwork();
      logcat.start();
    });

    after(async () => {
      logcat.stop();
      await logcat.save(`smoke-${name}`);
      await backend?.close();
    });

    // Before anything has opened the app. The first command finds no screen
    // of it and opens the main screen. The commands after it arrive too: the
    // one sent while the app is still starting, and the ones sent once it shows.
    test("a command opens the app when no screen of it is open, and the commands after it arrive too", LIMIT, async () => {
      await command("tab", "events");
      await command("tab", "transcript");
      await logcat.waitFor(/^cmd cmd=tab text=transcript$/);
      await command("tab", "audio");
      await logcat.waitFor(/^cmd cmd=tab text=audio$/);
      await command("tab", "chat");
      await logcat.waitFor(/^cmd cmd=tab text=chat$/);
      assert.deepEqual(
        logcat.events.filter((event) => event.startsWith("cmd ")),
        ["cmd cmd=tab text=events", "cmd cmd=tab text=transcript", "cmd cmd=tab text=audio", "cmd cmd=tab text=chat"],
      );
    });

    test("starts idle", LIMIT, async () => {
      await launch();
      await logcat.waitFor(/^launch mutedSpeechDetection=false$/);
      await logcat.waitFor(/^state status=IDLE /);
      appPid = await pid();
      assert.ok(appPid, "the app is not running");
    });

    // A command can start a call and say where an API key goes. The main
    // screen, which any app can start, takes none from the Intent that
    // starts it, and the Activity that takes them is one Android lets only
    // adb start. The tests after this one send the same command from adb.
    test("another app cannot send a command", LIMIT, async () => {
      const mark = logcat.mark();
      const sent = logcat.otherApp.length;
      const requests = backend.requests.length;
      await commandFromOtherApp("start-public", `unreachable|${backend.url}`);
      await poll("the other app to have sent its Intents", () => logcat.otherApp.length > sent);
      assert.equal(logcat.otherApp.at(-1), "sent command-activity=refused main-activity=started");

      // Long enough for a command to be taken and its session request to arrive.
      await sleep(5_000);
      assert.deepEqual(logcat.events.slice(mark).filter((event) => event.startsWith("cmd ")), []);
      assert.equal(backend.requests.length, requests, "a session request arrived");
      assert.equal(logcat.states().at(-1)?.status, "IDLE");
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

    // Android makes the Activity anew when the screen turns. The start is
    // the screen's, not one Activity's: it goes on, and when it fails, the
    // Activity that is there then shows it. With a key the session request
    // is the app's own, as it is with a token backend.
    test("a start goes on when the screen turns while the session request is on its way", LIMIT, async () => {
      const mark = logcat.mark();
      const requests = backend.requests.length;
      const joins = backend.roomConnections();
      await command("start-key", `device-test-key|held|${backend.url}`);
      await poll("the session request to arrive", () => backend.requests.length > requests);

      await rotate(true);
      let turned;
      try {
        turned = await logcat.waitFor(/^recreated$/, { from: mark, timeoutMs: 20_000 });
        backend.release();
        // The app goes on to the room it was given.
        await poll("the app to start joining the room", () => backend.roomConnections() > joins, { timeoutMs: 20_000 });
        // The room says nothing, so the start fails, and the new Activity says so.
        await logcat.waitFor(/^shown-error message=connection_failed: /, { from: turned.next, timeoutMs: 90_000, errorsFail: false });
      } finally {
        await rotate(false);
      }
      // Upright again, with the Activity that follows. It shows the error it found, before it says it is there.
      await logcat.waitFor(/^recreated$/, { from: turned.next, timeoutMs: 20_000, errorsFail: false });
      await logcat.settled("IDLE");
      await noCallService();
    });

    // A test build carries a key and creates the session itself. Here the
    // key comes with the command, and the room cannot be reached.
    test("a call started with an API key asks for the session with that key", LIMIT, async () => {
      const mark = logcat.mark();
      await command("start-key", `device-test-key|key-agent|${backend.url}`);
      await logcat.waitFor(/^shown-error message=connection_failed: /, { from: mark, timeoutMs: 60_000, errorsFail: false });

      const request = backend.requests.find((it) => it.method === "POST" && it.body.includes("key-agent"));
      assert.ok(request, "the session request did not arrive");
      assert.equal(request.headers.authorization, "Bearer device-test-key");
      assert.equal(JSON.parse(request.body).agent_id, "key-agent");
      assert.deepEqual(logcat.events.slice(mark).filter((event) => event.includes("device-test-key")), [], "the key is in the log");
      await logcat.settled("IDLE");
      await noCallService();
    });

    // A Conversation keeps the options it was made with. The app makes
    // another one when the next call starts after such a setting changed,
    // and the screen follows the new one.
    test("a changed conversation setting makes a new Conversation for the next call", LIMIT, async () => {
      const mark = logcat.mark();
      await command("set", "mutedSpeechDetection=true");
      await command("start-public", `unreachable|${backend.url}`);
      const made = await logcat.waitFor(/^conversation .*mutedSpeechDetection=true$/, { from: mark, errorsFail: false });
      await logcat.waitFor(/^state status=IDLE /, { from: made.next, errorsFail: false });
      await logcat.waitFor(/^shown-error message=connection_failed: /, { from: made.next, timeoutMs: 60_000, errorsFail: false });
      await logcat.settled("IDLE");
      await noCallService();

      // Back, and the Conversation with it.
      const back = logcat.mark();
      await command("set", "mutedSpeechDetection=false");
      await command("start-public", `forbidden|${backend.url}`);
      await logcat.waitFor(/^conversation .*mutedSpeechDetection=false$/, { from: back, errorsFail: false });
      await logcat.waitFor(/^shown-error message=origin_forbidden: /, { from: back, errorsFail: false });
      await logcat.settled("IDLE");
    });

    // After the calls above, so that the tabs have something on them. The
    // pictures are in the CI artifact, for a look at the screens.
    test("every tab and the settings screen show", LIMIT, async () => {
      await launch();
      await command("frames", "on");
      for (const tab of ["chat", "transcript", "events", "audio"]) {
        await command("tab", tab);
        await sleep(1_500);
        await screenshot(`${name}-${tab}`);
      }
      await command("frames", "off");

      const mark = logcat.mark();
      await command("settings");
      await logcat.waitFor(/^settings shown$/, { from: mark, timeoutMs: 10_000 });
      await poll("the settings screen to be in front", () => showing("SettingsActivity"));
      // In front is not yet drawn.
      await sleep(1_500);
      await screenshot(`${name}-settings`);
      await pressBack();
      await poll("the main screen to be back", () => showing("MainActivity"));

      // With the keyboard up, the field that is typed in has to stay in view. An emulator has a hardware
      // keyboard and shows the one on the screen only when told to. The tap is where the field is.
      await shell("settings put secure show_ime_with_hard_keyboard 1");
      const [, width, height] = /(\d+)x(\d+)/.exec(await shell("wm size"));
      await shell(`input tap ${Math.round(width * 0.2)} ${Math.round(height * 0.89)}`);
      await sleep(3_000);
      await screenshot(`${name}-typing`);
      await shell("settings put secure show_ime_with_hard_keyboard 0");
    });

    test("the app is still running and did not crash", LIMIT, async () => {
      assert.equal(logcat.crashed(), false, "the app crashed, see the logcat artifact");
      assert.equal(await pid(), appPid);
    });
  });
}
