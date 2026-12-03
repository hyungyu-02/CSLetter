"use strict";
const list = document.getElementById("letters"), message = document.getElementById("status"),
  filter = document.getElementById("filter"), count = document.getElementById("count");
const dateFormat = new Intl.DateTimeFormat("ko-KR", { year: "numeric", month: "long", day: "numeric", timeZone: "Asia/Seoul" });
let letters = [];

function render() {
  const category = filter.value;
  const shown = category ? letters.filter(letter => letter.category === category) : letters;
  list.replaceChildren(...shown.map(letter => {
    const item = document.createElement("li"), link = document.createElement("a");
    link.href = `/archive/letter.html?id=${encodeURIComponent(letter.letterId)}`;
    const number = document.createElement("span"); number.className = "letter-number"; number.textContent = `#${letter.number}`;
    const title = document.createElement("span"); title.className = "letter-title"; title.textContent = letter.title;
    const meta = document.createElement("span"); meta.className = "letter-meta";
    meta.textContent = `${letter.category} · ${dateFormat.format(new Date(letter.sentAt))}`;
    link.append(number, title, meta); item.append(link); return item;
  }));
  count.textContent = letters.length ? `${shown.length}통` : "";
}

fetch("/api/me/letters", { headers: { Accept: "application/json" } }).then(async response => {
  if (response.status === 401) {
    message.textContent = "로그인하면 지금까지 받은 레터를 다시 볼 수 있어요.";
    document.getElementById("login").hidden = false;
    filter.hidden = true; document.querySelector("label[for=filter]").hidden = true;
    return;
  }
  if (!response.ok) throw new Error();
  letters = await response.json();
  if (!letters.length) {
    message.textContent = "";
    const empty = document.createElement("li"); empty.className = "empty-state";
    empty.textContent = "아직 받은 레터가 없어요. 구독한 요일 아침에 첫 레터가 도착하면 여기에 모여요.";
    list.replaceChildren(empty);
    filter.hidden = true; document.querySelector("label[for=filter]").hidden = true;
    return;
  }
  for (const category of [...new Set(letters.map(letter => letter.category))].sort((a, b) => a.localeCompare(b, "ko"))) {
    const option = document.createElement("option"); option.value = category; option.textContent = category; filter.append(option);
  }
  filter.disabled = false;
  message.textContent = "";
  render();
}).catch(() => { message.textContent = "레터를 불러오지 못했어요. 잠시 후 새로고침해 주세요."; message.dataset.tone = "error"; });

filter.addEventListener("change", render);
