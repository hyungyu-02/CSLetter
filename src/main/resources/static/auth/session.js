"use strict";
/**
 * 회원 상태에 맞는 안내만 보여 줍니다. data-show에 적은 상태 중 하나라도 맞으면 보입니다.
 * guest 비로그인 / member 로그인 / new 구독 전 / subscribed 구독 있음(active 받는 중, paused 정지) / admin 관리자
 */
function showSession(me) {
  const states = !me ? ["guest"] : ["member", me.subscription ? "subscribed" : "new", me.subscription?.toLowerCase(), me.admin && "admin"];
  for (const element of document.querySelectorAll("[data-show]")) element.hidden = !element.dataset.show.split(" ").some(state => states.includes(state));
}
// 뒤로 가기로 보관된 화면이 다시 보일 때도 확인합니다. 확인하지 못하면 HTML에 적힌 비로그인 안내를 유지합니다.
addEventListener("pageshow", async () => {
  try {
    const response = await fetch("/api/me", { credentials: "same-origin" });
    if (response.ok) showSession(await response.json());
    else if (response.status === 401) showSession(null);
  } catch { /* 네트워크 오류 */ }
});
