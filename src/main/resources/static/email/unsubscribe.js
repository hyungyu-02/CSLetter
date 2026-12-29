"use strict";
const token = new URLSearchParams(location.hash.slice(1)).get("token");
if (location.hash) history.replaceState(null, "", location.pathname);
const button = document.getElementById("pause");
const statusText = document.getElementById("status");
function finish(tone, text) {
  // 더 누를 것이 없으면 버튼과 버튼 안내를 함께 치웁니다.
  button.hidden = document.getElementById("lead").hidden = true;
  statusText.dataset.tone = tone; statusText.textContent = text;
}
if (!token) finish("error", "이 화면은 메일 하단의 정지 링크로 열 때만 쓸 수 있어요. 내 구독에서도 일시정지할 수 있어요.");
button.addEventListener("click", async () => {
  button.disabled = true;
  button.setAttribute("aria-busy", "true");
  try {
    const response = await fetch("/api/auth/csrf", { credentials: "same-origin" });
    if (!response.ok) throw new Error();
    const csrf = await response.json();
    const paused = await fetch("/api/email/unsubscribe", { method: "POST", credentials: "same-origin", headers: { [csrf.headerName]: csrf.token, "Content-Type": "application/json" }, body: JSON.stringify({ token }) });
    if (paused.ok) finish("success", "구독을 일시정지했어요. 다시 받고 싶으면 내 구독에서 재개해 주세요.");
    else if (paused.status === 400 || paused.status === 404) finish("error", "만료됐거나 사용할 수 없는 링크예요. 내 구독에서 일시정지해 주세요.");
    else throw new Error();
  } catch { statusText.dataset.tone = "error"; statusText.textContent = "아직 정지하지 못했어요. 인터넷 연결을 확인하고 잠시 후 다시 눌러 주세요."; button.disabled = false; }
  finally { button.removeAttribute("aria-busy"); }
});
