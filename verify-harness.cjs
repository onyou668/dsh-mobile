const { spawn } = require("node:child_process");
const { existsSync, mkdtempSync, rmSync } = require("node:fs");
const { tmpdir } = require("node:os");
const { join, resolve } = require("node:path");
const { once } = require("node:events");
if (process.argv.length !== 3) {
  console.error("Usage: node verify-harness.cjs <DSH CLI lib/bin.js>");
  process.exit(2);
}
const home = mkdtempSync(join(tmpdir(), "nsh-dsh-smoke-"));
const entry = resolve(process.argv[2]);
const processHandle = spawn(process.execPath, [entry, "--profile", "web", "--no-open", "--host", "127.0.0.1", "--port", "0"], { cwd: home, env: { ...process.env, DSH_HOME: join(home, "profile") } });
const closed = once(processHandle, "close");
let output = "";
processHandle.stdout.on("data", (data) => { output += String(data); });
processHandle.stderr.on("data", (data) => { output += String(data); });
async function verify() {
  try {
    if (!existsSync(entry)) throw new Error("DSH CLI entry does not exist");
    let login;
    for (let n = 0; n < 120; n++) {
      login = output.split(/[ \n\r\t]+/).find((part) => part.startsWith("http://127.0.0.1:") && part.includes("token="));
      if (login || processHandle.exitCode !== null) break;
      await new Promise((resolve) => setTimeout(resolve, 250));
    }
    if (!login) {
      throw new Error("Harness did not report a startup login URL");
    }
    const root = new URL(login).origin;
    const signal = AbortSignal.timeout(10000);
    const anonymous = await fetch(root, { signal });
    const auth = await fetch(login, { redirect: "manual", signal });
    const cookies = auth.headers.getSetCookie().map((entry) => entry.split(";", 1)[0]).join("; ");
    const web = await fetch(root, { headers: { cookie: cookies }, signal });
    const html = await web.text();
    console.log(`Unauthenticated ${anonymous.status}; login ${auth.status}; signed-in ${web.status}; HTML ${/<title[> ]/i.test(html)}`);
    if (anonymous.status !== 401 || auth.status !== 303 || web.status !== 200 || !/<title[> ]/i.test(html)) process.exitCode = 1;
  } finally {
    if (processHandle.exitCode === null) processHandle.kill();
    await closed;
    rmSync(home, { force: true, recursive: true });
  }
}
verify().catch((error) => { console.error(error.message); process.exitCode = 1; });
