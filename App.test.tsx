import { expect, open, test } from "nsh/test";

const host = {
  params: { embeddedEngine: true },
  handlers: { "dsh.start": () => "http://127.0.0.1:8080/?token=test-only", "dsh.stop": () => null },
};

const key = "dsh.connection.v1";

test("automatically starts the local engine before displaying DSH", async () => {
  const app = await open("./App.tsx", { host });
  await app.waitFor("id:dsh-web");
  expect(app.host.calls()).toEqual([{ name: "dsh.start", data: null }]);
  expect(app.texts()).toContain("本地引擎");
  expect(app.texts()).not.toContain("远程引擎地址");
  expect(app.texts()).not.toContain("返回");
  expect(app.texts()).not.toContain("重新加载");
  expect(app.shows("label:刷新网页")).toBe(false);
  await app.press("设置");
  await app.waitFor("引擎设置");
  await app.press("返回 DSH");
  await app.waitFor("id:dsh-web");
  expect(app.host.calls()).toEqual([{ name: "dsh.start", data: null }]);
});

test("startup shows progress without implementation stage labels", async () => {
  let finish!: (url: string) => void;
  const pending = new Promise<string>((resolve) => { finish = resolve; });
  const app = await open("./App.tsx", { host: { ...host, handlers: { "dsh.start": () => pending } } });
  try {
    await app.waitFor("正在初始化中");
    expect(app.shows("label:刷新网页")).toBe(false);
    await app.host.send("dsh.progress", { stage: "downloading", percent: 42 });
    await app.waitFor("42%");
    expect(app.texts()).not.toContain("本地引擎");
    expect(app.texts()).not.toContain("正在下载并校验文件系统");
  } finally {
    finish("http://127.0.0.1:8080/");
  }
  await app.waitFor("id:dsh-web");
});

test("honors a saved remote default without starting the local engine", async () => {
  const app = await open("./App.tsx", { host, storage: { [key]: JSON.stringify({ mode: "remote", address: "https://dsh.example.com/" }) } });
  await app.waitFor("id:dsh-web");
  expect(app.texts()).toContain("远程引擎");
  expect(app.host.calls()).toEqual([]);
});

test("validates the remote address before stopping the local engine and restores saved settings", async () => {
  const app = await open("./App.tsx", { host, network: {
    "https://offline.example.com/": { status: 503 },
    "https://dsh.example.com/": { status: 401 },
  } });
  await app.waitFor("id:dsh-web");
  await app.press("设置");
  await app.waitFor("text:http://127.0.0.1:8080/");
  expect(app.texts()).not.toContain("远程引擎地址");
  await app.press("label:远程引擎");
  await app.press("保存设置");
  await app.waitFor("请输入远程引擎地址。");
  await app.type("label:远程引擎地址", "https://offline.example.com");
  await app.press("保存设置");
  await app.waitFor("远程连接验证失败，请检查地址和网络后重试。");
  expect(app.host.calls()).toEqual([{ name: "dsh.start", data: null }]);
  await app.press("返回 DSH");
  await app.press("设置");
  await app.waitFor("本地引擎地址（只读）");
  await app.press("label:远程引擎");
  await app.type("label:远程引擎地址", "https://dsh.example.com");
  await app.press("保存设置");
  await app.waitFor("id:dsh-web");
  expect(app.host.calls()).toEqual([{ name: "dsh.start", data: null }, { name: "dsh.stop", data: null }]);
  await app.press("设置");
  await app.waitFor("远程引擎地址");
  await app.press("label:本地引擎");
  await app.press("保存设置");
  await app.waitFor("id:dsh-web");
  expect(app.host.calls().map((call) => call.name)).toEqual(["dsh.start", "dsh.stop", "dsh.start"]);
});

test("allows a failed local initialization to be retried", async () => {
  let attempts = 0;
  const app = await open("./App.tsx", { host: { ...host, handlers: {
    "dsh.start": () => ++attempts === 1 ? "invalid-url" : "http://127.0.0.1:8080/",
  } } });
  await app.waitFor("本地引擎启动失败，请重试。");
  await app.press("重试");
  await app.waitFor("id:dsh-web");
  expect(attempts).toBe(2);
});
