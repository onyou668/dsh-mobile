/* Run with Node 22+ against the npm-installed DSH 0.4.0-rc.1 CLI:
 *   node verify-model-session.cjs <DSH CLI lib/bin.js>
 * Checks prompt admission, two distinct live deltas before provider finish,
 * and a completed turn with the same reply on a separate history read.
 */
const assert = require("node:assert/strict");
const { spawn } = require("node:child_process");
const { randomUUID } = require("node:crypto");
const { once } = require("node:events");
const { mkdirSync, mkdtempSync, realpathSync, rmSync, writeFileSync } = require("node:fs");
const { createServer } = require("node:http");
const { createRequire } = require("node:module");
const { tmpdir } = require("node:os");
const { join, resolve } = require("node:path");
const { setTimeout: delay } = require("node:timers/promises");

const provider = "nsh-smoke";
const model = "nsh-smoke-model";
const prompt = "Reply with exactly: Harness session smoke passed.";
const parts = ["Harness session ", "smoke passed."];
const reply = parts.join("");
const payload = (request) => ({ args: { request } });

async function verify(entry) {
  // Reuse the WebSocket client included with DSH, so the smoke needs no npm install.
  const WebSocket = createRequire(entry)("ws");
  const temp = mkdtempSync(join(tmpdir(), "nsh-dsh-session-"));
  const profile = join(temp, "profile");
  const workspace = join(temp, "workspace");
  const signal = AbortSignal.timeout(45_000);
  let child, childClosed, socket;
  let logs = "";
  let stage = "launching the local provider";
  let requests = 0;
  let providerFinished = false;
  let releaseNext;
  let fail;
  const failure = new Promise((_, reject) => { fail = reject; });
  // Register a handler immediately because a background source can fail during setup.
  void failure.catch(() => {});
  const timed = (operation) => Promise.race([operation, failure]);
  const onTimeout = () => fail(new Error("45-second smoke deadline elapsed"));
  signal.addEventListener("abort", onTimeout, { once: true });

  async function serve(request, response) {
    assert.equal(request.method, "POST");
    assert.equal(request.url, "/v1/chat/completions");
    assert.equal(request.headers.authorization, "Bearer local-smoke-placeholder");
    assert.equal(++requests, 1, "exactly one model request");
    const body = [];
    for await (const chunk of request) body.push(chunk);
    const submitted = JSON.parse(Buffer.concat(body).toString("utf8"));
    assert.equal(submitted.model, model);
    assert.equal(submitted.stream, true);
    assert.ok(submitted.messages.some((message) => message.role === "user" &&
      JSON.stringify(message.content).includes(prompt)), "fixture received the submitted prompt");

    response.writeHead(200, { "content-type": "text/event-stream", "cache-control": "no-cache" });
    const chunk = (delta, finishReason = null) => {
      response.write(`data: ${JSON.stringify({
        id: "chatcmpl-nsh-smoke", object: "chat.completion.chunk", created: 1, model,
        choices: [{ index: 0, delta, finish_reason: finishReason }],
      })}\n\n`);
    };
    chunk({ role: "assistant" });
    // Let the Harness WebSocket receipt of each chunk release the next provider frame.
    // This proves both chunks were forwarded while the provider response was still open.
    for (const text of parts) {
      await timed(new Promise((resolve) => { releaseNext = resolve; chunk({ content: text }); }));
    }
    providerFinished = true;
    chunk({}, "stop");
    response.end("data: [DONE]\n\n");
  }

  const fixture = createServer((request, response) => {
    void serve(request, response).catch((error) => {
      fail(error);
      response.destroy();
    });
  });
  try {
    fixture.listen(0, "127.0.0.1");
    await timed(once(fixture, "listening"));
    mkdirSync(profile);
    mkdirSync(workspace);
    writeFileSync(join(profile, "cordis.patch.yml"), JSON.stringify([{
      // The default web profile can make a parallel auxiliary request to generate a title.
      id: "session-title-llm", disabled: true,
    }, {
      id: "llm-pi-ai", config: { providers: { [provider]: {
        api: "openai-completions",
        apiKeyEnv: "NSH_SMOKE_API_KEY",
        baseURL: `http://127.0.0.1:${fixture.address().port}/v1`,
        models: [{ id: model }],
      } } },
    }]));
    // Preserve only OS essentials. Keep provider credentials and proxy settings out of the child.
    const env = Object.fromEntries(Object.entries(process.env).filter(([key]) =>
      /^(path|pathext|systemroot|windir|comspec)$/i.test(key)));
    Object.assign(env, {
      DSH_HOME: profile, DSH_TELEMETRY_DISABLED: "1",
      HOME: temp, USERPROFILE: temp, APPDATA: temp, LOCALAPPDATA: temp,
      TMP: temp, TEMP: temp, TMPDIR: temp, NSH_SMOKE_API_KEY: "local-smoke-placeholder",
    });
    stage = "starting Harness and signing in";
    child = spawn(process.execPath, [entry, "--profile", "web", "--no-open", "--host", "127.0.0.1", "--port", "0"],
      { cwd: workspace, env });
    childClosed = new Promise((resolve) => child.once("close", resolve));
    child.once("error", fail);
    child.once("exit", (code) => fail(new Error(`Harness exited with code ${code}`)));
    for (const stream of [child.stdout, child.stderr]) {
      stream.on("data", (data) => { logs = (logs + data).slice(-16_384); });
    }
    let login;
    while (!login) {
      login = logs.match(/http:\/\/127[.]0[.]0[.]1:\d+\/[^\s\x1b]*[?&]token=[^\s\x1b]+(?=\s|\x1b)/)?.[0];
      if (!login) await timed(delay(50, undefined, { signal }));
    }
    const root = new URL(login).origin;
    const auth = await timed(fetch(login, { redirect: "manual", signal }));
    assert.equal(auth.status, 303);
    const cookie = auth.headers.getSetCookie().map((value) => value.split(";", 1)[0]).join("; ");
    assert.ok(cookie);
    await auth.body?.cancel();
    const headers = { cookie, origin: root, "content-type": "application/json" };
    async function rpc(method, request) {
      const rpcId = randomUUID();
      const response = await fetch(`${root}/api/${method}`, {
        method: "POST", headers, redirect: "error", signal,
        body: JSON.stringify({ type: "client-request", method, rpcId, payload: payload(request) }),
      });
      assert.equal(response.status, 200, `${method} HTTP status`);
      const frame = await response.json();
      assert.equal(frame.type, "server-response");
      assert.equal(frame.rpcId, rpcId);
      assert.equal(frame.result.ok, true, `${method}: ${JSON.stringify(frame.result.error)}`);
      return frame.result.value;
    }

    stage = "creating a session and selecting the fixture model";
    const { sessionId } = await timed(rpc("session/create", { cwd: workspace }));
    assert.ok(sessionId);
    const { selected } = await timed(rpc("session/selectModel", { sessionId, provider, model }));
    assert.equal(selected.provider, provider);
    assert.equal(selected.model, model);

    stage = "opening the session journal WebSocket";
    const address = { kind: "session", sessionId };
    const streamId = randomUUID();
    socket = new WebSocket(`${root.replace(/^http/, "ws")}/api/remote.mux`, { headers });
    socket.on("error", fail);
    socket.on("close", (code) => fail(new Error(`Journal WebSocket closed (${code})`)));
    await timed(once(socket, "open"));
    let opened, completed;
    const opening = new Promise((resolve) => { opened = resolve; });
    const turn = new Promise((resolve) => { completed = resolve; });
    const deltas = [];
    socket.on("message", (data) => {
      try {
        const packet = JSON.parse(data.toString());
        assert.equal(packet.streamId, streamId);
        assert.equal(packet.type, "item", JSON.stringify(packet));
        const item = packet.value;
        if (item.type === "snapshot") {
          assert.equal(item.header.id, sessionId);
          assert.ok(item.assistantStream);
          opened();
        } else if (item.type === "assistant-stream" && item.frame.type === "chunk" &&
          item.frame.chunk.type === "text-delta") {
          assert.equal(providerFinished, false);
          assert.equal(item.frame.chunk.text, parts[deltas.length]);
          deltas.push(item.frame.chunk.text);
          assert.equal(typeof releaseNext, "function");
          const release = releaseNext;
          releaseNext = undefined;
          release();
        } else if (item.type === "event" && item.event.type === "turn/end") {
          assert.equal(item.event.data.reason.kind, "completed", JSON.stringify(item.event.data.reason));
          completed(item.event);
        }
      } catch (error) { fail(error); }
    });
    socket.send(JSON.stringify({ type: "open", streamId, endpoint: "session/follow",
      payload: payload({ address, activate: true, assistantStream: true }) }));
    await timed(opening);

    stage = "submitting the prompt and following the live turn";
    const receipt = await timed(rpc("session/prompt", {
      sessionId, requestId: randomUUID(), mode: "queue",
      clientTimeZone: "UTC", content: [{ type: "text", text: prompt }],
    }));
    assert.equal(receipt.accepted, true);
    const end = await timed(turn);
    assert.equal(requests, 1);
    assert.equal(providerFinished, true);
    assert.deepEqual(deltas, parts);

    stage = "reading committed session history";
    const { records } = await timed(rpc("session/events", { address, throughSeq: end.seq, maxMessages: 10 }));
    const events = records.map(({ event }) => event);
    const answer = events.find((event) => event.type === "assistant/message" && event.data.turn === end.data.turn);
    assert.ok(answer, "committed assistant message is in the journal");
    assert.equal(answer.data.message.content.filter(({ type }) => type === "text")
      .map(({ text }) => text).join(""), reply);
    assert.ok(events.some((event) => event.type === "turn/end" && event.seq === end.seq &&
      event.data.reason.kind === "completed"), "completed turn is in the journal");

    console.log(`PASS session ${sessionId}: prompt accepted, ${deltas.length} live deltas, ` +
      `turn ${end.data.turn} completed, committed reply ${JSON.stringify(reply)}, ${requests} local provider request`);
  } catch (error) {
    const diagnostic = logs.replace(/([?&]token=)[^\s\x1b]+/g, "$1[redacted]").slice(-2500);
    throw new Error(`${stage}: ${error.message}${diagnostic ? `\nHarness output:\n${diagnostic}` : ""}`, { cause: error });
  } finally {
    signal.removeEventListener("abort", onTimeout);
    fail(new Error("smoke finished"));
    socket?.terminate();
    if (child) {
      child.kill("SIGKILL");
      await childClosed;
    }
    if (fixture.listening) {
      const closed = new Promise((resolve) => fixture.close(resolve));
      fixture.closeAllConnections();
      await closed;
    }
    rmSync(temp, { recursive: true, force: true, maxRetries: 3 });
  }
}

if (process.argv.length !== 3) {
  console.error("Usage: node verify-model-session.cjs <DSH CLI lib/bin.js>");
  process.exitCode = 2;
} else {
  Promise.resolve().then(() => verify(realpathSync(resolve(process.argv[2])))).catch((error) => {
    console.error(error.message);
    process.exitCode = 1;
  });
}
