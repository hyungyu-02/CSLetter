"use strict";

// fragment는 서버로 전송되지 않습니다. URL에서 즉시 제거하고 메모리에만 보관합니다.
const token = new URLSearchParams(location.hash.slice(1)).get("token");
if (location.hash) history.replaceState(null, "", location.pathname);
const statusText = document.getElementById("status");

async function post(path, data = {}) {
  const csrfResponse = await fetch("/api/auth/csrf", { credentials: "same-origin" });
  if (!csrfResponse.ok) throw new Error("요청이 많거나 서버에 연결할 수 없습니다. 잠시 후 다시 시도하세요.");
  const csrf = await csrfResponse.json();
  return fetch(path, {
    method: "POST", credentials: "same-origin",
    headers: { [csrf.headerName]: csrf.token, "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams(data)
  });
}

async function showMe() {
  const response = await fetch("/api/me", { credentials: "same-origin" });
  const logout = document.getElementById("logout");
  logout.hidden = !response.ok;
  document.getElementById("subscription-link").hidden = !response.ok;
  document.getElementById("me").textContent = response.ok ? `${(await response.json()).email}로 로그인했습니다.` : "";
}

async function run(button, action) {
  button.disabled = true;
  try { await action(); } catch (error) { statusText.textContent = error.message; }
  finally { button.disabled = false; }
}

document.getElementById("request-form")?.addEventListener("submit", event => {
  event.preventDefault();
  const button = event.target.querySelector("button");
  run(button, async () => {
    const response = await post("/api/auth/magic-links", { email: document.getElementById("email").value, privacyConsent: String(document.getElementById("privacy-consent").checked), overseasConsent: String(document.getElementById("overseas-consent").checked), ageConfirmed: String(document.getElementById("age-confirmed").checked) });
    statusText.textContent = response.status === 202 ? "요청을 접수했습니다. 이메일의 링크를 이 브라우저에서 열어주세요."
      : response.status === 429 ? "요청 횟수를 초과했습니다. 15분 후 다시 시도하세요."
      : response.status === 400 ? "이메일 형식과 필수 동의를 확인하세요." : "메일을 준비할 수 없습니다. 잠시 후 다시 시도하세요.";
  });
});

document.getElementById("confirm")?.addEventListener("click", event => run(event.target, async () => {
  if (!token) { statusText.textContent = "로그인 링크를 다시 요청하세요."; return; }
  const response = await post("/api/auth/magic-links/verify", { token });
  statusText.textContent = response.ok ? "이메일 인증과 로그인이 완료됐습니다."
    : response.status === 429 ? "요청 횟수를 초과했습니다. 잠시 후 다시 시도하세요."
    : "사용할 수 없는 링크입니다. 만료·이미 사용·다른 브라우저인 경우 새 링크를 요청하세요.";
  await showMe();
}));

document.getElementById("logout").addEventListener("click", event => run(event.target, async () => {
  const response = await post("/api/auth/logout");
  statusText.textContent = response.ok ? "로그아웃했습니다." : "로그아웃에 실패했습니다. 다시 시도하세요.";
  await showMe();
}));
showMe().catch(() => { statusText.textContent = "서버에 연결할 수 없습니다."; });
