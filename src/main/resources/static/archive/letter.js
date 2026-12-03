"use strict";
const message = document.getElementById("status");
const dateFormat = new Intl.DateTimeFormat("ko-KR", { year: "numeric", month: "long", day: "numeric", weekday: "long", timeZone: "Asia/Seoul" });
const id = new URLSearchParams(location.search).get("id") || "";

function fail(text) { message.textContent = text; message.dataset.tone = "error"; }
function link(element, letterId) {
  if (!letterId) return;
  element.href = `/archive/letter.html?id=${encodeURIComponent(letterId)}`;
  element.hidden = false;
}

if (!/^[0-9a-f-]{36}$/i.test(id)) fail("레터 주소가 올바르지 않아요. 목록에서 다시 골라 주세요.");
else fetch(`/api/me/letters/${encodeURIComponent(id)}`, { headers: { Accept: "application/json" } }).then(async response => {
  if (response.status === 401) {
    message.textContent = "로그인하면 받은 레터를 다시 볼 수 있어요.";
    document.getElementById("login").hidden = false;
    return;
  }
  if (response.status === 404 || response.status === 400) { fail("받은 레터 중에서 찾을 수 없어요. 목록에서 다시 골라 주세요."); return; }
  if (!response.ok) throw new Error();
  const letter = await response.json();
  document.title = `${letter.title} · CSLetter`;
  document.getElementById("meta").textContent = `${letter.category} · #${letter.number} / ${letter.total}`;
  document.getElementById("title").textContent = letter.title;
  document.getElementById("date").textContent = `${dateFormat.format(new Date(letter.sentAt))}에 받은 레터`;
  // 서버가 허용 목록(jsoup Safelist)으로 정제한 HTML입니다. 이메일 본문과 같은 규칙을 씁니다.
  const body = new DOMParser().parseFromString(letter.html, "text/html").body;
  for (const anchor of body.querySelectorAll("a")) { anchor.target = "_blank"; anchor.rel = "noopener noreferrer"; }
  document.getElementById("body").replaceChildren(...body.childNodes);
  link(document.getElementById("previous"), letter.previousLetterId);
  link(document.getElementById("next"), letter.nextLetterId);
  message.textContent = "";
  document.getElementById("letter").hidden = false;
  document.getElementById("pager").hidden = !(letter.previousLetterId || letter.nextLetterId);
}).catch(() => fail("레터를 불러오지 못했어요. 잠시 후 새로고침해 주세요."));
