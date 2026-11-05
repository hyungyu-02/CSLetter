"use strict";
const token = new URLSearchParams(location.hash.slice(1)).get("token");
if (location.hash) history.replaceState(null, "", location.pathname);
const button = document.getElementById("pause");
const statusText = document.getElementById("status");
if (!token) { statusText.dataset.tone = "error"; button.disabled = true; statusText.textContent = "메일의 구독 정지 링크를 사용하거나 로그인하세요."; }
button.addEventListener("click", async () => {
  button.disabled = true;
  button.setAttribute("aria-busy", "true");
  try {
    const response = await fetch("/api/auth/csrf", { credentials: "same-origin" });
    if (!response.ok) throw new Error();
    const csrf = await response.json();
    const paused = await fetch("/api/email/unsubscribe", { method: "POST", credentials: "same-origin", headers: { [csrf.headerName]: csrf.token, "Content-Type": "application/json" }, body: JSON.stringify({ token }) });
    if (!paused.ok) throw new Error();
    statusText.dataset.tone = "success";
    statusText.textContent = "구독을 일시정지했습니다. 재개하려면 로그인하여 구독을 관리하세요.";
  } catch (error) { statusText.dataset.tone = "error"; statusText.textContent = "정지하지 못했습니다. 링크가 만료됐거나 사용할 수 없습니다. 로그인하여 구독을 관리하세요."; button.disabled = false; }
  finally { button.removeAttribute("aria-busy"); }
});
