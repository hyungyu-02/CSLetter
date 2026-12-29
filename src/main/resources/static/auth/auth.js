"use strict";

// fragment는 서버로 전송되지 않습니다. URL에서 즉시 제거하고 메모리에만 보관합니다.
let token = new URLSearchParams(location.hash.slice(1)).get("token");
if (location.hash) history.replaceState(null, "", location.pathname);
const statusText = document.getElementById("status");
let busy = false;
let authenticated = false;
let meRequest = 0;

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
  const request = ++meRequest;
  const response = await fetch("/api/me", { credentials: "same-origin" });
  if (request !== meRequest) return;
  const logout = document.getElementById("logout");
  if (!response.ok && response.status !== 401) throw new Error("로그인 상태를 확인하지 못했어요. 페이지를 새로고침해 주세요.");
  const me = response.ok ? await response.json() : null;
  if (request !== meRequest) return;
  authenticated = response.ok;
  showSession(me);
  logout.hidden = !response.ok;
  const form = document.getElementById("request-form");
  if (form) {
    form.hidden = response.ok;
    document.getElementById("form-title").textContent = response.ok ? "반가워요. 로그인되어 있어요." : "어떤 이메일로 시작할까요?";
    document.querySelector(".panel-subtitle").textContent = response.ok ? "구독 설정에서 나만의 학습 루틴을 관리해 보세요." : "처음이라면 이메일 확인 후 계정이 만들어지고, 이미 가입했다면 바로 로그인돼요.";
    document.getElementById("link-help").hidden = response.ok;
  }
  document.getElementById("subscription-link").hidden = !response.ok;
  renderMe(me);
  if (document.body.dataset.page === "confirm") renderConfirm();
}

// 쓸 수 있는 링크가 있으면 이미 로그인했더라도 로그인 버튼을 보여 줍니다. 다른 계정으로 바꾸거나 다시 로그인할 수 있어야 합니다.
function renderConfirm() {
  const confirm = document.getElementById("confirm");
  confirm.hidden = !token;
  confirm.disabled = busy || !token;
  document.querySelector(".eyebrow").hidden = !token;
  for (const id of ["confirm-lead", "link-info"]) document.getElementById(id).hidden = !token;
  if (!token) document.getElementById("target-email").hidden = true;
  document.getElementById("confirm-title").textContent = token ? "이제, 시작해 볼까요?" : authenticated ? "로그인되어 있어요." : "새 로그인 링크가 필요해요.";
  document.getElementById("new-link").hidden = authenticated;
  if (token && authenticated) {
    document.getElementById("me").append(" 위 버튼을 누르면 이 링크의 이메일로 로그인해요.");
    document.getElementById("subscription-link").hidden = document.getElementById("logout").hidden = true;
  }
  if (!token && !authenticated && !statusText.textContent) {
    statusText.textContent = "로그인 링크가 없어요. 이메일에서 링크를 열거나 새 링크를 요청해 주세요.";
    statusText.dataset.tone = "error";
  }
}

function renderMe(me) {
  const box = document.getElementById("me");
  box.replaceChildren();
  if (!me) return;
  const email = document.createElement("strong");
  email.textContent = me.email;
  box.append(email, "로 로그인했어요.");
}

// 확인 화면에서 버튼을 누르기 전에 어떤 이메일로 로그인되는지 서버에서 확인해 보여 줍니다.
async function previewTarget() {
  const target = document.getElementById("target-email");
  if (!target || !token) return;
  const response = await post("/api/auth/magic-links/preview", { token });
  if (!token) return;
  if (response.ok) {
    document.getElementById("target-email-value").textContent = (await response.json()).email;
    target.hidden = false;
  } else if (response.status === 404 && !busy) {
    token = null;
    statusText.textContent = "사용할 수 없는 링크입니다. 만료됐거나 이미 사용한 링크라면 새 링크를 요청하세요.";
    statusText.dataset.tone = "error";
    await showMe();
  }
}

async function run(button, action) {
  if (busy || button.disabled) return;
  busy = true;
  ++meRequest; // 이전 상태 조회가 현재 작업의 화면을 뒤늦게 덮어쓰지 않게 합니다.
  button.disabled = true;
  button.setAttribute("aria-busy", "true");
  statusText.textContent = "처리하고 있어요. 잠시만 기다려 주세요.";
  statusText.removeAttribute("data-tone");
  try { await action(); } catch (error) { statusText.textContent = error.message; statusText.dataset.tone = "error"; }
  finally {
    busy = false;
    button.disabled = false;
    const confirm = document.getElementById("confirm");
    if (confirm) confirm.disabled = !token;
    button.removeAttribute("aria-busy");
  }
}

// 전체 동의는 편의 기능일 뿐이며, 서버에는 기존처럼 항목별 동의 값만 보냅니다.
const consentAll = document.getElementById("consent-all");
if (consentAll) {
  const consents = ["privacy-consent", "overseas-consent", "age-confirmed"].map(id => document.getElementById(id));
  const sync = () => {
    const checked = consents.filter(box => box.checked).length;
    consentAll.checked = checked === consents.length;
    consentAll.indeterminate = checked > 0 && checked < consents.length;
  };
  consentAll.addEventListener("change", () => { for (const box of consents) box.checked = consentAll.checked; sync(); });
  for (const box of consents) box.addEventListener("change", sync);
  sync();
}

document.getElementById("request-form")?.addEventListener("submit", event => {
  event.preventDefault();
  const button = event.target.querySelector("button");
  run(button, async () => {
    const response = await post("/api/auth/magic-links", { email: document.getElementById("email").value, privacyConsent: String(document.getElementById("privacy-consent").checked), overseasConsent: String(document.getElementById("overseas-consent").checked), ageConfirmed: String(document.getElementById("age-confirmed").checked) });
    statusText.dataset.tone = response.status === 202 ? "success" : "error";
    statusText.textContent = response.status === 202 ? "요청을 접수했습니다. 10분 안에 이메일의 링크를 열어 주세요."
      : response.status === 429 ? "요청 횟수를 초과했습니다. 15분 후 다시 시도하세요."
      : response.status === 400 ? "이메일 형식과 필수 동의를 확인하세요." : "메일을 준비할 수 없습니다. 잠시 후 다시 시도하세요.";
  });
});

document.getElementById("confirm")?.addEventListener("click", event => run(event.currentTarget, async () => {
  if (!token) { statusText.textContent = "로그인 링크를 다시 요청하세요."; return; }
  const response = await post("/api/auth/magic-links/verify", { token });
  if (response.ok) token = null;
  statusText.dataset.tone = response.ok ? "success" : "error";
  statusText.textContent = response.ok ? "이메일 인증과 로그인이 완료됐습니다."
    : response.status === 429 ? "요청 횟수를 초과했습니다. 잠시 후 다시 시도하세요."
    : "사용할 수 없는 링크입니다. 만료됐거나 이미 사용한 링크라면 새 링크를 요청하세요.";
  await showMe();
}));

document.getElementById("logout").addEventListener("click", event => run(event.currentTarget, async () => {
  const response = await post("/api/auth/logout");
  if (response.ok) token = null;
  statusText.dataset.tone = response.ok ? "success" : "error";
  statusText.textContent = response.ok ? "로그아웃했습니다." : "로그아웃에 실패했습니다. 다시 시도하세요.";
  await showMe();
}));
previewTarget().catch(() => {}); // 실패해도 로그인 버튼은 그대로 쓸 수 있어요.
const initialMeRequest = meRequest + 1;
showMe().catch(() => {
  if (initialMeRequest !== meRequest) return;
  statusText.textContent = "서버에 연결할 수 없어요. 잠시 후 페이지를 새로고침해 주세요.";
  statusText.dataset.tone = "error";
});
