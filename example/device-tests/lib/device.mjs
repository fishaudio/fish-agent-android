// What the device tests share: adb, the example app's commands, and its log.
import { execFile, spawn } from "node:child_process";
import { mkdir, writeFile } from "node:fs/promises";
import { createInterface } from "node:readline";
import { fileURLToPath } from "node:url";
import { promisify } from "node:util";

const run = promisify(execFile);

export const APP = "com.fishaudio.agent.example";
/** Stands for any other app on the device (device-tests/other-app). */
export const OTHER_APP = "com.fishaudio.agent.example.otherapp";
/** The machine running the tests, as an emulator reaches it. */
export const HOST_FROM_DEVICE = "10.0.2.2";

const EXAMPLE_DIR = fileURLToPath(new URL("../..", import.meta.url));
const OUTPUT_DIR = fileURLToPath(new URL("../build", import.meta.url));
export const DEBUG_APK = `${EXAMPLE_DIR}app/build/outputs/apk/debug/app-debug.apk`;
/** Built with -PfishAgent.automation=true, or the app ignores the commands. */
export const RELEASE_APK = `${EXAMPLE_DIR}app/build/outputs/apk/release/app-release.apk`;
export const OTHER_APK = `${EXAMPLE_DIR}device-tests/other-app/build/outputs/apk/debug/other-app-debug.apk`;

export const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

export async function adb(...args) {
  const { stdout } = await run("adb", args, { maxBuffer: 64 * 1024 * 1024, timeout: 60_000 });
  return stdout;
}

export const shell = (command) => adb("shell", command);

/** A freshly booted emulator can be up before its network is. */
export async function awaitNetwork() {
  await poll(
    `the device to reach this machine at ${HOST_FROM_DEVICE}`,
    () => shell(`ping -c 1 -W 2 ${HOST_FROM_DEVICE}`).then(() => true, () => false),
    { timeoutMs: 90_000, everyMs: 1_000 },
  );
}

const quote = (text) => `'${text.replaceAll("'", `'\\''`)}'`;

/** Calls `check` until it returns something truthy, and returns that. */
export async function poll(what, check, { timeoutMs = 15_000, everyMs = 500 } = {}) {
  const deadline = Date.now() + timeoutMs;
  for (;;) {
    const value = await check();
    if (value) return value;
    if (Date.now() > deadline) throw new Error(`Timed out after ${timeoutMs} ms waiting for ${what}`);
    await sleep(everyMs);
  }
}

// ---- the app ----

/**
 * Installs a fresh copy with every runtime permission granted. Not streamed,
 * since a streamed install often never returns on an Android 7 emulator, and
 * with a time limit and more than one try all the same.
 */
export async function install(apk, app = APP) {
  await adb("uninstall", app).catch(() => {});
  for (let attempt = 1; ; attempt++) {
    try {
      await run("adb", ["install", "--no-streaming", "-g", apk], { timeout: 90_000 });
      return;
    } catch (error) {
      if (attempt === 3) throw error;
      console.log(`adb install did not finish, trying again (${error.message.split("\n")[0]})`);
    }
  }
}

export async function pid() {
  const out = await shell(`pidof ${APP} || true`);
  return out.trim() || null;
}

/** Starts the app, or brings it to the front. */
export async function launch() {
  await shell(`am start -W -n ${APP}/.MainActivity`);
}

const commandExtras = (cmd, text) => `--es cmd ${cmd}` + (text === undefined ? "" : ` --es text ${quote(text)}`);

/**
 * One of the app's scripted commands (see "Scripted checks" in the example's
 * README). It goes to the Activity that Android lets only adb start.
 */
export async function command(cmd, text) {
  await shell(`am start -n ${APP}/.CommandActivity ${commandExtras(cmd, text)}`);
}

/** Has the other app send the same command, the two ways an app could try. */
export async function commandFromOtherApp(cmd, text) {
  await shell(`am start -n ${OTHER_APP}/.SendActivity ${commandExtras(cmd, text)}`);
}

/** Turns the screen on its side or back upright. Android makes the app's Activity anew each time. */
export async function rotate(onItsSide) {
  await shell("settings put system accelerometer_rotation 0");
  await shell(`settings put system user_rotation ${onItsSide ? 1 : 0}`);
}

export async function pressHome() {
  await shell("input keyevent KEYCODE_HOME");
}

export async function pressBack() {
  await shell("input keyevent KEYCODE_BACK");
}

export async function inForeground() {
  const out = await shell("dumpsys activity activities");
  return out.split("\n").some((line) => /ResumedActivity/i.test(line) && line.includes(APP));
}

/** Whether this screen of the app is the one in front, for example `MainActivity`. */
export async function showing(activity) {
  const out = await shell("dumpsys activity activities");
  return out.split("\n").some((line) => /ResumedActivity/i.test(line) && line.includes(`${APP}/.${activity}`));
}

/** A picture of the screen as `build/<name>.png`, for the CI artifact. */
export async function screenshot(name) {
  await mkdir(OUTPUT_DIR, { recursive: true });
  const { stdout } = await run("adb", ["exec-out", "screencap", "-p"], {
    encoding: "buffer",
    maxBuffer: 64 * 1024 * 1024,
    timeout: 60_000,
  });
  await writeFile(`${OUTPUT_DIR}/${name}.png`, stdout);
}

/**
 * The SDK's call service as Android reports it, or null when it is not
 * running. `microphone` is null where this Android version does not print
 * the service's type.
 */
export async function callService() {
  const out = await shell(`dumpsys activity services ${APP}`);
  const record = out
    .split(/^\s*\* ServiceRecord\{/m)
    .slice(1)
    .find((block) => /FishCallService[ }]/.test(block.split("\n")[0]));
  if (!record) return null;
  const types = record.match(/\btypes=(?:0x)?([0-9a-f]+)/i);
  return {
    foreground: /isForeground=true/.test(record),
    // FOREGROUND_SERVICE_TYPE_MICROPHONE
    microphone: types ? (parseInt(types[1], 16) & 0x80) !== 0 : null,
  };
}

export const foregroundCallService = () =>
  poll("the call service to run in the foreground", async () => {
    const service = await callService();
    return service?.foreground ? service : null;
  });

/** The service is gone and stays gone. A stop can land before the start it follows. */
export async function noCallService({ timeoutMs = 15_000 } = {}) {
  await poll("the call service to stop", async () => (await callService()) === null, { timeoutMs });
  await sleep(1_500);
  if ((await callService()) !== null) throw new Error("The call service came back after it had stopped");
}

// ---- the app's log ----

const LOG_FILTER = ["FishExample:V", "FishOtherApp:V", "FishAgent:V", "AndroidRuntime:E", "ActivityManager:W", "*:S"];
const LOG_LINE = /^\S+\s+\S+\s+\d+\s+\d+\s+[VDIWEF]\s+(\S+?)\s*: (.*)$/;

/**
 * Follows logcat from now on. The example logs one line per state change and
 * event under the tag FishExample, such as
 * `state status=CONNECTED mode=LISTENING muted=false route=auto endReason=null`.
 */
export class Logcat {
  /** The example's lines, without the logcat prefix. */
  events = [];
  /** The other app's lines. */
  otherApp = [];
  #raw = [];
  #child = null;
  #wake = () => {};

  start() {
    this.#child = spawn("adb", ["logcat", "-v", "threadtime", "-T", "1", ...LOG_FILTER], {
      stdio: ["ignore", "pipe", "inherit"],
    });
    createInterface({ input: this.#child.stdout }).on("line", (line) => {
      this.#raw.push(line);
      const match = LOG_LINE.exec(line);
      if (match?.[1] === "FishExample") this.events.push(match[2]);
      if (match?.[1] === "FishOtherApp") this.otherApp.push(match[2]);
      this.#wake();
    });
  }

  stop() {
    this.#child?.kill();
  }

  /** A position in the log, to look only at what comes after it. */
  mark() {
    return this.events.length;
  }

  /**
   * The first of the example's lines at or after `from` that matches, as a
   * RegExp match. Its `next` is the position right after that line. Fails
   * early when the app shows an error, unless the test is waiting for one.
   */
  async waitFor(pattern, { from = 0, timeoutMs = 30_000, errorsFail = true } = {}) {
    const deadline = Date.now() + timeoutMs;
    let next = from;
    for (;;) {
      for (; next < this.events.length; next++) {
        const event = this.events[next];
        const match = pattern.exec(event);
        if (match) {
          match.next = next + 1;
          return match;
        }
        if (errorsFail && event.startsWith("shown-error ")) {
          throw new Error(`The app showed an error while waiting for ${pattern}\n${event}`);
        }
      }
      const left = deadline - Date.now();
      if (left <= 0) {
        const seen = this.events.slice(from).slice(-15).join("\n");
        throw new Error(`Timed out after ${timeoutMs} ms waiting for ${pattern}. The app's last lines were\n${seen}`);
      }
      await new Promise((resolve) => {
        const timer = setTimeout(resolve, Math.min(left, 1_000));
        this.#wake = () => {
          clearTimeout(timer);
          resolve();
        };
      });
    }
  }

  /** The app's states since `from`, each as an object of its fields. */
  states(from = 0) {
    return this.events
      .slice(from)
      .filter((event) => event.startsWith("state "))
      .map((event) => Object.fromEntries(event.slice(6).split(" ").map((field) => field.split("="))));
  }

  /** Waits until the app's newest state has this status. */
  async settled(status, { timeoutMs = 15_000 } = {}) {
    await poll(`the app to be ${status}`, () => this.states().at(-1)?.status === status, { timeoutMs, everyMs: 200 });
  }

  /** A crash of the app writes its package name under AndroidRuntime. */
  crashed() {
    return this.#raw.some((line) => line.includes("AndroidRuntime") && line.includes(`Process: ${APP}`));
  }

  /** Writes what was followed to `build/<name>.txt`, for the CI artifact. */
  async save(name) {
    await mkdir(OUTPUT_DIR, { recursive: true });
    await writeFile(`${OUTPUT_DIR}/${name}.txt`, this.#raw.join("\n") + "\n");
  }
}
