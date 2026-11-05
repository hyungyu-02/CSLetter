"use strict";
fetch("/api/public/service-info").then(r => { if (!r.ok) throw new Error(); return r.json(); }).then(info => {
  document.getElementById("operator").textContent = `운영자: ${info.operator}`;
  const link = document.getElementById("contact"); link.textContent = info.contact; link.href = "mailto:" + info.contact;
}).catch(() => { document.getElementById("operator").textContent = "운영자 정보를 불러오지 못했습니다. 잠시 후 다시 접속해 주세요."; });
