"use strict";
let busy = false;
async function request(path, method = "POST") {
  if (busy) return;
  busy = true;
  document.querySelectorAll("button,input").forEach(element => element.disabled = true);
  try {
    const headers = {};
    if (method !== "GET") {
      const response = await fetch("/api/auth/csrf", { credentials: "same-origin" });
      if (!response.ok) throw new Error("CSRF 토큰을 받을 수 없습니다.");
      const csrf = await response.json(); headers[csrf.headerName] = csrf.token;
    }
    const response = await fetch(path, { method, headers, credentials: "same-origin" });
    const result = await response.json();
    if (!response.ok) throw new Error(result.code ?? "요청에 실패했습니다.");
    document.getElementById("status").textContent = "요청 결과를 확인하세요. SENT는 메일 서버 접수 성공입니다.";
    document.getElementById("result").textContent = JSON.stringify(result, null, 2);
  } catch (error) { document.getElementById("status").textContent = error.message; }
  finally { busy = false; document.querySelectorAll("button,input").forEach(element => element.disabled = false); }
}
document.getElementById("fixture").addEventListener("click", () => request("/api/dev/email/fixture"));
document.getElementById("send").addEventListener("click", () => request("/api/dev/email/send-next"));
document.getElementById("refresh").addEventListener("click", () => request("/api/dev/email/deliveries", "GET"));
document.getElementById("retry-form").addEventListener("submit", event => { event.preventDefault(); request("/api/dev/email/deliveries/" + encodeURIComponent(document.getElementById("delivery-id").value.trim()) + "/retry"); });
