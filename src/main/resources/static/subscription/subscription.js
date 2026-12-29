"use strict";

const MAX_WEEKDAYS = 3;
const endpoint = "/api/me/subscription";
const statusText = document.getElementById("status");
const controls = document.getElementById("weekdays");
const save = document.getElementById("save");
const pause = document.getElementById("pause");
const resume = document.getElementById("resume");
let subscription = null;
let authenticated = false;
let busy = false;
let loaded = false;

function render() {
  controls.disabled = save.disabled = !authenticated || !loaded || busy;
  pause.disabled = resume.disabled = busy;
  document.getElementById("subscription-consent").disabled = !authenticated || !loaded || busy;
  save.setAttribute("aria-busy", String(busy));
  pause.hidden = !authenticated || subscription?.status !== "ACTIVE";
  resume.hidden = !authenticated || subscription?.status !== "PAUSED";
  document.getElementById("pause-section").hidden = !authenticated || !subscription;
  const paused = subscription?.status === "PAUSED";
  document.getElementById("pause-title").textContent = paused ? "다시 받을 준비가 됐나요?" : "잠시 쉬어가도 괜찮아요";
  document.getElementById("pause-help").textContent = paused ? "재개하면 다음 선택 요일부터 이어서 보내 드려요." : "일시정지해도 요일과 학습 기록은 유지돼요.";
  document.getElementById("consent-row").hidden = !!subscription;
  save.textContent = subscription ? "선택한 요일 저장하기" : "구독 시작하기";
  document.getElementById("subscription-state").textContent = !authenticated ? "로그인 후 구독을 설정할 수 있습니다."
    : !loaded ? "구독 정보를 확인하고 있어요."
    : !subscription ? "새로운 학습 루틴을 시작해 보세요."
    : subscription.status === "ACTIVE" ? "학습 메일을 받고 있어요" : "일시정지 중이에요. 재개할 때까지 메일이 오지 않아요";
  document.querySelector(".subscription-summary").dataset.state = authenticated && loaded && subscription ? subscription.status.toLowerCase() : "none";
  updatePreview();
}

function updatePreview() {
  const dayNames = { MONDAY: "월", TUESDAY: "화", WEDNESDAY: "수", THURSDAY: "목", FRIDAY: "금" };
  const selected = Array.from(document.querySelectorAll('[name="weekday"]:checked'), input => dayNames[input.value]);
  // 다 고르면 나머지를 막습니다. 제한 전에 4일 이상 고른 구독은 그대로 보여 주고, 줄이는 것만 허용합니다.
  document.querySelectorAll('[name="weekday"]').forEach(input => { input.disabled = !input.checked && selected.length >= MAX_WEEKDAYS; });
  const limit = document.getElementById("weekday-limit");
  limit.hidden = selected.length < MAX_WEEKDAYS;
  limit.textContent = selected.length > MAX_WEEKDAYS ? `이전에 고른 ${selected.length}일은 그대로 보내 드려요. 요일을 바꾸려면 3일 이하로 골라 주세요.` : "최대 3일을 모두 골랐어요. 다른 요일로 바꾸려면 하나를 먼저 해제해 주세요.";
  document.getElementById("schedule-preview").textContent = selected.length ? `${subscription?.status === "PAUSED" ? "재개하면 받을 일정" : "선택한 일정"} · 매주 ${selected.join(" · ")}요일 오전 8시` : "요일을 선택하면 나만의 루틴이 완성돼요.";
}
controls.addEventListener("change", updatePreview);

function showSubscription(value) {
  subscription = value;
  loaded = true;
  document.querySelectorAll('[name="weekday"]').forEach(input => {
    input.checked = subscription?.weekdays.includes(input.value) ?? false;
  });
  render();
}

function requireLogin() {
  authenticated = false;
  loaded = false;
  subscription = null;
  showSession(null);
  document.querySelectorAll('[name="weekday"]').forEach(input => { input.checked = false; });
  document.getElementById("subscription-consent").checked = false;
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
      INVALID_SUBSCRIPTION_SCHEDULE: "월요일부터 금요일 중 1일부터 3일까지 선택하세요.",
      SUBSCRIPTION_CONSENT_REQUIRED: "학습 이메일 수신에 동의해 주세요.",
      SUBSCRIPTION_ALREADY_EXISTS: "이미 구독 중입니다. 현재 설정을 확인한 뒤 요일을 저장하세요.",
      SUBSCRIPTION_NOT_FOUND: "구독이 없습니다. 요일을 선택하고 구독을 시작하세요.",
      RECIPIENT_BLOCKED: "이 주소로 보낸 메일이 반송됐거나 스팸으로 신고돼 발송이 막혀 있어요. 화면 아래 ‘개인정보 처리방침 · 문의’의 연락처로 알려 주세요.",
      FORBIDDEN: "요청을 확인할 수 없습니다. 로그인 상태를 확인하고 다시 시도하세요."
    };
    const code = (await response.json().catch(() => ({}))).code;
    if (response.status === 409 || response.status === 404) await loadSubscription();
    throw new Error(errors[code] ?? "저장하지 못했습니다. 잠시 후 다시 시도하세요.");
  }
  showSubscription(await response.json());
}

async function run(action, message) {
  if (busy || !authenticated || !loaded) return;
  busy = true; statusText.textContent = "설정을 저장하고 있어요."; statusText.removeAttribute("data-tone"); render();
  try { await action(); statusText.textContent = typeof message === "function" ? message() : message; statusText.dataset.tone = "success"; }
  catch (error) { statusText.textContent = error.message; statusText.dataset.tone = "error"; }
  finally { busy = false; render(); }
}

document.getElementById("schedule-form").addEventListener("submit", event => {
  event.preventDefault();
  const weekdays = Array.from(document.querySelectorAll('[name="weekday"]:checked'), input => input.value);
  if (weekdays.length === 0) { statusText.dataset.tone = "error"; statusText.textContent = "발송 요일을 최소 1일 선택하세요."; document.querySelector('[name="weekday"]').focus(); return; }
  if (weekdays.length > MAX_WEEKDAYS) { statusText.dataset.tone = "error"; statusText.textContent = "요일은 최대 3일까지 고를 수 있어요."; return; }
  if (!subscription && !document.getElementById("subscription-consent").checked) { statusText.dataset.tone = "error"; statusText.textContent = "학습 이메일 수신에 동의해 주세요."; document.getElementById("subscription-consent").focus(); return; }
  run(() => change(subscription ? endpoint + "/schedule" : endpoint, subscription ? "PUT" : "POST", { weekdays, ...(!subscription ? { consent: true } : {}) }),
    !subscription ? "구독을 시작했습니다."
      : () => subscription.status === "PAUSED" ? "요일을 저장했지만 아직 일시정지 중이에요. 메일을 받으려면 ‘이어서 학습하기’를 눌러 주세요." : "발송 요일을 저장했습니다.");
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
initialize().catch(error => {
  statusText.textContent = error.message + " 페이지를 새로고침해 다시 시도해 주세요.";
  statusText.dataset.tone = "error";
  document.getElementById("subscription-state").textContent = "구독 정보를 확인하지 못했어요.";
});
