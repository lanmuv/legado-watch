// 在网页自己的环境里执行脚本，把结果按 JSON 交回去（与 WebView.evaluateJavascript 的约定相同）
"use strict";
const port = browser.runtime.connectNative("page");
// 后台打开的网页不能出声
const mute = () => {
  const silence = (el) => { el.muted = true; };
  document.querySelectorAll("audio,video").forEach(silence);
  for (const type of ["loadstart", "play", "volumechange"]) {
    document.addEventListener(type, (e) => { if (!e.target.muted) silence(e.target); }, true);
  }
};
port.onMessage.addListener(({ id, js, mute: silent }) => {
  if (silent) return mute();
  const page = window.wrappedJSObject;
  const reply = (data) => port.postMessage(Object.assign({ id }, data));
  const run = (evaluate) => {
    const value = evaluate(js);
    const text = page.JSON.stringify(value);
    return text === undefined ? "null" : text;
  };
  try {
    reply({ result: run((code) => page.eval(code)) });
  } catch (e) {
    // 网页用 <meta> 禁止了 eval 时，改在扩展的环境里执行：读得到页面内容，读不到页面脚本的变量
    if (/Content Security Policy|EvalError|call to eval/.test(String(e))) {
      try {
        const value = window.eval(js);
        reply({ result: value === undefined ? "null" : JSON.stringify(value) });
      } catch (inner) {
        reply({ result: "null", error: String(inner) });
      }
    } else {
      reply({ result: "null", error: String(e) });
    }
  }
});
