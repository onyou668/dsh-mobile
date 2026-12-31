import { Canvas, host, mount, nativeComponent, safeAreaInsets, Scroll, signal, Text, View } from "nsh";
import { BackHandler } from "nsh/mobile";
import { Button, Input } from "nsh/base";

type Mode = "local" | "remote";
type Status = {
  mode: Mode; remoteAddress: string; localAddress: string; busy: boolean;
  initializing: boolean; percent: number; message: string; error: string;
  page: "none" | "loading" | "loaded" | "failed"; pageError: string;
};
type Outcome = { error: string } | null;

const Browser = nativeComponent<{ visible: boolean }>("dsh.browser", { props: ["visible"] });
const palette = {
  top: "#20163C", paper: "#F8F6FD", ink: "#23183D", muted: "#625977",
  accent: "#673CC0", soft: "#EDE5FB", white: "#FFFFFF", error: "#9F2547",
};
const engineName = (mode: Mode) => mode === "local" ? "本地引擎" : "远程引擎";

function ProgressRing(props: { percent: number }) {
  return (
    <View style={{ width: 92, height: 92, alignItems: "center", justifyContent: "center" }}>
      <Canvas style={{ position: "absolute", width: 92, height: 92 }} draw={(cx, { width, height }) => {
        const x = width / 2, y = height / 2, radius = Math.min(x, y) - 5;
        if (radius <= 0) return;
        cx.lineWidth = 5;
        cx.lineCap = "round";
        cx.strokeStyle = palette.soft;
        cx.beginPath();
        cx.arc(x, y, radius, 0, 2 * Math.PI);
        cx.stroke();
        if (props.percent > 0) {
          cx.strokeStyle = palette.accent;
          cx.beginPath();
          cx.arc(x, y, radius, -Math.PI / 2, -Math.PI / 2 + 2 * Math.PI * props.percent / 100);
          cx.stroke();
        }
      }} />
      <Text style={{ fontSize: 21, fontWeight: "bold", color: palette.ink }}>{props.percent}%</Text>
    </View>
  );
}

function Action(props: { label: string; onPress: () => void; primary?: boolean; disabled?: boolean }) {
  return (
    <Button disabled={props.disabled} onPress={props.onPress} accessibilityLabel={props.label}
      style={{ flex: 1, minHeight: 46, borderRadius: 13, paddingHorizontal: 12, alignItems: "center", justifyContent: "center",
        backgroundColor: props.primary ? palette.accent : palette.soft, opacity: props.disabled ? 0.48 : 1 }}>
      <Text style={{ fontSize: 15, fontWeight: props.primary ? "bold" : "normal", color: props.primary ? palette.white : palette.ink }}>{props.label}</Text>
    </Button>
  );
}

function HeaderAction(props: { label: string; icon: string; disabled?: boolean; onPress: () => void }) {
  return (
    <Button accessibilityLabel={props.label} onPress={props.onPress} disabled={props.disabled}
      style={{ minWidth: 44, height: 44, alignItems: "center", justifyContent: "center", opacity: props.disabled ? 0.48 : 1 }}>
      <Text style={{ fontSize: 23, color: palette.white }}>{props.icon}</Text>
    </Button>
  );
}

function App() {
  const status = signal<Status>({ mode: "local", remoteAddress: "", localAddress: "", busy: true,
    initializing: true, percent: 0, message: "", error: "", page: "none", pageError: "", ...host.params });
  const settings = signal(false);
  const draftMode = signal<Mode>(status().mode);
  const draftAddress = signal("");
  const formError = signal("");
  const callError = signal("");
  const pending = signal(false);
  const busy = () => pending() || status().busy;

  host.on("dsh.status", (payload) => status.set(payload as Status));
  BackHandler.on("press", () => {
    if (!settings()) return false;
    if (!busy()) settings.set(false);
    return true;
  });

  async function open() {
    pending.set(true);
    callError.set("");
    try {
      const result = await host.call<Outcome>("dsh.open", null, { timeout: 0 });
      callError.set(result?.error ?? "");
    } catch {
      callError.set("无法启动引擎，请重试。");
    } finally {
      pending.set(false);
    }
  }

  function openSettings() {
    if (busy()) return;
    draftMode.set(status().mode);
    draftAddress.set(status().remoteAddress);
    formError.set("");
    settings.set(true);
  }

  async function saveSettings() {
    if (busy()) return;
    pending.set(true);
    formError.set("");
    try {
      const result = await host.call<Outcome>("dsh.switch", { mode: draftMode(),
        address: draftMode() === "remote" ? draftAddress().trim() : "" }, { timeout: 0 });
      if (result?.error) formError.set(result.error);
      else settings.set(false);
    } catch {
      formError.set("无法切换引擎，请重试。");
    } finally {
      pending.set(false);
    }
  }

  async function reload() {
    callError.set("");
    try { await host.call("dsh.reload", null); }
    catch { callError.set("无法重新加载网页，请重试。"); }
  }

  void open();

  return (
    <View style={{ flex: 1, backgroundColor: palette.paper, paddingBottom: safeAreaInsets().bottom,
      paddingLeft: safeAreaInsets().left, paddingRight: safeAreaInsets().right }}>
      <View style={{ minHeight: 56, paddingTop: safeAreaInsets().top, paddingHorizontal: 12, flexDirection: "row",
        gap: 4, alignItems: "center", backgroundColor: palette.top }}>
        {settings() ? <HeaderAction label="返回 DSH" icon="‹" disabled={busy()} onPress={() => settings.set(false)} /> : null}
        <Text style={{ fontSize: 18, fontWeight: "bold", color: palette.white }}>{settings() ? "引擎设置" : "DSH"}</Text>
        <View style={{ flex: 1 }} />
        {!settings() && !status().initializing ? <Text style={{ color: "#D9C9F6", fontSize: 12 }}>{engineName(status().mode)}</Text> : null}
        {!settings() && status().page === "loaded" ? <HeaderAction label="刷新网页" icon="↻" onPress={() => void reload()} /> : null}
        {!settings() ? <HeaderAction label="设置" icon="⚙" disabled={busy()} onPress={openSettings} /> : null}
      </View>
      <View style={{ flex: 1 }}>
        <Browser testID="dsh-web" visible={!settings() && status().page === "loaded"}
          style={{ position: "absolute", top: 0, left: 0, right: 0, bottom: 0 }} />
        {settings() ? (
          <Scroll style={{ flex: 1, backgroundColor: palette.paper }}>
            <View style={{ padding: 20, gap: 14 }}>
              <Text style={{ fontSize: 14, color: palette.muted }}>默认引擎</Text>
              <View style={{ flexDirection: "row", gap: 8 }}>
                <Action label="本地引擎" primary={draftMode() === "local"} disabled={busy()} onPress={() => { draftMode.set("local"); formError.set(""); }} />
                <Action label="远程引擎" primary={draftMode() === "remote"} disabled={busy()} onPress={() => { draftMode.set("remote"); formError.set(""); }} />
              </View>
              {draftMode() === "local" ? (
                <View style={{ gap: 6 }}>
                  <Text style={{ color: palette.ink }}>本地引擎地址（只读）</Text>
                  <Text style={{ color: palette.muted, backgroundColor: palette.white, padding: 12, borderRadius: 12 }}>
                    {status().localAddress || "启动后分配回环地址"}
                  </Text>
                </View>
              ) : (
                <View style={{ gap: 6 }}>
                  <Text style={{ color: palette.ink }}>远程引擎地址</Text>
                  <Input accessibilityLabel="远程引擎地址" placeholder="https://dsh.example.com" disabled={busy()}
                    value={draftAddress()} onChange={(event) => { draftAddress.set(event.value); formError.set(""); }}
                    onSubmit={() => void saveSettings()} autoCapitalize="none" autoCorrect={false}
                    style={{ minHeight: 48, paddingHorizontal: 12, borderRadius: 12, backgroundColor: palette.white, color: palette.ink }} />
                </View>
              )}
              {status().initializing ? <ProgressRing percent={status().percent} /> : null}
              {busy() && status().message ? <Text style={{ color: palette.muted }}>{status().message}</Text> : null}
              {formError() ? <Text style={{ color: palette.error }}>{formError()}</Text> : null}
              <View style={{ flexDirection: "row" }}><Action label="保存设置" primary disabled={busy()} onPress={() => void saveSettings()} /></View>
            </View>
          </Scroll>
        ) : status().initializing ? (
          <View style={{ flex: 1, alignItems: "center", justifyContent: "center", gap: 12 }}>
            <ProgressRing percent={status().percent} />
            <Text style={{ color: palette.muted }}>正在初始化中</Text>
            {status().message ? <Text style={{ color: palette.muted }}>{status().message}</Text> : null}
          </View>
        ) : status().page !== "loaded" || callError() ? (
          <View style={{ padding: 20, gap: 12 }}>
            <Text style={{ color: status().error || status().pageError || callError() ? palette.error : palette.muted }}>
              {callError() || status().error || status().pageError || (status().page === "loading" ? "正在加载引擎网页…" : status().message)}
            </Text>
            {status().page === "failed" ? (
              <View style={{ flexDirection: "row" }}><Action label="重试加载" onPress={() => void reload()} /></View>
            ) : status().error || callError() ? (
              <View style={{ flexDirection: "row" }}><Action label="重试" onPress={() => void open()} /></View>
            ) : null}
          </View>
        ) : null}
      </View>
    </View>
  );
}

mount(App);
