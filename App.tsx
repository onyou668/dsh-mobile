import { Canvas, host, mount, safeAreaInsets, signal, Storage, Text, View, WebView } from "nsh";
import type { WebViewRef } from "nsh";
import { Button, Input } from "nsh/base";
import { parseConnection, verifyRemoteConnection } from "./connection";
import type { Mode } from "./connection";

const storageKey = "dsh.connection.v1";
const dark = "#111c24";
const muted = "#455d6c";
const accent = "#075d57";
const surface = "#f3f6f6";
const engineName = (mode: Mode) => mode === "local" ? "本地引擎" : "远程引擎";

function ProgressRing(props: { percent: number }) {
  return (
    <View style={{ width: 92, height: 92, alignItems: "center", justifyContent: "center" }}>
      <Canvas style={{ position: "absolute", width: 92, height: 92 }} draw={(cx, { width, height }) => {
        const x = width / 2, y = height / 2, radius = Math.min(x, y) - 5;
        if (radius <= 0) return;
        cx.lineWidth = 5;
        cx.lineCap = "round";
        cx.strokeStyle = "#dce8e7";
        cx.beginPath();
        cx.arc(x, y, radius, 0, 2 * Math.PI);
        cx.stroke();
        if (props.percent > 0) {
          cx.strokeStyle = accent;
          cx.beginPath();
          cx.arc(x, y, radius, -Math.PI / 2, -Math.PI / 2 + 2 * Math.PI * props.percent / 100);
          cx.stroke();
        }
      }} />
      <Text style={{ fontSize: 21, fontWeight: "bold", color: dark }}>{props.percent}%</Text>
    </View>
  );
}

function Action(props: { label: string; onPress: () => void; primary?: boolean; disabled?: boolean }) {
  return (
    <Button disabled={props.disabled} onPress={props.onPress} accessibilityLabel={props.label}
      style={{ flex: 1, minHeight: 44, borderRadius: 9, paddingHorizontal: 8, alignItems: "center", justifyContent: "center",
        backgroundColor: props.primary ? accent : "#e4ecee", opacity: props.disabled ? 0.45 : 1 }}>
      <Text style={{ fontSize: 15, color: props.primary ? "#ffffff" : dark }}>{props.label}</Text>
    </Button>
  );
}

function App() {
  const embedded = host.params.embeddedEngine === true;
  const mode = signal<Mode>(embedded ? "local" : "remote");
  const remoteAddress = signal("");
  const draftMode = signal<Mode>(mode());
  const draftAddress = signal("");
  const localAddress = signal("");
  const switchStatus = signal("");
  const pageOpacity = signal(1);
  const tab = signal<"dsh" | "settings">("dsh");
  const phase = signal<"reading" | "starting" | "ready" | "unconfigured" | "failed">("reading");
  const launchUrl = signal("");
  const saving = signal(false);
  const formError = signal("");
  const webError = signal(false);
  const pageLoaded = signal(false);
  const startupPercent = signal(0);
  const initializing = () => mode() === "local" && embedded && (phase() === "reading" || phase() === "starting");
  let legacyLocalAddress = "";
  let localRunning = false;
  let web: WebViewRef | undefined;

  if (embedded) host.on("dsh.progress", (payload) => {
    if (!(mode() === "local" && phase() === "starting") && switchStatus() !== "正在启动本地引擎…") return;
    const percent = (payload as { percent?: number } | null)?.percent;
    if (typeof percent !== "number" || !Number.isInteger(percent) || percent < startupPercent() || percent > 100) return;
    startupPercent.set(percent);
  });

  async function startLocal() {
    if (!embedded) return legacyLocalAddress;
    const url = await host.call<string>("dsh.start", null, { timeout: 0 });
    localRunning = true;
    const connection = parseConnection("local", url);
    localAddress.set(connection.saved.address);
    return connection.launchUrl;
  }

  async function stopLocal() {
    await host.call("dsh.stop", null, { timeout: 10000 });
    localRunning = false;
    localAddress.set("");
  }

  async function activate(url = remoteAddress()) {
    launchUrl.set("");
    pageLoaded.set(false);
    webError.set(false);
    startupPercent.set(0);
    phase.set("starting");
    try {
      if (mode() === "local") {
        url = await startLocal();
      } else if (localRunning) {
        await stopLocal();
      }
      if (!url) {
        phase.set("unconfigured");
        return;
      }
      launchUrl.set(parseConnection(mode(), url).launchUrl);
      phase.set("ready");
    } catch {
      phase.set("failed");
    }
  }

  async function boot() {
    try {
      const value = await Storage.getItem(storageKey);
      if (value) {
        const saved = JSON.parse(value);
        if (saved.mode === "remote" || saved.mode === "local" || saved.mode === "embedded") {
          const previousRemote = saved.remoteAddress ?? (saved.mode === "remote" ? saved.address : "");
          if (previousRemote) remoteAddress.set(parseConnection("remote", previousRemote).saved.address);
          if (!embedded && saved.mode === "local" && saved.address) {
            legacyLocalAddress = parseConnection("local", saved.address).saved.address;
          }
          if (saved.mode === "remote" || embedded || legacyLocalAddress) {
            mode.set(saved.mode === "remote" ? "remote" : "local");
          }
        }
      }
    } catch {
      // A damaged or unavailable preference store still allows startup with the default engine.
    }
    await activate();
  }

  void boot();

  function openSettings() {
    if (saving() || phase() === "reading" || tab() === "settings") return;
    draftMode.set(mode());
    draftAddress.set(remoteAddress());
    formError.set("");
    tab.set("settings");
  }

  async function saveSettings() {
    if (saving() || phase() === "starting") return;
    formError.set("");
    const next = draftMode();
    const previous = mode();
    const input = next === "remote" ? draftAddress().trim() : "";
    let connection: ReturnType<typeof parseConnection> | undefined;
    try {
      if (next === "remote") {
        if (!input) throw new Error("请输入远程引擎地址。");
        connection = parseConnection("remote", input);
      }
    } catch (error) {
      formError.set((error as Error).message);
      return;
    }
    const address = connection?.saved.address ?? remoteAddress();
    saving.set(true);
    let stoppedLocal = false;
    let startedLocal = false;
    try {
      let url = launchUrl();
      if (connection) {
        switchStatus.set("正在验证远程连接…");
        try {
          await verifyRemoteConnection(address);
        } catch {
          throw new Error("远程连接验证失败，请检查地址和网络后重试。");
        }
        switchStatus.set("正在切换引擎…");
        if (localRunning) {
          try { await stopLocal(); } catch { throw new Error("本地引擎尚未停止，请重试。"); }
          stoppedLocal = true;
        }
        url = connection.launchUrl;
      } else if (previous !== next || !url) {
        startupPercent.set(0);
        switchStatus.set("正在启动本地引擎…");
        try {
          if (localRunning) await stopLocal();
          url = await startLocal();
          if (!url) throw new Error();
          startedLocal = embedded;
        } catch {
          throw new Error("本地引擎启动失败，请重试。");
        }
      }
      switchStatus.set("正在保存设置…");
      await Storage.setItem(storageKey, JSON.stringify({ mode: next, remoteAddress: address,
        ...(next === "local" && !embedded ? { address: legacyLocalAddress } : {}) }));
      mode.set(next);
      remoteAddress.set(address);
      webError.set(false);
      if (launchUrl() !== url) pageLoaded.set(false);
      launchUrl.set(url);
      phase.set("ready");
      pageOpacity.set(0);
      tab.set("dsh");
      requestAnimationFrame(() => requestAnimationFrame(() => pageOpacity.set(1)));
    } catch (error) {
      if (startedLocal && previous === "remote") {
        try { await stopLocal(); } catch { /* The next switch can retry shutdown. */ }
      } else if (stoppedLocal) {
        await activate();
      }
      formError.set(error instanceof Error && switchStatus() !== "正在保存设置…" ? error.message : "无法保存引擎设置，请重试。");
    } finally {
      switchStatus.set("");
      saving.set(false);
    }
  }

  function statusText() {
    switch (phase()) {
      case "reading": return "正在读取引擎设置…";
      case "starting": return mode() === "local" ? "正在初始化中" : "正在连接远程引擎…";
      case "unconfigured": return mode() === "remote" ? "远程引擎未配置" : "本地引擎未配置";
      case "failed": return `${engineName(mode())}启动失败，请重试。`;
      default: return "";
    }
  }

  return (
    <View style={{ flex: 1, backgroundColor: surface, paddingTop: safeAreaInsets().top, paddingBottom: safeAreaInsets().bottom }}>
      <View style={{ minHeight: 52, paddingHorizontal: 14, flexDirection: "row", gap: 10, alignItems: "center", backgroundColor: "#ffffff" }}>
        {tab() === "settings" ? (
          <Button accessibilityLabel="返回 DSH" disabled={saving()} onPress={() => tab.set("dsh")} style={{ width: 44, height: 44, alignItems: "center", justifyContent: "center" }}>
            <Text style={{ fontSize: 25, color: dark }}>‹</Text>
          </Button>
        ) : null}
        <Text style={{ fontSize: 17, fontWeight: "bold", color: dark }}>{tab() === "settings" ? "引擎设置" : "DSH"}</Text>
        {tab() === "dsh" && launchUrl() && pageLoaded() ? (
          <Button accessibilityLabel="刷新网页" onPress={() => { webError.set(false); web?.reload(); }}
            style={{ width: 44, height: 44, alignItems: "center", justifyContent: "center" }}>
            <Text style={{ fontSize: 22, color: muted }}>↻</Text>
          </Button>
        ) : null}
        <View style={{ flex: 1 }} />
        {tab() === "dsh" ? (
          <>
            {!initializing() ? <Text style={{ color: muted, fontSize: 12 }}>{engineName(mode())}</Text> : null}
            <Button accessibilityLabel="设置" onPress={openSettings} style={{ width: 44, height: 44, alignItems: "center", justifyContent: "center" }}>
              <Text style={{ fontSize: 23, color: dark }}>⚙</Text>
            </Button>
          </>
        ) : null}
      </View>
      <View style={{ flex: 1, display: tab() === "dsh" ? "flex" : "none", opacity: pageOpacity(),
        transitionProperty: "opacity", transitionDuration: pageOpacity() === 0 ? 0 : 220, transitionTimingFunction: "ease-out" }}>
        {launchUrl() ? (
          <View style={{ flex: 1 }}>
            {webError() ? (
              <View style={{ padding: 10, gap: 8 }}>
                <Text style={{ color: "#952e29" }}>页面载入失败。</Text>
                <View style={{ flexDirection: "row" }}>
                  <Action label="重试加载" onPress={() => { webError.set(false); web?.reload(); }} />
                </View>
              </View>
            ) : null}
            <Each of={[launchUrl()]} key={(url) => url}>
              {(url) => (
                <WebView testID="dsh-web" src={url()} ref={(ref) => { web = ref; }} style={{ flex: 1 }}
                  onLoadStart={() => { if (url() === launchUrl()) webError.set(false); }}
                  onLoad={() => { if (url() === launchUrl() && !webError()) pageLoaded.set(true); }}
                  onError={() => {
                    if (url() === launchUrl()) {
                      pageLoaded.set(false);
                      webError.set(true);
                    }
                  }} />
              )}
            </Each>
          </View>
        ) : initializing() ? (
          <View style={{ flex: 1, alignItems: "center", justifyContent: "center", gap: 12 }}>
            <ProgressRing percent={startupPercent()} />
            <Text style={{ color: muted }}>正在初始化中</Text>
          </View>
        ) : (
          <View style={{ flex: 1, justifyContent: "center", padding: 24, gap: 12 }}>
            <Text style={{ fontSize: 23, fontWeight: "bold", color: dark }}>{engineName(mode())}</Text>
            <Text style={{ color: muted }}>{statusText()}</Text>
            {phase() === "failed" ? <View style={{ flexDirection: "row" }}><Action label="重试" onPress={() => void activate()} /></View> : null}
          </View>
        )}
      </View>
      {tab() === "settings" ? (
        <View style={{ flex: 1, padding: 20, gap: 12 }}>
          <Text style={{ color: muted }}>默认引擎</Text>
          <View style={{ flexDirection: "row", gap: 8 }}>
            <Action label="本地引擎" primary={draftMode() === "local"} disabled={saving() || (!embedded && !legacyLocalAddress)} onPress={() => draftMode.set("local")} />
            <Action label="远程引擎" primary={draftMode() === "remote"} disabled={saving()} onPress={() => draftMode.set("remote")} />
          </View>
          {draftMode() === "local" ? (
            <View style={{ gap: 6 }}>
              <Text style={{ color: dark }}>本地引擎地址（只读）</Text>
              <Text style={{ color: muted, padding: 12, borderRadius: 9, backgroundColor: "#ffffff" }}>
                {localAddress() || legacyLocalAddress || "启动后分配回环地址"}
              </Text>
            </View>
          ) : <View style={{ gap: 6 }}>
            <Text style={{ color: dark }}>远程引擎地址</Text>
            <Input value={draftAddress()} onChange={(event) => { if (!saving()) draftAddress.set(event.value); }} onSubmit={() => void saveSettings()}
              accessibilityLabel="远程引擎地址" placeholder="https://dsh.example.com"
              style={{ minHeight: 46, paddingHorizontal: 12, borderRadius: 9, backgroundColor: "#ffffff", color: dark }} />
          </View>}
          {switchStatus() ? <Text style={{ color: muted }}>{switchStatus()}</Text> : null}
          {switchStatus() === "正在启动本地引擎…" ? <ProgressRing percent={startupPercent()} /> : null}
          {formError() ? <Text style={{ color: "#952e29" }}>{formError()}</Text> : null}
          <View style={{ flexDirection: "row" }}>
            <Action label="保存设置" primary disabled={saving() || phase() === "starting"} onPress={() => void saveSettings()} />
          </View>
        </View>
      ) : null}
    </View>
  );
}

mount(App);
