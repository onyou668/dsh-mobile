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
