import { Canvas, host, mount, safeAreaInsets, signal, Storage, Text, View, WebView } from "nsh";
import type { WebViewRef } from "nsh";
import { Button, Input } from "nsh/base";
import { parseConnection } from "./connection";
import type { Mode } from "./connection";

const storageKey = "dsh.connection.v1";
const dark = "#111c24";
const muted = "#455d6c";
const accent = "#075d57";
const surface = "#f3f6f6";
const engineName = (mode: Mode) => mode === "local" ? "本地引擎" : "远程引擎";
const stageLabels = {
  checking: "正在检查运行时",
  downloading: "正在下载并校验文件系统",
  extracting: "正在初始化文件系统",
  starting: "正在启动本地引擎",
  ready: "本地引擎已就绪",
};
type StartupStage = keyof typeof stageLabels;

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
  const tab = signal<"dsh" | "settings">("dsh");
  const phase = signal<"reading" | "starting" | "ready" | "unconfigured" | "failed">("reading");
  const launchUrl = signal("");
  const saving = signal(false);
  const formError = signal("");
  const webError = signal(false);
  const startup = signal<{ stage: StartupStage; percent: number }>({ stage: "checking", percent: 0 });
  let legacyLocalAddress = "";
  let localRunning = false;
  let web: WebViewRef | undefined;

  if (embedded) host.on("dsh.progress", (payload) => {
    if (mode() !== "local" || phase() !== "starting") return;
    const update = payload as { stage: StartupStage; percent: number };
    if (!update || !Object.hasOwn(stageLabels, update.stage) || !Number.isInteger(update.percent) ||
      update.percent < startup().percent || update.percent > 100) return;
    startup.set(update);
  });

  async function activate(url = remoteAddress()) {
    launchUrl.set("");
    webError.set(false);
    startup.set({ stage: "checking", percent: 0 });
    phase.set("starting");
    try {
      if (mode() === "local") {
        if (embedded) {
          url = await host.call<string>("dsh.start", null, { timeout: 0 });
          localRunning = true;
        } else {
          url = legacyLocalAddress;
        }
      } else if (localRunning) {
        await host.call("dsh.stop");
        localRunning = false;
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
    const input = draftAddress().trim();
    let connection: ReturnType<typeof parseConnection> | undefined;
    try {
      if (input) connection = parseConnection("remote", input);
    } catch (error) {
      formError.set((error as Error).message);
      return;
    }
    const address = connection?.saved.address ?? "";
    const reload = mode() !== next || (next === "remote" && connection?.launchUrl !== (remoteAddress() || undefined));
    saving.set(true);
    try {
      await Storage.setItem(storageKey, JSON.stringify({ mode: next, remoteAddress: address,
        ...(next === "local" && !embedded ? { address: legacyLocalAddress } : {}) }));
      mode.set(next);
      remoteAddress.set(address);
      tab.set("dsh");
      if (reload) await activate(connection?.launchUrl ?? "");
    } catch {
      formError.set("无法保存引擎设置，请重试。");
    } finally {
      saving.set(false);
    }
  }

  function statusText() {
    switch (phase()) {
      case "reading": return "正在读取引擎设置…";
      case "starting": return mode() === "local" ? stageLabels[startup().stage] : "正在连接远程引擎…";
      case "unconfigured": return mode() === "remote" ? "远程引擎未配置" : "本地引擎未配置";
      case "failed": return `${engineName(mode())}启动失败，请重试。`;
      default: return "";
    }
  }

  return (
    <View style={{ flex: 1, backgroundColor: surface, paddingTop: safeAreaInsets().top, paddingBottom: safeAreaInsets().bottom }}>
      <View style={{ minHeight: 52, paddingHorizontal: 14, flexDirection: "row", gap: 10, alignItems: "center", backgroundColor: "#ffffff" }}>
        {tab() === "settings" ? (
          <Button accessibilityLabel="返回 DSH" onPress={() => tab.set("dsh")} style={{ width: 44, height: 44, alignItems: "center", justifyContent: "center" }}>
            <Text style={{ fontSize: 25, color: dark }}>‹</Text>
          </Button>
        ) : null}
        <Text style={{ fontSize: 17, fontWeight: "bold", color: dark }}>{tab() === "settings" ? "引擎设置" : "DSH"}</Text>
        {tab() === "dsh" && launchUrl() ? (
          <Button accessibilityLabel="刷新网页" onPress={() => { webError.set(false); web?.reload(); }}
            style={{ width: 44, height: 44, alignItems: "center", justifyContent: "center" }}>
            <Text style={{ fontSize: 22, color: muted }}>↻</Text>
          </Button>
        ) : null}
        <View style={{ flex: 1 }} />
        {tab() === "dsh" ? (
          <>
            <Text style={{ color: muted, fontSize: 12 }}>{engineName(mode())}</Text>
            <Button accessibilityLabel="设置" onPress={openSettings} style={{ width: 44, height: 44, alignItems: "center", justifyContent: "center" }}>
              <Text style={{ fontSize: 23, color: dark }}>⚙</Text>
            </Button>
          </>
        ) : null}
      </View>
      <View style={{ flex: 1, display: tab() === "dsh" ? "flex" : "none" }}>
        {launchUrl() ? (
          <View style={{ flex: 1 }}>
            {webError() ? <Text style={{ color: "#952e29", padding: 10 }}>页面载入失败，请点击标题旁的刷新图标。</Text> : null}
            <Each of={[launchUrl()]} key={(url) => url}>
              {(url) => (
                <WebView src={url()} ref={(ref) => { web = ref; }} style={{ flex: 1 }}
                  onLoadStart={() => { if (url() === launchUrl()) webError.set(false); }}
                  onError={() => { if (url() === launchUrl()) webError.set(true); }} />
              )}
            </Each>
          </View>
        ) : (
          <View style={{ flex: 1, justifyContent: "center", padding: 24, gap: 12 }}>
            <Text style={{ fontSize: 23, fontWeight: "bold", color: dark }}>{engineName(mode())}</Text>
            {phase() === "starting" && mode() === "local" && embedded ? <ProgressRing percent={startup().percent} /> : null}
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
          <View style={{ gap: 6 }}>
            <Text style={{ color: dark }}>远程引擎地址</Text>
            <Input value={draftAddress()} onChange={(event) => draftAddress.set(event.value)} onSubmit={() => void saveSettings()}
              accessibilityLabel="远程引擎地址" placeholder="https://dsh.example.com"
              style={{ minHeight: 46, paddingHorizontal: 12, borderRadius: 9, backgroundColor: "#ffffff", color: dark }} />
          </View>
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
