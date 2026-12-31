import { expect, open, test } from "nsh/test";

const boot = { mode: "local", remoteAddress: "", localAddress: "", busy: true,
  initializing: true, percent: 0, message: "", error: "", page: "none", pageError: "" };
const ready = { ...boot, localAddress: "http://127.0.0.1:8080/", busy: false,
  initializing: false, page: "loaded" };

test("shows startup progress and exposes refresh after the first page is ready", async () => {
  const app = await open("./App.tsx", { host: { params: boot, handlers: {
    "dsh.open": () => null, "dsh.reload": () => null,
  } } });
  await app.waitFor("正在初始化中");
  expect(app.shows("label:刷新网页")).toBe(false);
  await app.host.send("dsh.status", { ...boot, percent: 42, message: "正在下载运行时…" });
  await app.waitFor("42%");
  await app.host.send("dsh.status", ready);
  await app.waitFor("label:刷新网页");
  await app.press("label:刷新网页");
  expect(app.host.calls().map(({ name }) => name)).toEqual(["dsh.open", "dsh.reload"]);
});

test("keeps settings open when the staged target fails and returns to the previous page", async () => {
  const app = await open("./App.tsx", { host: { params: ready, handlers: {
    "dsh.open": () => null,
    "dsh.switch": () => ({ error: "引擎需要登录或权限不足。" }),
  } } });
  await app.press("label:设置");
  await app.waitFor("本地引擎地址（只读）");
  await app.press("label:远程引擎");
  await app.type("label:远程引擎地址", "https://dsh.example.com/?token=test-only");
  await app.press("label:保存设置");
  await app.waitFor("引擎需要登录或权限不足。");
  expect(app.host.calls().at(-1)).toEqual({ name: "dsh.switch", data: {
    mode: "remote", address: "https://dsh.example.com/?token=test-only",
  } });
  await app.press("label:返回 DSH");
  await app.waitFor("label:刷新网页");
  expect(app.texts()).toContain("本地引擎");
});

test("retries a failed page and shows the remote engine after a successful switch", async () => {
  const app = await open("./App.tsx", { host: { params: { ...ready, page: "failed", pageError: "网页加载失败" }, handlers: {
    "dsh.open": () => null, "dsh.reload": () => null, "dsh.switch": () => null,
  } } });
  await app.waitFor("网页加载失败");
  await app.press("label:重试加载");
  expect(app.host.calls().at(-1)?.name).toBe("dsh.reload");
  await app.host.send("dsh.status", ready);
  await app.press("label:设置");
  await app.press("label:远程引擎");
  await app.type("label:远程引擎地址", "https://dsh.example.com/");
  await app.press("label:保存设置");
  await app.host.send("dsh.status", { ...ready, mode: "remote", remoteAddress: "https://dsh.example.com/" });
  await app.waitFor("label:刷新网页");
  expect(app.texts()).toContain("远程引擎");
});
