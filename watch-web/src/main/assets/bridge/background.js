"use strict";
const app = browser.runtime.connectNative("background");
let sniff = false;
// 下一次打开 url 时用这份网页代替服务器返回的内容，这样网页的来源、相对地址和 Cookie 都是对的
let replacement = null;
let replaced = null;

const all = { urls: ["<all_urls>"] };
const bare = (url) => url.split("#")[0];

browser.webRequest.onBeforeRequest.addListener((d) => {
  if (sniff) app.postMessage({ type: "request", url: d.url });
  if (d.type !== "main_frame" || !replacement || bare(d.url) !== bare(replacement.url)) return;
  const html = replacement.html;
  replacement = null;
  replaced = d.requestId;
  const filter = browser.webRequest.filterResponseData(d.requestId);
  filter.onstart = () => {
    filter.write(new TextEncoder().encode(html));
    filter.close();
  };
  filter.onerror = () => app.postMessage({ type: "replaceFailed" });
}, all, ["blocking"]);

browser.webRequest.onHeadersReceived.addListener((d) => {
  // 去掉内容安全策略，否则很多网站里执行不了书源的脚本
  let headers = d.responseHeaders.filter((h) => !/^content-security-policy/i.test(h.name));
  if (d.requestId === replaced) {
    // 换上去的网页是 UTF-8，不能沿用原来声明的编码，也不能被当成下载
    headers = headers.filter((h) => !/^content-(type|disposition)$/i.test(h.name));
    headers.push({ name: "Content-Type", value: "text/html; charset=utf-8" });
  }
  return { responseHeaders: headers };
}, { urls: ["<all_urls>"], types: ["main_frame"] }, ["blocking", "responseHeaders"]);

app.onMessage.addListener(async (m) => {
  let result = null;
  try {
    if (m.type === "prepare") {
      sniff = !!m.sniff;
      replacement = m.html == null ? null : { url: m.url, html: m.html };
      for (const part of (m.cookies || "").split(";")) {
        const at = part.indexOf("=");
        if (at <= 0) continue;
        await browser.cookies.set({
          url: m.url, name: part.slice(0, at).trim(), value: part.slice(at + 1).trim(), path: "/",
          domain: m.domain || undefined,
        }).catch(() => {});
      }
    } else if (m.type === "cookies") {
      const list = await browser.cookies.getAll({ url: m.url });
      result = list.map((c) => `${c.name}=${c.value}`).join("; ");
    }
  } catch (e) {
    console.error(String(e));
  }
  app.postMessage({ type: "reply", id: m.id, result });
});
