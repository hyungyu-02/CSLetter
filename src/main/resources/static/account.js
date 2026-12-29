"use strict";
const button = document.getElementById("delete"), message = document.getElementById("status");
let loggedIn = false;
let busy = false;
const confirmation = document.getElementById("confirm-delete");
confirmation.addEventListener("change", () => { button.disabled = busy || !loggedIn || !confirmation.checked; });
fetch("/api/me").then(async r => {
  if (!r.ok && r.status !== 401) throw new Error();
  const me = r.ok ? await r.json() : null;
  loggedIn = !!me;
  document.getElementById("me").textContent = me ? `${me.email}로 로그인했습니다.` : "로그인이 필요합니다.";
  button.disabled = !loggedIn || !confirmation.checked;
}).catch(() => { message.textContent = "로그인 상태를 확인하지 못했어요. 페이지를 새로고침해 주세요."; message.dataset.tone = "error"; });
// 탈퇴가 끝나면 탈퇴 전 안내를 모두 치우고 결과만 남깁니다.
function finished() {
  loggedIn = false;
  showSession(null);
  for (const id of ["login", "deletion-info", "me"]) document.getElementById(id).hidden = true;
  document.getElementById("account-title").textContent = "탈퇴가 완료됐어요.";
  document.getElementById("home").hidden = false;
  message.dataset.tone = "success";
  message.textContent = "계정과 학습 기록을 삭제했어요. 그동안 함께해 주셔서 고마워요.";
}
button.addEventListener("click", async () => {
  if (busy) return;
  if (!loggedIn || !document.getElementById("confirm-delete").checked) { message.textContent = "삭제 확인을 선택하세요."; return; }
  if (!window.confirm("계정과 학습 이력을 삭제할까요? 되돌릴 수 없습니다.")) return;
  busy = true;
  message.textContent = "계정과 학습 이력을 삭제하고 있어요.";
  message.removeAttribute("data-tone");
  button.disabled = true;
  confirmation.disabled = true;
  button.setAttribute("aria-busy", "true");
  try {
    const tokenResponse = await fetch("/api/auth/csrf"); if (!tokenResponse.ok) throw new Error("잠시 후 다시 시도하세요.");
    const csrf = await tokenResponse.json();
    const r = await fetch("/api/me", { method: "DELETE", headers: { [csrf.headerName]: csrf.token, "Content-Type": "application/json" }, body: JSON.stringify({ confirmation: "DELETE" }) });
    if (r.status === 204) { finished(); }
    else if (r.status === 401) { loggedIn = false; showSession(null); document.getElementById("me").textContent = "로그인이 필요합니다."; throw new Error("로그인 시간이 만료됐습니다. 다시 로그인한 뒤 요청해 주세요."); }
    else if (r.status === 409) throw new Error("메일 처리 중입니다. 최대 5분 후 다시 요청해 주세요.");
    else throw new Error("삭제하지 못했습니다. 로그인 상태를 확인하거나 문의해 주세요.");
  } catch (e) { message.textContent = e.message; message.dataset.tone = "error"; }
  finally { busy = false; button.disabled = !loggedIn || !confirmation.checked; confirmation.disabled = !loggedIn; button.removeAttribute("aria-busy"); }
});
