"use strict";

const endpoint = "/api/me/subscription";
const statusText = document.getElementById("status");
const controls = document.getElementById("weekdays");
const save = document.getElementById("save");
const pause = document.getElementById("pause");
const resume = document.getElementById("resume");
let subscription = null;
let authenticated = false;
let busy = false;

function render() {
  controls.disabled = save.disabled = !authenticated || busy;
  pause.disabled = resume.disabled = busy;
  pause.hidden = !authenticated || subscription?.status !== "ACTIVE";
  resume.hidden = !authenticated || subscription?.status !== "PAUSED";
  document.getElementById("consent-row").hidden = !!subscription;
  save.textContent = subscription ? "선택 요일 저장" : "구독 시작";
  document.getElementById("subscription-state").textContent = !authenticated ? "로그인 후 구독을 설정할 수 있습니다."
    : !subscription ? "아직 구독하지 않았습니다."
    : subscription.status === "ACTIVE" ? "구독 중 · ACTIVE" : "일시정지 · PAUSED";
}

function showSubscription(value) {
  subscription = value;
  document.querySelectorAll('[name="weekday"]').forEach(input => {
    input.checked = subscription?.weekdays.includes(input.value) ?? false;
  });
  render();
}

function requireLogin() {
  authenticated = false;
  document.getElementById("me").textContent = "로그인이 필요합니다.";
  document.getElementById("login-link").hidden = false;
  render();
}

async function loadSubscription() {
  const response = await fetch(endpoint, { credentials: "same-origin" });
  if (response.status === 401) { requireLogin(); return; }
  if (response.status === 404) { showSubscription(null); return; }
  if (!response.ok) throw new Error("구독 정보를 불러올 수 없습니다.");
  showSubscription(await response.json());
}

async function change(path, method, data) {
  const csrfResponse = await fetch("/api/auth/csrf", { credentials: "same-origin" });
  if (!csrfResponse.ok) throw new Error("잠시 후 다시 시도하세요.");
  const csrf = await csrfResponse.json();
  const response = await fetch(path, {
    method, credentials: "same-origin",
    headers: { [csrf.headerName]: csrf.token, "Content-Type": "application/json" },
    body: data === undefined ? undefined : JSON.stringify(data)
  });
  if (response.status === 401) { requireLogin(); throw new Error("다시 로그인하세요."); }
  if (!response.ok) {
    const errors = {
      INVALID_SUBSCRIPTION_SCHEDULE: "월요일부터 금요일 중 1일 이상 선택하세요.",
      SUBSCRIPTION_ALREADY_EXISTS: "이미 구독 중입니다. 현재 설정을 확인한 뒤 요일을 저장하세요.",
      SUBSCRIPTION_NOT_FOUND: "구독이 없습니다. 요일을 선택하고 구독을 시작하세요.",
      FORBIDDEN: "요청을 확인할 수 없습니다. 로그인 상태를 확인하고 다시 시도하세요."
    };
    const code = (await response.json()).code;
    if (response.status === 409 || response.status === 404) await loadSubscription();
    throw new Error(errors[code] ?? "저장하지 못했습니다. 잠시 후 다시 시도하세요.");
  }
  showSubscription(await response.json());
}

async function run(action, message) {
  if (busy || !authenticated) return;
  busy = true; render();
  try { await action(); statusText.textContent = message; }
  catch (error) { statusText.textContent = error.message; }
  finally { busy = false; render(); }
}

document.getElementById("schedule-form").addEventListener("submit", event => {
  event.preventDefault();
  const weekdays = Array.from(document.querySelectorAll('[name="weekday"]:checked'), input => input.value);
  if (weekdays.length === 0) { statusText.textContent = "발송 요일을 최소 1일 선택하세요."; return; }
  if (!subscription && !document.getElementById("subscription-consent").checked) { statusText.textContent = "학습 이메일 수신에 동의해 주세요."; return; }
  run(() => change(subscription ? endpoint + "/schedule" : endpoint, subscription ? "PUT" : "POST", { weekdays, ...(!subscription ? { consent: true } : {}) }),
    subscription ? "발송 요일을 저장했습니다." : "구독을 시작했습니다.");
});
pause.addEventListener("click", () => run(() => change(endpoint + "/pause", "PATCH"), "구독을 일시정지했습니다."));
resume.addEventListener("click", () => run(() => change(endpoint + "/resume", "PATCH"), "구독을 재개했습니다."));

async function initialize() {
  const response = await fetch("/api/me", { credentials: "same-origin" });
  if (response.status === 401) { requireLogin(); return; }
  if (!response.ok) throw new Error("로그인 상태를 확인할 수 없습니다.");
  authenticated = true;
  document.getElementById("me").textContent = `${(await response.json()).email}로 로그인했습니다.`;
  await loadSubscription();
}
initialize().catch(error => { statusText.textContent = error.message; });
