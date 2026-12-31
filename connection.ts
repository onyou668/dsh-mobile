export type Mode = "remote" | "local";

export type Connection = { mode: Mode; address: string };

export function parseConnection(mode: Mode, address: string) {
  let endpoint: URL;
  try {
    endpoint = new URL(address.trim());
  } catch {
    throw new Error("请输入完整的 Web 地址，包括协议和端口（如有）。");
  }
  if (endpoint.username || endpoint.password) {
    throw new Error("请在网页内登录，地址中不能包含用户名或密码。");
  }
  if (mode === "local") {
    const loopback = ["127.0.0.1", "localhost", "[::1]"].includes(endpoint.hostname);
    if (!loopback || !["http:", "https:"].includes(endpoint.protocol)) {
      throw new Error("本机模式需要手机自己的回环地址，例如 http://127.0.0.1:8080。");
    }
  } else if (endpoint.protocol !== "https:") {
    throw new Error("远程模式需要 HTTPS 地址。");
  }
  const launchUrl = endpoint.href;
  endpoint.search = "";
  endpoint.hash = "";
  return { launchUrl, saved: { mode, address: endpoint.href } satisfies Connection };
}

export async function verifyRemoteConnection(address: string) {
  // Probe the saved URL so the WebView alone uses the one-time login link.
  const origin = new URL(address).origin;
  const signal = AbortSignal.timeout(8000);
  let url = address;
  for (let hop = 0; hop < 4; hop++) {
    const response = await fetch(url, { signal, redirect: "manual" });
    const location = response.headers.get("location");
    await response.body?.cancel();
    if (response.ok || response.status === 401) return;
    if (response.status < 300 || response.status >= 400 || !location) break;
    const next = new URL(location, url);
    if (next.origin !== origin || next.username || next.password) break;
    url = next.href;
  }
  throw new Error("远程地址未返回可用响应");
}
