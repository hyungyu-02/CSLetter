"use strict";
let busy=false;
async function request(path,method="POST") {
  if(busy)return;
  busy=true;document.getElementById("summary").textContent="";document.getElementById("result").textContent="";document.getElementById("content").hidden=true;document.getElementById("content-title").hidden=true;document.querySelectorAll("button,input").forEach(el=>el.disabled=true);
  try {
    const headers={};
    if(method!=="GET") {const res=await fetch("/api/auth/csrf",{credentials:"same-origin"});if(!res.ok)throw new Error("로그인 상태를 확인하세요.");const csrf=await res.json();headers[csrf.headerName]=csrf.token;}
    const response=await fetch(path,{method,headers,credentials:"same-origin"});const data=await response.json();
    if(!response.ok)throw new Error(data.code??"요청 실패");
    document.getElementById("message").textContent="결과를 확인하세요. WAITING/DEFERRED는 retry_at 이후 다시 실행할 수 있습니다.";
    document.getElementById("result").textContent=JSON.stringify(data,null,2);
    if(Array.isArray(data)&&data.length)document.getElementById("topic").value=data[0];
    if(data.topicId)document.getElementById("topic").value=data.topicId;
    document.getElementById("summary").textContent=data.job ? "생성 상태: "+data.job.status+" · 시도 횟수: "+(data.job.attempt_count??0) : data.revision ? "발행 Revision: "+data.revision : "개발 Topic이 준비되었습니다.";
    document.getElementById("content-title").hidden=!data.content_markdown;
    document.getElementById("content").hidden=!data.content_markdown;
    document.getElementById("content-title").textContent=data.title??"";
    document.getElementById("content").textContent=data.content_markdown??"";
  }catch(error){document.getElementById("message").textContent=error.message;}
  finally {busy=false;document.querySelectorAll("button,input").forEach(el=>el.disabled=false);}
}
const topicPath=()=>"/api/dev/generation/topics/"+encodeURIComponent(document.getElementById("topic").value.trim());
document.getElementById("fixture").addEventListener("click",()=>request("/api/dev/generation/fixture"));
document.getElementById("next").addEventListener("click",()=>request("/api/dev/generation/next"));
document.getElementById("topic-form").addEventListener("submit",event=>{event.preventDefault();request(topicPath());});
document.getElementById("status").addEventListener("click",()=>request(topicPath(),"GET"));
document.getElementById("revision").addEventListener("click",()=>request(topicPath()+"/revision","GET"));
