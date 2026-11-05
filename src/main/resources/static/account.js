"use strict";
const button = document.getElementById("delete"), message = document.getElementById("status");
let loggedIn = false;
const confirmation = document.getElementById("confirm-delete");
confirmation.addEventListener("change", () => { button.disabled = !loggedIn || !confirmation.checked; });
fetch("/api/me").then(async r => { loggedIn = r.ok; document.getElementById("me").textContent = r.ok ? `${(await r.json()).email}로 로그인했습니다.` : "로그인이 필요합니다."; button.disabled = !loggedIn || !confirmation.checked; }).catch(() => { message.textContent = "로그인 상태를 확인하지 못했어요. 페이지를 새로고침해 주세요."; message.dataset.tone = "error"; });
button.addEventListener("click", async () => {
  if (!loggedIn || !document.getElementById("confirm-delete").checked) { message.textContent = "삭제 확인을 선택하세요."; return; }
  if (!window.confirm("계정과 학습 이력을 삭제할까요? 되돌릴 수 없습니다.")) return;
  button.disabled = true;
  confirmation.disabled = true;
  button.setAttribute("aria-busy", "true");
  try {
    const tokenResponse = await fetch("/api/auth/csrf"); if (!tokenResponse.ok) throw new Error("잠시 후 다시 시도하세요.");
    const csrf = await tokenResponse.json();
    const r = await fetch("/api/me", { method: "DELETE", headers: { [csrf.headerName]: csrf.token, "Content-Type": "application/json" }, body: JSON.stringify({ confirmation: "DELETE" }) });
    if (r.status === 204) { message.dataset.tone = "success"; loggedIn = false; message.textContent = "탈퇴 및 개인정보 삭제가 완료됐습니다."; document.getElementById("me").textContent = "로그아웃됐습니다."; }
    else if (r.status === 409) throw new Error("메일 처리 중입니다. 최대 5분 후 다시 요청해 주세요.");
    else throw new Error("삭제하지 못했습니다. 로그인 상태를 확인하거나 문의해 주세요.");
  } catch (e) { message.textContent = e.message; message.dataset.tone = "error"; }
  finally { button.disabled = !loggedIn || !confirmation.checked; confirmation.disabled = !loggedIn; button.removeAttribute("aria-busy"); }
});
