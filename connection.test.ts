import { expect, test } from "nsh/test";
import { parseConnection } from "./connection";

test("uses a login query once without saving it", () => {
  const result = parseConnection("remote", " https://dsh.example.com/web?token=sample#entry ");
  expect(result.launchUrl).toBe("https://dsh.example.com/web?token=sample#entry");
  expect(result.saved.address).toBe("https://dsh.example.com/web");
});

test("limits local connections to loopback and remote connections to HTTPS", () => {
  expect(parseConnection("local", "http://127.0.0.1:8080").launchUrl).toBe("http://127.0.0.1:8080/");
  expect(() => parseConnection("local", "http://192.168.1.2:8080")).toThrow();
  expect(() => parseConnection("remote", "http://dsh.example.com")).toThrow();
  expect(() => parseConnection("remote", "https://user@dsh.example.com")).toThrow();
});
