// Real calls: the example app on a device, the token backend in ../server,
// and a published agent. Needs FISH_API_KEY and FISH_AGENT_ID, and skips
// without them. Every call is billed to the key's account.
//
// The agent has to speak first, and must not hang up on a minute of silence.
//
//   FISH_API_KEY=... FISH_AGENT_ID=... node --test example/device-tests/calls.test.mjs
import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { after, afterEach, before, beforeEach, describe, test } from "node:test";
import { fileURLToPath } from "node:url";
import {
  DEBUG_APK,
  Logcat,
  RELEASE_APK,
  apiLevel,
  awaitNetwork,
  callService,
  command,
  forceStop,
  foregroundCallService,
  inForeground,
  install,
  launch,
  noCallService,
  pid,
  poll,
  pressHome,
  shell,
  sleep,
} from "./lib/device.mjs";

const API = "https://api.fish.audio";
const API_KEY = process.env.FISH_API_KEY;
const missing = ["FISH_API_KEY", "FISH_AGENT_ID"].filter((name) => !process.env[name]);
const skip = missing.length > 0 ? `${missing.join(" and ")} not set` : false;

const LIVE = ["CONNECTING", "CONNECTED", "RECONNECTING"];

/** Per test. The slowest one waits out a reconnect. */
const LIMIT = { timeout: 240_000 };

describe("calls with a real agent", { skip }, () => {
  const logcat = new Logcat();
  let tokenBackend;
  /** Sessions this run started that are not known to have ended. */
  const open = new Set();

  before(async () => {
    tokenBackend = await startTokenBackend();
    await install(DEBUG_APK);
    await awaitNetwork();
    logcat.start();
  });

  // A test that failed may have left a call up. Start the next one clean.
  beforeEach(async () => {
    const status = logcat.states().at(-1)?.status;
    if ((await pid()) === null || LIVE.includes(status)) {
      await forceStop();
      const mark = logcat.mark();
      await launch();
      await logcat.waitFor(/^state status=IDLE /, { from: mark });
    }
  });

  // Never leave a billed session running behind a failed test.
  afterEach(async () => {
    for (const sessionId of open) await endFromBackend(sessionId).catch(() => {});
    open.clear();
  });

  after(async () => {
    logcat.stop();
    await logcat.save("calls");
    tokenBackend?.kill();
  });

  /** Sends a start command and waits for the call to be connected. */
  async function startCall(cmd) {
    const mark = logcat.mark();
    await command(cmd);
    await logcat.waitFor(/^state status=CONNECTED /, { from: mark, timeoutMs: 60_000 });
    const sessionId = (await logcat.waitFor(/^connect sessionId=(\S+)/, { from: mark }))[1];
    open.add(sessionId);
    console.log(`session ${sessionId}`);
    return { mark, sessionId };
  }

  const agentSpoke = (from) => logcat.waitFor(/^message role=AGENT text=\S/, { from, timeoutMs: 60_000 });

  /** Types a message and waits for the agent's answer to it. */
  async function askAndGetAnAnswer() {
    const mark = logcat.mark();
    await command("msg", "Please answer with one short sentence.");
    await logcat.waitFor(/^message role=USER /, { from: mark });
    await agentSpoke(mark);
  }

  async function hangUp({ sessionId }) {
    const mark = logcat.mark();
    await command("hangup");
    await logcat.waitFor(/^state status=ENDED .*endReason=user_hangup$/, { from: mark });
    await logcat.waitFor(/^disconnect reason=user_hangup$/, { from: mark });
    open.delete(sessionId);
    await noCallService();
  }

  test("a text call gets the opening line and an answer to a typed message, and runs no service", LIMIT, async () => {
    const call = await startCall("start-text");
    await agentSpoke(call.mark);
    await askAndGetAnAnswer();
    assert.equal(await callService(), null, "a call without the microphone ran the call service");
    await hangUp(call);
  });

  test("a call with the microphone keeps its foreground service while the app is in the background", LIMIT, async () => {
    const call = await startCall("start");
    assert.notEqual((await foregroundCallService()).microphone, false, "the service is not a microphone service");
    await agentSpoke(call.mark);

    await pressHome();
    await poll("the app to leave the foreground", async () => !(await inForeground()));
    const mark = logcat.mark();
    await sleep(15_000);
    assert.deepEqual(
      logcat.states(mark).filter((state) => state.status !== "CONNECTED"),
      [],
      "the call did not stay connected in the background",
    );
    assert.equal(logcat.states().at(-1).status, "CONNECTED");
    assert.equal((await callService())?.foreground, true, "the call service is not in the foreground");

    await hangUp(call);
  });

  test("a call started without the microphone gets its service at the first unmute", LIMIT, async () => {
    const call = await startCall("start-text");
    await logcat.waitFor(/^state status=CONNECTED .*muted=true /, { from: call.mark });
    assert.equal(await callService(), null);

    const mark = logcat.mark();
    await command("unmute");
    const unmuted = await logcat.waitFor(/^state status=CONNECTED .*muted=false /, { from: mark });
    await foregroundCallService();

    await command("mute");
    await logcat.waitFor(/^state status=CONNECTED .*muted=true /, { from: unmuted.next });

    await hangUp(call);
  });

  test("a call with the microphone keeps its foreground service while the screen is off", LIMIT, async () => {
    const call = await startCall("start");
    await foregroundCallService();
    await agentSpoke(call.mark);

    const mark = logcat.mark();
    try {
      await shell("input keyevent KEYCODE_SLEEP");
      await sleep(10_000);
      assert.deepEqual(
        logcat.states(mark).filter((state) => state.status !== "CONNECTED"),
        [],
        "the call did not stay connected with the screen off",
      );
      assert.equal((await callService())?.foreground, true, "the call service is not in the foreground");
    } finally {
      await shell("input keyevent KEYCODE_WAKEUP");
      // Dismisses the lock screen of an emulator that has no lock set.
      await shell("input keyevent KEYCODE_MENU");
    }

    await hangUp(call);
  });

  test("a call started right after a hangup has its foreground service", LIMIT, async () => {
    const first = await startCall("start");
    await foregroundCallService();

    const mark = logcat.mark();
    await command("restart");
    const hungUp = await logcat.waitFor(/^disconnect reason=user_hangup$/, { from: mark });
    open.delete(first.sessionId);
    await logcat.waitFor(/^state status=CONNECTED /, { from: hungUp.next, timeoutMs: 60_000 });
    const sessionId = (await logcat.waitFor(/^connect sessionId=(\S+)/, { from: hungUp.next }))[1];
    open.add(sessionId);
    assert.notEqual(sessionId, first.sessionId);
    // Long enough for the first call's stop to have reached the service.
    await sleep(3_000);
    assert.equal((await callService())?.foreground, true, "the second call has no foreground service");

    await hangUp({ sessionId });
  });

  test("a call ended by the backend ends in the app and stops the service", LIMIT, async () => {
    const call = await startCall("start");
    await foregroundCallService();

    const mark = logcat.mark();
    await endFromBackend(call.sessionId);
    // Any reason will do. The runtime announces an end through the API as a hangup by the user.
    await logcat.waitFor(/^state status=ENDED .*endReason=(?!null$)\S+$/, { from: mark });
    open.delete(call.sessionId);
    await noCallService();
  });

  test("a call comes back after 12 seconds without a network", LIMIT, async (t) => {
    if ((await apiLevel()) < 30) return t.skip("airplane mode cannot be set from adb before Android 11");
    const call = await startCall("start-text");
    await agentSpoke(call.mark);

    const mark = logcat.mark();
    try {
      await shell("cmd connectivity airplane-mode enable");
      await logcat.waitFor(/^state status=RECONNECTING /, { from: mark, timeoutMs: 40_000 });
      await sleep(12_000);
    } finally {
      await shell("cmd connectivity airplane-mode disable");
    }
    await awaitNetwork();
    const reconnecting = logcat.mark();
    await logcat.waitFor(/^state status=CONNECTED /, { from: reconnecting, timeoutMs: 90_000 });
    await askAndGetAnAnswer();

    await hangUp(call);
  });

  // Last, since it replaces the installed app.
  test("the minified release build completes a call", LIMIT, async () => {
    await install(RELEASE_APK);
    const call = await startCall("start");
    await foregroundCallService();
    await agentSpoke(call.mark);
    await askAndGetAnAnswer();
    await hangUp(call);
    assert.equal(logcat.crashed(), false, "the app crashed, see the logcat artifact");
  });
});

/** The example's token backend, on the port the app is built to ask. */
async function startTokenBackend() {
  const child = spawn(process.execPath, [fileURLToPath(new URL("../server/index.mjs", import.meta.url))], {
    env: { ...process.env, PORT: "3001" },
    stdio: ["ignore", "pipe", "inherit"],
  });
  await new Promise((resolve, reject) => {
    child.stdout.once("data", resolve);
    child.once("exit", (code) => reject(new Error(`The token backend exited with code ${code}`)));
  });
  return child;
}

async function endFromBackend(sessionId) {
  const response = await fetch(`${API}/v1/agent/sessions/${sessionId}/end`, {
    method: "POST",
    headers: { Authorization: `Bearer ${API_KEY}` },
  });
  if (!response.ok) throw new Error(`Ending session ${sessionId} answered HTTP ${response.status}`);
}
