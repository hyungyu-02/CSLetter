"use strict";
const main = document.getElementById("content"), nav = document.getElementById("nav"), toast = document.getElementById("toast");
const dialog = document.getElementById("dialog"), dialogForm = document.getElementById("dialog-form");

// ---- 표시 도우미 ----
const dateTime = new Intl.DateTimeFormat("ko-KR", { dateStyle: "medium", timeStyle: "short", timeZone: "Asia/Seoul" });
const when = value => value ? dateTime.format(new Date(value)) : "–";
const number = value => value === null || value === undefined ? "–" : Number(value).toLocaleString("ko-KR");
const DAYS = { MONDAY: "월", TUESDAY: "화", WEDNESDAY: "수", THURSDAY: "목", FRIDAY: "금" };
const weekdays = value => value ? Object.keys(DAYS).filter(day => value.split(",").includes(day)).map(day => DAYS[day]).join("·") : "–";
const LABELS = {
  member: { ACTIVE: ["구독 중", "good"], PAUSED: ["일시정지", "warn"] },
  block: { BOUNCED: ["반송으로 차단", "bad"], COMPLAINED: ["스팸 신고로 차단", "bad"], SUPPRESSED: ["Resend 차단", "bad"] },
  topic: { PENDING: ["생성 대기", ""], GENERATED: ["공개됨", "good"], DEFERRED: ["생성 보류", "bad"], ARCHIVED: ["내림", ""] },
  job: { READY: ["준비", ""], PROCESSING: ["생성 중", "warn"], WAITING: ["재시도 대기", "warn"], DEFERRED: ["보류", "bad"], SUCCEEDED: ["성공", "good"], CANCELLED: ["취소", ""] },
  attempt: { PROCESSING: ["진행 중", "warn"], PASSED: ["통과", "good"], FAILED: ["실패", "bad"], ABANDONED: ["중단", "bad"] },
  delivery: { PENDING: ["대기", ""], PROCESSING: ["보내는 중", "warn"], SENT: ["접수됨", "good"], FAILED: ["실패", "bad"] },
  hold: { RETRYABLE: ["자동 재시도 예정", "warn"], UNKNOWN: ["결과 확인 안 됨", "warn"], PERMANENT: ["거절됨", "bad"], EXHAUSTED: ["재시도 소진", "bad"], REVIEW: ["확인 필요", "bad"] },
  outcome: { NONE: ["결과 대기", ""], DELAYED: ["지연", "warn"], DELIVERED: ["전달됨", "good"], FAILED: ["전달 실패", "bad"], BOUNCED: ["반송", "bad"], COMPLAINED: ["스팸 신고", "bad"], SUPPRESSED: ["차단", "bad"] },
  run: { RUNNING: ["진행 중", "warn"], COMPLETED: ["끝남", "good"] },
};
const KINDS = { GENERATION: "레터 생성", DELIVERY: "레터 발송" };
const ROLES = { RESEARCHER: "조사", WRITER: "작성", REVIEWER: "검수" };
const RESULTS = { TARGETS_ASSESSED: "대상 처리 완료", BATCH_PENDING: "남은 대상 처리 중", PAUSED: "일시정지됨", PROVIDER_DISABLED: "Provider 꺼짐", RUN_ERROR: "실행 오류", NO_TOPICS: "만들 주제 없음",
  NO_TOPICS_IN_SCOPE: "대상 주제 없음", NOT_READY: "맨 앞 주제가 재시도 대기 중", MISSING_SOURCES: "출처 없는 주제", WAITING_FOR_EARLIER_TOPIC: "앞 주제 대기", GENERATION_SUCCEEDED: "생성 성공",
  GENERATION_WAITING: "실패, 재시도 대기", GENERATION_DEFERRED: "실패, 24시간 보류", GENERATION_ALREADY_PUBLISHED: "이미 공개됨", GENERATION_TOPIC_ARCHIVED: "내린 주제", GENERATION_PROCESSING: "생성 중" };
const SETTINGS = {
  DELIVERY_PAUSED: ["레터 자동 발송", "평일 08:00 발송과 재시도입니다. 보내는 중에 멈추면 다음 회원부터 보내지 않고, 같은 날 재개하면 남은 회원에게 이어서 보냅니다."],
  GENERATION_PAUSED: ["레터 자동 생성", "월~토 02:00 생성과 재시도입니다. 주제 화면의 ‘지금 생성’은 계속 쓸 수 있습니다."],
  LLM_CALLS_PAUSED: ["LLM 호출", "비용이 드는 OpenAI 호출을 모두 막습니다. ‘지금 생성’도 함께 멈춥니다."],
  LLM_DAILY_CALL_LIMIT: ["하루 LLM 호출 상한", "한 편을 만드는 데 보통 3회 씁니다. 1–1,000회."],
  AUTH_GLOBAL_LIMIT: ["15분당 로그인 메일 상한", "서비스 전체 기준입니다. 이 수를 넘으면 모든 사용자의 로그인 요청이 잠시 막힙니다. 1–10,000건."],
};
const ACTIONS = { MEMBER_PAUSE: "구독 일시정지", MEMBER_RESUME: "구독 재개", MEMBER_SCHEDULE: "요일 변경", MEMBER_UNBLOCK: "수신 차단 해제", MEMBER_DELETE: "회원 삭제", TOPIC_ADD: "주제 추가", TOPIC_MOVE: "순서 변경",
  TOPIC_ARCHIVE: "주제 내리기", TOPIC_GENERATE: "지금 생성", LETTER_REVISE: "레터 수정", DELIVERY_RESEND: "다시 보내기", JOB_START: "작업 시작", SETTING_CHANGE: "설정 변경" };
const ERRORS = {
  FORBIDDEN: "권한이 없거나 화면이 오래됐어요. 새로고침한 뒤 다시 시도해 주세요.", INVALID_ADMIN_REQUEST: "입력값을 확인해 주세요.", DATA_CONFLICT: "다른 데이터와 겹쳐 저장하지 못했어요.",
  USER_NOT_FOUND: "이미 탈퇴한 회원이에요.", SUBSCRIPTION_NOT_FOUND: "구독이 없는 회원이에요.", INVALID_SUBSCRIPTION_SCHEDULE: "요일은 1일부터 3일까지 고를 수 있어요.",
  MEMBER_BLOCKED: "수신이 차단된 회원이에요. 차단을 먼저 풀어 주세요.", MEMBER_NOT_BLOCKED: "차단된 회원이 아니에요.", COMPLAINT_IS_FINAL: "스팸으로 신고한 회원의 차단은 풀 수 없어요.",
  ADMIN_ACCOUNT: "관리자 계정은 여기서 삭제할 수 없어요.", CONFIRMATION_MISMATCH: "이메일이 일치하지 않아요.", ACCOUNT_BUSY: "메일을 처리하는 중이에요. 5분 뒤 다시 시도해 주세요.",
  SORT_ORDER_TAKEN: "이미 다른 주제가 쓰는 순서예요.", ORDER_BEFORE_PUBLISHED: "글이 없는 주제는 공개된 레터보다 뒤에 놓아야 해요. 앞에 놓으면 뒤 레터의 발송이 멈춰요.",
  UNSENT_DELIVERIES_EXIST: "아직 보내지 못한 발송이 남은 레터예요. 발송을 먼저 끝내 주세요.", LETTER_CHANGED: "그사이 레터가 수정됐어요. 새로고침한 뒤 다시 고쳐 주세요.", LETTER_NOT_ACTIVE: "공개된 레터만 고칠 수 있어요.", EMPTY_LETTER: "본문을 입력해 주세요.",
  UNTRUSTED_SOURCE_URL: "허용된 공식 문서의 https 주소만 쓸 수 있어요. ?나 #이 붙은 주소는 쓸 수 없어요.", TOPIC_ALREADY_DONE: "이미 공개했거나 내린 주제예요.", GENERATION_IN_PROGRESS: "이미 생성하고 있어요.", NO_SOURCE_REFERENCES: "출처가 없는 주제예요.",
  PROVIDER_DISABLED: "서버 설정에서 꺼져 있는 기능이에요.", PROVIDER_CHANGED: "메일 Provider가 바뀐 뒤라 다시 보낼 수 없어요.", ALREADY_SENT: "이미 보낸 레터예요.", DELIVERY_IN_PROGRESS: "지금 보내고 있어요. 5분 뒤에도 그대로면 자동으로 정리돼요.",
  RECIPIENT_NOT_RECEIVABLE: "받을 수 없는 상태예요. 구독 정지, 수신 차단, 내린 레터인지 확인해 주세요.", DELIVERY_PAUSED: "발송이 일시정지돼 있어요. 설정에서 재개해 주세요.", JOB_PAUSED: "일시정지된 작업이에요. 설정에서 재개해 주세요.",
  NOT_A_WEEKDAY: "오늘은 이 작업이 없는 요일이에요.", BEFORE_SLOT: "아직 예정 시각 전이에요.", ALREADY_STARTED: "오늘 작업은 이미 시작했어요.",
};

function el(name, attributes = {}, ...children) {
  const node = document.createElement(name);
  for (const [key, value] of Object.entries(attributes)) {
    if (value === undefined || value === null || value === false) continue;
    if (key === "onclick" || key === "onsubmit" || key === "onchange") node.addEventListener(key.slice(2), value);
    else if (key === "class") node.className = value;
    else if (key === "value") node.value = value;
    else node.setAttribute(key, value === true ? "" : value);
  }
  node.append(...children.flat(Infinity).filter(child => child !== null && child !== undefined && child !== false).map(child => child instanceof Node ? child : String(child)));
  return node;
}
function badge(group, value) {
  if (!value) return null;
  const [text, tone] = LABELS[group][value] || [value, ""];
  return el("span", { class: "badge", "data-tone": tone || null }, text);
}
const card = (title, ...children) => el("section", { class: "card" }, title && el("h2", {}, title), ...children);
const head = (title, ...actions) => el("div", { class: "page-head" }, el("h1", {}, title), el("div", { class: "actions" }, actions));
const facts = pairs => el("dl", { class: "facts" }, pairs.flatMap(([name, value]) => [el("dt", {}, name), el("dd", {}, value ?? "–")]));
const button = (text, onclick, style = "plain", attributes = {}) => el("button", { type: "button", class: style, onclick, ...attributes }, text);
const link = (href, text) => el("a", { href }, text);
/** columns: [이름, 행 → 내용, 셀 클래스] */
function table(columns, rows, empty = "표시할 내용이 없어요.") {
  if (!rows.length) return el("p", { class: "note" }, empty);
  return el("div", { class: "table-wrap" }, el("table", { class: "data" },
    el("thead", {}, el("tr", {}, columns.map(([name, , type]) => el("th", { class: type, scope: "col" }, name)))),
    el("tbody", {}, rows.map(row => el("tr", {}, columns.map(([, cell, type]) => el("td", { class: type }, cell(row))))))));
}
function pager(data, move) {
  const last = Math.max(0, Math.ceil(data.total / data.size) - 1);
  return el("div", { class: "pager" }, `전체 ${number(data.total)}건`, last > 0 && [
    button("이전", () => move(data.page - 1), "plain", { disabled: data.page === 0 }), `${data.page + 1} / ${last + 1}`,
    button("다음", () => move(data.page + 1), "plain", { disabled: data.page >= last })]);
}
/** 서버가 허용 목록(SafeMarkdown)으로 정제한 HTML만 넣습니다. */
function letterBody(html) {
  const body = new DOMParser().parseFromString(html, "text/html").body;
  for (const anchor of body.querySelectorAll("a")) { anchor.target = "_blank"; anchor.rel = "noopener noreferrer"; }
  return el("div", { class: "letter-body" }, [...body.childNodes]);
}
let toastTimer;
function notify(text, error) {
  toast.textContent = text; toast.hidden = false;
  if (error) toast.dataset.tone = "error"; else delete toast.dataset.tone;
  clearTimeout(toastTimer); toastTimer = setTimeout(() => { toast.hidden = true; }, 6000);
}

// ---- 통신 ----
class ApiError extends Error { constructor(status, code) { super(ERRORS[code] || `요청을 처리하지 못했어요. (${code || status})`); this.status = status; this.code = code; } }
async function api(path, method = "GET", body) {
  const headers = { Accept: "application/json" };
  if (method !== "GET") {
    const response = await fetch("/api/auth/csrf");
    if (!response.ok) throw new ApiError(response.status, "CSRF");
    const csrf = await response.json();
    headers[csrf.headerName] = csrf.token;
    if (body !== undefined) headers["Content-Type"] = "application/json";
  }
  const response = await fetch(`/api/admin${path}`, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
  const text = await response.text();
  let data = null;
  try { data = text ? JSON.parse(text) : null; } catch { /* 프록시 오류 화면 등 JSON이 아닌 응답 */ }
  if (!response.ok) throw new ApiError(response.status, data?.code);
  return data;
}
/** 조작 버튼 공통 처리. 끝나면 화면을 다시 읽습니다. */
async function run(action, done) {
  try { const result = await action(); notify(typeof done === "function" ? done(result) : done); await render(); }
  catch (error) { if (!gate(error)) notify(error.message, true); }
}

/** 확인·입력 창. send가 실패하면 창을 닫지 않고 이유를 보여 줍니다. */
function ask({ title, text, fields = [], confirm, danger, send, done }) {
  const problem = el("p", { class: "badge", "data-tone": "bad", role: "alert", hidden: true });
  const submit = el("button", { type: "submit", class: danger ? "danger-button" : null }, confirm);
  dialogForm.replaceChildren(el("h2", { id: "dialog-title" }, title), text && el("p", {}, text), ...fields, problem,
    el("div", { class: "actions" }, button("취소", () => dialog.close()), submit));
  for (const node of [...dialogForm.childNodes]) if (node.nodeType === Node.TEXT_NODE) node.remove();
  dialogForm.onsubmit = async event => {
    event.preventDefault(); submit.disabled = true; problem.hidden = true;
    try { const result = await send(new FormData(dialogForm)); dialog.close(); notify(typeof done === "function" ? done(result) : done); await render(); }
    catch (error) { if (gate(error)) dialog.close(); else { problem.textContent = error.message; problem.hidden = false; } }
    finally { submit.disabled = false; }
  };
  dialog.showModal();
}
const field = (label, name, attributes = {}) => el("label", {}, label, el(attributes.rows ? "textarea" : "input", { name, ...attributes }));

// ---- 접근 안내 ----
function gate(error) {
  const reason = error.status === 401 ? "login" : error.code === "ADMIN_LOGIN_REQUIRED" ? "stale" : error.status === 403 && nav.hidden ? "denied" : null;
  if (!reason) return false;
  nav.hidden = true;
  const [title, text] = {
    login: ["관리자 로그인이 필요해요.", "관리자로 등록한 이메일로 로그인한 뒤 이 화면을 다시 열어 주세요."],
    stale: ["다시 로그인해 주세요.", "안전을 위해 관리자 화면은 로그인 후 12시간까지만 열려요."],
    denied: ["관리자 권한이 없는 계정이에요.", "관리자로 등록한 이메일로 다시 로그인해 주세요."],
  }[reason];
  const relogin = async () => {
    try {
      const csrf = await (await fetch("/api/auth/csrf")).json();
      const response = await fetch("/api/auth/logout", { method: "POST", headers: { [csrf.headerName]: csrf.token } });
      if (!response.ok) throw new Error();
      location.href = "/auth/index.html";
    } catch { notify("로그아웃하지 못했어요. 잠시 후 다시 시도해 주세요.", true); }
  };
  main.replaceChildren(el("div", { class: "gate" }, el("section", { class: "card" }, el("h1", {}, title), el("p", {}, text),
    reason === "login" ? el("a", { class: "primary-link", href: "/auth/index.html" }, "로그인하기") : button("로그아웃하고 다시 로그인", relogin, ""))));
  return true;
}

// ---- 개요 ----
const tile = (label, value, note) => el("div", { class: "card" }, el("span", { class: "tile-label" }, label), el("span", { class: "tile-value" }, value), el("span", { class: "tile-note" }, note));
const switchState = s => !s.allowed ? el("span", { class: "badge" }, "서버에서 꺼짐") : s.paused ? el("span", { class: "badge", "data-tone": "warn" }, "일시정지") : el("span", { class: "badge", "data-tone": "good" }, "켜짐");
async function overview() {
  const data = await api("/overview"), alerts = [];
  const warn = (tone, label, text, href, more) => alerts.push(el("li", {}, el("span", { class: "badge", "data-tone": tone }, label), el("span", {}, text), href && link(href, more)));
  if (data.deliveries.held > 0) warn("bad", "발송", `자동 재시도가 끝난 발송이 ${number(data.deliveries.held)}건 있어요.`, "#deliveries?state=HELD", "발송 보기");
  if (data.head && ["WAITING", "DEFERRED"].includes(data.head.jobStatus)) warn(data.head.jobStatus === "DEFERRED" ? "bad" : "warn", "생성", `맨 앞 주제의 생성이 멈춰 있어요. ${data.head.failureStage || ""} / ${data.head.failureCode || ""}`, `#topics/${data.head.id}`, "주제 보기");
  if (data.content.runway !== null && data.content.runway <= 3) warn(data.content.runway === 0 ? "bad" : "warn", "콘텐츠", `가장 앞선 구독자에게 보낼 레터가 ${number(data.content.runway)}통 남았어요.`, "#topics", "주제 보기");
  for (const s of data.switches) if (s.paused) warn("warn", "일시정지", `${SETTINGS[s.key][0]}을 멈춰 둔 상태예요.`, "#settings", "설정 보기");
  if (data.automationFailure !== "NONE") warn("warn", "자동 작업", `앱을 시작한 뒤 마지막으로 난 오류: ${data.automationFailure}`, "#jobs", "작업 보기");
  const m = data.members;
  return [head("개요", button("새로고침", render)),
    alerts.length ? el("ul", { class: "alerts" }, alerts) : el("ul", { class: "alerts" }, el("li", {}, el("span", { class: "badge", "data-tone": "good" }, "정상"), "지금 확인할 문제가 없어요.")),
    el("div", { class: "tiles" },
      tile("회원", number(m.total), `최근 7일 +${number(m.newWeek)}`), tile("구독 중", number(m.active), `정지 ${number(m.paused)} · 미구독 ${number(m.unsubscribed)} · 차단 ${number(m.blocked)}`),
      tile("오늘 보낸 레터", number(data.deliveries.sentToday), `누적 ${number(data.deliveries.sent)} · 미완료 ${number(data.deliveries.unsent)}`),
      tile("공개된 레터", number(data.content.letters), `전체 주제 ${number(data.content.topics)}개`),
      tile("남은 레터(최소)", number(data.content.runway), "가장 앞선 구독자 기준"),
      tile("오늘 LLM 호출", `${number(data.llm.used)} / ${number(data.llm.limit)}`, `예약 ${number(data.llm.reserved)}회`)),
    card("오늘 예약 작업", runTable(data.runs, "오늘 시작한 작업이 없어요.")),
    el("div", { class: "grid" },
      card("다음에 만들 주제", data.head ? facts([["주제", link(`#topics/${data.head.id}`, data.head.question)], ["분야·순서", `${data.head.category} · ${number(data.head.sortOrder)}`],
        ["생성 상태", badge("job", data.head.jobStatus) || "아직 시작 안 함"], ["다음 시도", when(data.head.retryAt)]]) : el("p", { class: "note" }, "모든 주제의 레터를 만들었어요.")),
      card("자동 작업 상태", facts(data.switches.map(s => [SETTINGS[s.key][0], switchState(s)]))))];
}

// ---- 통계 ----
async function stats(_, params) {
  const days = Number(params.get("days")) || 30, data = await api(`/stats?days=${days}`);
  const choose = el("select", { "aria-label": "기간", onchange: event => { location.hash = `#stats?days=${event.target.value}`; } }, [7, 30, 90, 365].map(d => el("option", { value: d, selected: d === days }, `최근 ${d}일`)));
  const outcome = name => LABELS.outcome[name]?.[0] || name;
  return [head("통계", choose), el("p", { class: "note" }, "날짜는 한국 시간 기준이에요. 탈퇴한 회원의 기록은 삭제되므로 과거 수치에서도 빠져요."),
    el("div", { class: "grid" },
      Charts.daily("가입", data.daily, [{ key: "signups", name: "가입" }]), Charts.daily("보낸 레터", data.daily, [{ key: "sent", name: "보낸 레터" }]),
      Charts.daily("레터 생성 시도", data.daily, [{ key: "passed", name: "통과" }, { key: "failed", name: "실패" }]), Charts.daily("LLM 호출", data.daily, [{ key: "calls", name: "호출" }]),
      Charts.daily("LLM 입력 토큰", data.daily, [{ key: "inputTokens", name: "입력 토큰" }]), Charts.daily("LLM 출력 토큰", data.daily, [{ key: "outputTokens", name: "출력 토큰" }]),
      Charts.bars("받는 요일", data.weekdays, name => DAYS[name], "현재 구독 중인 회원 수"), Charts.bars("학습 진도", data.progress, undefined, "현재 구독 중인 회원이 지금까지 받은 레터 수"),
      Charts.bars("메일 전달 결과", data.outcomes, outcome, `최근 ${data.days}일 동안 보낸 레터`), Charts.bars("생성 실패 원인", data.generationFailures, undefined, `최근 ${data.days}일, 단계 / 코드`)),
    data.deliveryFailures.length > 0 && Charts.bars("남아 있는 발송 실패", data.deliveryFailures, undefined, "아직 해결되지 않은 발송의 실패 코드"),
    card("모델별 사용량", table([["단계", r => ROLES[r.role] || r.role], ["모델", r => r.model], ["호출", r => number(r.calls), "num"], ["입력 토큰", r => number(r.inputTokens), "num"], ["캐시된 입력", r => number(r.cachedTokens), "num"], ["출력 토큰", r => number(r.outputTokens), "num"]], data.models, "이 기간에 호출한 기록이 없어요.")),
    card("분야별 현황", table([["분야", r => r.name], ["주제", r => number(r.topics), "num"], ["공개된 레터", r => number(r.letters), "num"], ["누적 발송", r => number(r.sent), "num"]], data.categories))];
}

// ---- 회원 ----
const memberFilter = { email: "", state: "", page: 0 };
async function members(id) {
  if (id) return member(id);
  const data = await api("/members/search", "POST", memberFilter);
  const search = el("input", { type: "search", placeholder: "이메일로 찾기", "aria-label": "이메일로 찾기", value: memberFilter.email });
  const state = el("select", { "aria-label": "구독 상태", onchange: () => apply() }, [["", "모든 상태"], ["ACTIVE", "구독 중"], ["PAUSED", "일시정지"], ["NONE", "구독 안 함"], ["BLOCKED", "수신 차단"]].map(([value, text]) => el("option", { value, selected: value === memberFilter.state }, text)));
  const apply = () => { Object.assign(memberFilter, { email: search.value, state: state.value, page: 0 }); render(); };
  search.addEventListener("keydown", event => { if (event.key === "Enter") apply(); });
  return [head("회원"), card(null, el("div", { class: "toolbar" }, search, state, button("찾기", apply)),
    table([["이메일", r => link(`#members/${r.id}`, r.email)], ["상태", r => [badge("member", r.status) || el("span", { class: "badge" }, "구독 안 함"), " ", badge("block", r.blockReason)], "nowrap"], ["요일", r => weekdays(r.weekdays), "nowrap"],
      ["받은 레터", r => number(r.received), "num"], ["마지막 발송", r => when(r.lastSentAt), "nowrap"], ["가입", r => when(r.createdAt), "nowrap"]], data.items, "조건에 맞는 회원이 없어요."),
    pager(data, page => { memberFilter.page = page; render(); }))];
}
async function member(id) {
  const m = await api(`/members/${id}`), path = `/members/${id}`, actions = [];
  if (m.status === "ACTIVE") actions.push(button("구독 일시정지", () => ask({ title: "구독을 일시정지할까요?", text: "재개할 때까지 레터를 보내지 않아요. 학습 진도는 그대로 남아요.", confirm: "일시정지", send: () => api(`${path}/pause`, "POST"), done: "구독을 일시정지했어요." })));
  if (m.status === "PAUSED") actions.push(button("구독 재개", () => ask({ title: "구독을 재개할까요?", text: "회원이 직접 멈춘 구독일 수 있어요. 본인이 다시 받겠다고 요청한 경우에만 재개해 주세요.", confirm: "재개", send: () => api(`${path}/resume`, "POST"), done: "구독을 재개했어요." })));
  if (m.status) actions.push(button("요일 변경", () => ask({ title: "받는 요일을 바꿀까요?", text: "1일부터 3일까지 고를 수 있어요.", confirm: "저장", fields: [el("fieldset", { class: "weekday-picker" }, Object.entries(DAYS).map(([day, name]) => el("label", {}, el("input", { type: "checkbox", name: "weekdays", value: day, checked: m.weekdays?.split(",").includes(day) }), name)))],
    send: form => api(`${path}/weekdays`, "PUT", { weekdays: form.getAll("weekdays") }), done: "요일을 바꿨어요." })));
  if (m.blockReason && m.blockReason !== "COMPLAINED") actions.push(button("수신 차단 해제", () => ask({ title: "수신 차단을 풀까요?", text: "주소가 정상인지 먼저 확인해 주세요. Resend 대시보드의 차단 목록에서도 따로 풀어야 하며, 구독은 정지 상태로 남아요.", confirm: "차단 해제", send: () => api(`${path}/unblock`, "POST"), done: "차단을 풀었어요. 필요하면 구독을 재개해 주세요." })));
  if (!m.admin) actions.push(button("회원 삭제", () => ask({ title: "회원을 삭제할까요?", text: "계정, 구독, 학습 진도, 발송 기록을 모두 삭제해요. 되돌릴 수 없어요.", danger: true, confirm: "영구 삭제", fields: [field(`확인을 위해 ${m.email}을 입력해 주세요.`, "email", { autocomplete: "off", required: true })],
    send: async form => { await api(path, "DELETE", { email: form.get("email") }); location.hash = "#members"; }, done: "회원을 삭제했어요." }), "danger-button"));
  return [link("#members", "← 회원 목록"), head(m.email, actions),
    el("div", { class: "grid" },
      card("계정", facts([["가입", when(m.createdAt)], ["이메일 인증", when(m.emailVerifiedAt)], ["개인정보 동의", `${m.privacyVersion || "–"} · ${when(m.privacyConsentedAt)}`], ["수신 차단", badge("block", m.blockReason) || "없음"], ["관리자", m.admin ? "예" : "아니요"]])),
      card("구독", m.status ? facts([["상태", badge("member", m.status)], ["요일", weekdays(m.weekdays)], ["구독 시작", when(m.subscribedAt)], ["설정 변경", when(m.scheduleChangedAt)], ["마지막 발송 회차", when(m.lastDeliverySlot)], ["수신 동의", `${m.consentVersion || "–"} · ${when(m.consentedAt)}`]]) : el("p", { class: "note" }, "아직 구독하지 않았어요."))),
    card(`발송 기록 ${number(m.deliveries.length)}건`, deliveryTable(m.deliveries, false))];
}

// ---- 주제·레터 ----
async function topics(id, params) {
  if (id) return topic(id);
  const query = { q: params.get("q") || "", status: params.get("status") || "", category: params.get("category") || "", page: params.get("page") || 0 };
  const data = await api(`/topics?${new URLSearchParams(query)}`);
  const go = changes => { location.hash = `#topics?${new URLSearchParams({ ...query, page: 0, ...changes })}`; };
  const search = el("input", { type: "search", placeholder: "질문으로 찾기", "aria-label": "질문으로 찾기", value: query.q });
  search.addEventListener("keydown", event => { if (event.key === "Enter") go({ q: search.value }); });
  const options = (current, all, values) => [el("option", { value: "" }, all), ...values.map(([value, text]) => el("option", { value, selected: value === current }, text))];
  const add = () => ask({ title: "주제 추가", confirm: "추가", text: "새 주제는 생성 대기 상태로 들어가고, 순서가 되면 자동으로 레터를 만들어요.",
    fields: [field("질문", "question", { required: true, maxlength: 500 }), field("분야", "category", { required: true, maxlength: 100, list: "categories" }), el("datalist", { id: "categories" }, data.categories.map(value => el("option", { value }))),
      field("순서 (비워 두면 맨 뒤)", "sortOrder", { type: "number", min: 1 }), field("공식 출처 주소 (한 줄에 하나, 1–3개)", "sources", { rows: 3, required: true })],
    send: form => api("/topics", "POST", { question: form.get("question"), category: form.get("category"), sortOrder: form.get("sortOrder") ? Number(form.get("sortOrder")) : null, sources: form.get("sources").split("\n").map(s => s.trim()).filter(Boolean) }), done: "주제를 추가했어요." });
  return [head("주제·레터", button("주제 추가", add, "")), card(null,
    el("div", { class: "toolbar" }, search, el("select", { "aria-label": "상태", onchange: e => go({ status: e.target.value }) }, options(query.status, "모든 상태", Object.entries(LABELS.topic).map(([k, v]) => [k, v[0]]))),
      el("select", { "aria-label": "분야", onchange: e => go({ category: e.target.value }) }, options(query.category, "모든 분야", data.categories.map(c => [c, c]))), button("찾기", () => go({ q: search.value }))),
    table([["순서", r => number(r.sortOrder), "num"], ["질문", r => link(`#topics/${r.id}`, r.question), "text"], ["분야", r => r.category], ["상태", r => badge("topic", r.status), "nowrap"],
      ["생성 작업", r => r.jobStatus && r.jobStatus !== "SUCCEEDED" ? [badge("job", r.jobStatus), " ", el("span", { class: "muted" }, r.failureCode || "")] : "–"], ["수정본", r => r.revision ?? "–", "num"], ["보낸 수", r => number(r.sent), "num"]], data.items, "조건에 맞는 주제가 없어요."),
    pager(data, page => go({ page })))];
}
async function topic(id) {
  const t = await api(`/topics/${id}`), path = `/topics/${id}`, latest = t.revisions[0], actions = [];
  if (!t.letterId && t.status !== "ARCHIVED") actions.push(button("지금 생성", () => ask({ title: "레터를 지금 생성할까요?", text: "남은 대기 시간을 없애고 바로 한 번 시도해요. OpenAI를 쓰는 서버에서는 호출 비용이 들고, 하루 호출 상한은 그대로 지켜요.", confirm: "생성 시작", send: () => api(`${path}/generate`, "POST"), done: "생성을 시작했어요. 몇 분 뒤 새로고침해 주세요." }), ""));
  if (t.letterStatus === "ACTIVE") actions.push(button("레터 수정", () => edit(t)));
  if (t.status !== "ARCHIVED") actions.push(
    button("순서 변경", () => ask({ title: "순서를 바꿀까요?", text: "아직 이 레터를 받지 않은 회원부터 새 순서를 적용해요.", confirm: "저장", fields: [field("새 순서", "sortOrder", { type: "number", min: 1, required: true, value: t.sortOrder })], send: form => api(`${path}/order`, "PUT", { sortOrder: Number(form.get("sortOrder")) }), done: "순서를 바꿨어요." })),
    button("내리기", () => ask({ title: "이 주제를 내릴까요?", text: "앞으로 생성하거나 보내지 않고, 이미 받은 회원의 지난 레터에서도 사라져요. 다시 올리는 기능은 없어요.", danger: true, confirm: "내리기", send: () => api(`${path}/archive`, "POST"), done: "주제를 내렸어요." }), "danger-button"));
  const raw = (title, value) => value && el("details", {}, el("summary", {}, title), el("pre", { class: "raw" }, JSON.stringify(value, null, 2)));
  return [link("#topics", "← 주제 목록"), head(t.question, button("새로고침", render), actions),
    el("div", { class: "grid" },
      card("주제", facts([["상태", badge("topic", t.status)], ["분야", t.category], ["순서", number(t.sortOrder)], ["공개", when(t.publishedAt)], ["보낸 수", `${number(t.sent)}건 · 미완료 ${number(t.unsent)}건`], ["출처", el("div", {}, t.sources.map(url => el("div", {}, el("a", { href: url, target: "_blank", rel: "noopener noreferrer" }, url))))]])),
      card("생성 작업", t.job ? facts([["상태", badge("job", t.job.status)], ["진행", `${t.job.cycle}번째 묶음 · ${t.job.attemptCount}번 시도`], ["마지막 시작", when(t.job.startedAt)], ["다음 시도", when(t.job.retryAt)], ["마지막 실패", t.job.failureCode ? `${t.job.failureStage} / ${t.job.failureCode}` : "없음"]]) : el("p", { class: "note" }, "생성 작업 기록이 없어요."))),
    t.attempts.length > 0 && card("생성 시도", t.attempts.map(a => el("div", {}, el("h3", {}, `${a.cycle}번째 묶음 ${a.attempt}번째 시도 `, badge("attempt", a.status)), el("p", { class: "note" }, `${when(a.startedAt)} → ${when(a.completedAt)}${a.failureCode ? ` · ${a.failureStage} / ${a.failureCode}` : ""}`),
      table([["단계", c => ROLES[c.role] || c.role], ["모델", c => c.actualModel || c.requestedModel], ["프롬프트", c => c.promptVersion], ["상태", c => c.failureCode || c.status], ["입력", c => number(c.inputTokens), "num"], ["출력", c => number(c.outputTokens), "num"]], t.calls.filter(c => c.attemptId === a.id), "LLM 호출 전에 끝났어요."),
      raw("조사 결과", a.research), raw("초안", a.draft), raw("검수 결과", a.review), raw("규칙 검사", a.ruleIssues)))),
    latest && card(latest.title, el("p", { class: "note" }, `수정본 ${latest.revision} · ${when(latest.createdAt)}`), letterBody(latest.html)),
    t.revisions.slice(1).map(r => el("section", { class: "card" }, el("details", {}, el("summary", {}, `이전 수정본 ${r.revision} · ${when(r.createdAt)}`), el("h2", {}, r.title), letterBody(r.html))))];
}
let editing = false;
function edit(t) {
  const latest = t.revisions[0], title = el("input", { class: "title-input", "aria-label": "제목", maxlength: 500, value: latest.title }), content = el("textarea", { "aria-label": "본문 Markdown", value: latest.contentMarkdown });
  const preview = letterBody(latest.html); let timer, sequence = 0;
  content.addEventListener("input", () => { clearTimeout(timer); timer = setTimeout(async () => {
    const current = ++sequence;
    try { const { html } = await api("/preview", "POST", { markdown: content.value }); if (current === sequence) preview.replaceChildren(...letterBody(html).childNodes); }
    catch (error) { if (!gate(error)) notify(error.message, true); }
  }, 500); });
  const changed = () => title.value !== latest.title || content.value !== latest.contentMarkdown;
  const save = button("저장", async () => {
    save.disabled = true;
    try { const result = await api(`/topics/${t.id}/revisions`, "POST", { baseRevision: latest.revision, title: title.value, markdown: content.value }); editing = false; notify(`저장했어요. (수정본 ${result.revision})`); await render(); }
    catch (error) { if (!gate(error)) notify(error.message, true); } finally { save.disabled = false; }
  }, "");
  editing = changed;
  main.replaceChildren(head("레터 수정", button("취소", () => { if (!changed() || confirm("고친 내용을 버릴까요?")) { editing = false; render(); } }), save),
    el("p", { class: "note" }, "저장하면 새 수정본이 생기고, 앞으로 보내는 메일과 모든 회원의 지난 레터에 적용돼요. 이미 보냈거나 발송을 시작한 메일은 이전 내용을 유지해요."),
    card(null, el("div", { class: "toolbar" }, title), el("div", { class: "editor" }, content, preview)));
  title.focus();
}

// ---- 발송 ----
function deliveryTable(items, withMember = true) {
  return table([["예정", r => when(r.scheduledAt), "nowrap"], ...(withMember ? [["회원", r => link(`#members/${r.userId}`, r.email)]] : []), ["레터", r => link(`#topics/${r.topicId}`, r.title), "text"],
    ["상태", r => [badge("delivery", r.status), " ", r.status !== "SENT" && badge("hold", r.failureKind)], "nowrap"], ["조작", r => r.status === "SENT" || r.status === "PROCESSING" ? "–" : button("다시 보내기", () => ask({ title: "이 레터를 다시 보낼까요?", confirm: "다시 보내기",
      text: r.failureKind === "UNKNOWN" || r.failureKind === "REVIEW" ? "이전 요청의 결과를 몰라요. 첫 요청 후 23시간이 지났다면 메일이 두 번 갈 수 있어요." : "회원에게 메일을 바로 보내요.",
      send: () => api(`/deliveries/${r.id}/resend`, "POST"), done: result => result.status === "SENT" ? "메일을 보냈어요." : `아직 보내지 못했어요. 현재 상태: ${LABELS.hold[result.failureKind]?.[0] || LABELS.delivery[result.status]?.[0] || result.status}` }))],
    ["전달 결과", r => r.status === "SENT" ? badge("outcome", r.outcome) : "–", "nowrap"], ["시도", r => number(r.attemptCount), "num"],
    ["상세", r => r.status === "SENT" ? when(r.sentAt) : [r.failureCode || "", r.retryAt && ` 다음 시도 ${when(r.retryAt)}`], "muted"]], items, "발송 기록이 없어요.");
}
async function deliveries(_, params) {
  const state = params.get("state") || "", page = params.get("page") || 0, data = await api(`/deliveries?${new URLSearchParams({ state, page })}`);
  const select = el("select", { "aria-label": "발송 상태", onchange: e => { location.hash = `#deliveries?state=${e.target.value}`; } }, [["", "모든 발송"], ["WAITING", "보내기 전·재시도 중"], ["HELD", "멈춘 발송"], ["SENT", "보낸 레터"], ["UNDELIVERED", "반송·전달 실패"]].map(([value, text]) => el("option", { value, selected: value === state }, text)));
  return [head("발송", select), card(null, deliveryTable(data.items), pager(data, next => { location.hash = `#deliveries?${new URLSearchParams({ state, page: next })}`; }))];
}

// ---- 예약 작업 ----
function runTable(items, empty) {
  return table([["예정", r => when(r.slotAt), "nowrap"], ["작업", r => KINDS[r.kind], "nowrap"], ["상태", r => badge("run", r.status), "nowrap"], ["결과", r => RESULTS[r.resultCode] || r.resultCode || "–"], ["시작", r => when(r.startedAt), "nowrap"], ["끝", r => when(r.finishedAt), "nowrap"],
    ["대상", r => r.kind === "DELIVERY" ? `${number(r.targets)}명 중 접수 ${number(r.accepted)} · 실패 ${number(r.failed)} · 건너뜀·이월 ${number(r.other)} · 남음 ${number(r.pending)}` : r.topicId ? link(`#topics/${r.topicId}`, r.question) : "–", "text"]], items, empty);
}
async function jobs() {
  const items = await api("/runs");
  const start = kind => button(`오늘 ${KINDS[kind]} 시작`, () => ask({ title: `오늘 ${KINDS[kind]} 작업을 시작할까요?`, confirm: "시작",
    text: kind === "DELIVERY" ? "08:00에 앱이 꺼져 있어 시작하지 못한 날에만 쓸 수 있어요. 오늘이 받는 요일인 구독자 모두에게 메일을 보내요." : "02:00에 시작하지 못한 날에만 쓸 수 있어요. 맨 앞 주제의 레터를 만들어요.",
    send: () => api(`/jobs/${kind}/start`, "POST"), done: "작업을 시작했어요. 잠시 후 새로고침해 주세요." }));
  return [head("예약 작업", button("새로고침", render), start("GENERATION"), start("DELIVERY")), card(null, runTable(items, "아직 실행한 작업이 없어요."))];
}

// ---- 설정·기록 ----
async function settings() {
  const data = await api("/settings");
  const change = (key, value, done) => api(`/settings/${key}`, "PUT", { value }).then(() => done);
  return [head("설정"),
    card("자동 작업", data.switches.map(s => el("div", { class: "setting-row" }, el("div", {}, el("strong", {}, SETTINGS[s.key][0]), el("p", {}, SETTINGS[s.key][1], !s.allowed && " 서버 환경변수로 꺼져 있어 여기서는 켤 수 없어요.")),
      el("div", { class: "actions" }, switchState(s), s.paused ? button("재개", () => run(() => change(s.key, null), `${SETTINGS[s.key][0]}을 재개했어요.`), "") : button("일시정지", () => ask({ title: `${SETTINGS[s.key][0]}을 멈출까요?`, text: SETTINGS[s.key][1], confirm: "일시정지", send: () => change(s.key, 1), done: "일시정지했어요." }), "plain", { disabled: !s.allowed }))))),
    card("한도", data.limits.map(l => {
      const input = el("input", { type: "number", min: 1, value: l.value, "aria-label": SETTINGS[l.key][0] });
      return el("div", { class: "setting-row" }, el("div", {}, el("strong", {}, SETTINGS[l.key][0]), el("p", {}, `${SETTINGS[l.key][1]} 서버 기본값은 ${number(l.fallback)}이에요.`)),
        el("div", { class: "actions" }, input, button("저장", () => input.value ? run(() => change(l.key, Number(input.value)), "저장했어요.") : notify("값을 입력해 주세요.", true), ""), l.overridden && button("기본값으로", () => run(() => change(l.key, null), "기본값으로 되돌렸어요."))));
    })),
    card("서버 설정", el("p", { class: "note" }, "환경변수로 정한 값이에요. 바꾸려면 서버의 .env.production을 고치고 앱을 다시 시작해 주세요."), facts(Object.entries(data.server).map(([name, value]) => [name, value === "" ? "–" : value])))];
}
async function audit(_, params) {
  const data = await api(`/audit?page=${params.get("page") || 0}`);
  const target = r => !r.targetId ? "–" : r.action.startsWith("MEMBER") ? link(`#members/${r.targetId}`, "회원 보기") : /^(TOPIC|LETTER)/.test(r.action) ? link(`#topics/${r.targetId}`, "주제 보기") : r.targetId;
  return [head("조작 기록"), el("p", { class: "note" }, "관리자가 바꾼 내용을 1년 동안 보관해요. 외부 호출이 있는 조작은 요청한 시점에 기록해요."), card(null,
    table([["시각", r => when(r.createdAt), "nowrap"], ["관리자", r => r.admin || "탈퇴한 관리자"], ["조작", r => ACTIONS[r.action] || r.action, "nowrap"], ["대상", target], ["내용", r => r.detail || "–", "text"]], data.items, "아직 조작 기록이 없어요."),
    pager(data, page => { location.hash = `#audit?page=${page}`; }))];
}

// ---- 화면 전환 ----
const VIEWS = { overview, stats, members, topics, deliveries, jobs, settings, audit };
let rendering = 0;
async function render() {
  const current = ++rendering, [path, search] = location.hash.slice(1).split("?"), [name, id] = path.split("/");
  const view = VIEWS[name] ? name : "overview";
  for (const anchor of nav.children) anchor.hash === `#${view}` ? anchor.setAttribute("aria-current", "page") : anchor.removeAttribute("aria-current");
  main.setAttribute("aria-busy", "true");
  try {
    const content = await VIEWS[view](id, new URLSearchParams(search));
    if (current !== rendering) return;
    nav.hidden = false;
    main.replaceChildren(...content.flat(Infinity).filter(node => node instanceof Node));
    document.title = `${main.querySelector("h1").textContent} · CSLetter 관리자`;
  } catch (error) {
    if (current !== rendering || gate(error)) return;
    main.replaceChildren(card("화면을 불러오지 못했어요.", el("p", { class: "note" }, error instanceof ApiError ? error.message : "네트워크 연결을 확인해 주세요."), button("다시 시도", render)));
  } finally { if (current === rendering) main.removeAttribute("aria-busy"); }
}
let lastHash = location.hash;
addEventListener("hashchange", () => {
  if (location.hash === lastHash) return;
  if (editing && editing() && !confirm("고친 내용을 버릴까요?")) { history.replaceState(null, "", lastHash || "#overview"); return; }
  editing = false; lastHash = location.hash; scrollTo(0, 0); render();
});
addEventListener("beforeunload", event => { if (editing && editing()) event.preventDefault(); });
document.getElementById("skip").addEventListener("click", event => { event.preventDefault(); main.focus(); });
render();
