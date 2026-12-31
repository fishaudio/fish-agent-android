// Stands in for the Fish API, so the tests need no key and make no call. It
// keeps every request it gets, and answers POST /v1/agent/sessions by agent ID:
//
//   forbidden    403, the way an agent that restricts origins refuses one
//   unreachable  a session whose room is this server, which is not a LiveKit
//                server, so joining fails at once
//   hanging      a session whose room accepts the connection and says nothing
//                for a while, so the call stays connecting
//   slow         no answer for a while, so the session request stays on its way
//   held         no answer until the test calls release(), then a session in
//                the hanging room
import { createServer } from "node:http";
import { createServer as createTcpServer } from "node:net";
import { HOST_FROM_DEVICE } from "./device.mjs";

/** How long the hanging room and the slow answer hold a connection before dropping it. */
const HANG_MS = 15_000;

export async function startFakeBackend() {
  const requests = [];
  const held = new Set();
  const awaitingRelease = [];
  let closing = false;
  const release = () => awaitingRelease.splice(0).forEach((answer) => answer());
  let roomConnections = 0;
  const hanging = createTcpServer((socket) => {
    roomConnections++;
    held.add(socket);
    socket.on("error", () => {});
    socket.on("close", () => held.delete(socket));
    setTimeout(() => socket.destroy(), HANG_MS).unref();
  });
  await new Promise((resolve) => hanging.listen(0, "127.0.0.1", resolve));
  const server = createServer(async (req, res) => {
    let body = "";
    for await (const chunk of req) body += chunk;
    requests.push({ method: req.method, url: req.url, headers: req.headers, body });
    const json = (status, value) => {
      res.writeHead(status, { "Content-Type": "application/json" });
      res.end(JSON.stringify(value));
    };
    if (req.method !== "POST" || req.url !== "/v1/agent/sessions") return json(404, { message: "Not found" });
    let agentId;
    try {
      agentId = JSON.parse(body).agent_id;
    } catch {
      return json(400, { message: "Not JSON" });
    }
    if (agentId === "forbidden") return json(403, { message: "Origin is not allowed for this agent" });
    if (agentId === "slow") {
      setTimeout(() => res.destroy(), HANG_MS).unref();
      return;
    }
    if (agentId === "held") {
      await new Promise((resolve) => awaitingRelease.push(resolve));
      // Let go because the server is closing: there is nothing left to answer with.
      if (closing) return res.destroy();
    }
    const room = agentId === "hanging" || agentId === "held" ? hanging : server;
    json(200, {
      transport: "livekit",
      session_id: "device-test",
      livekit_url: `ws://${HOST_FROM_DEVICE}:${room.address().port}`,
      token: "not-a-token",
    });
  });
  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  return {
    requests,
    /** How many times a device has started to join the hanging room. */
    roomConnections: () => roomConnections,
    /** Answers the requests for the agent `held`. */
    release,
    /** The server as the device reaches it. */
    url: `http://${HOST_FROM_DEVICE}:${server.address().port}`,
    close: async () => {
      closing = true;
      release();
      server.closeAllConnections();
      for (const socket of held) socket.destroy();
      await Promise.all([server, hanging].map((it) => new Promise((resolve) => it.close(resolve))));
    },
  };
}
