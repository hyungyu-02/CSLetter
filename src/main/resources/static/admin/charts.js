"use strict";
// 외부 라이브러리 없이 SVG로 그립니다. CSP가 인라인 style 속성을 막으므로 색은 클래스로 지정합니다.
const Charts = (() => {
  const SVG = "http://www.w3.org/2000/svg", WIDTH = 560, HEIGHT = 190, LEFT = 44, TOP = 14, BOTTOM = 24;
  const format = value => Number(value).toLocaleString("ko-KR");
  const compact = value => value >= 10000 ? new Intl.NumberFormat("ko-KR", { notation: "compact", maximumFractionDigits: 1 }).format(value) : format(value);
  function svg(name, attributes, text) {
    const node = document.createElementNS(SVG, name);
    for (const [key, value] of Object.entries(attributes)) node.setAttribute(key, value);
    if (text !== undefined) node.textContent = text;
    return node;
  }
  function html(name, className, text) {
    const node = document.createElement(name);
    if (className) node.className = className;
    if (text !== undefined) node.textContent = text;
    return node;
  }
  function axisStep(maximum) {
    const rough = Math.max(1, maximum / 4), power = 10 ** Math.floor(Math.log10(rough));
    return [1, 2, 5, 10].map(m => m * power).find(step => step >= rough);
  }
  // 위쪽만 둥근 막대
  function column(x, y, width, height, round) {
    const r = round ? Math.min(4, width / 2, height) : 0;
    return `M${x},${y + height}V${y + r}Q${x},${y} ${x + r},${y}H${x + width - r}Q${x + width},${y} ${x + width},${y + r}V${y + height}Z`;
  }

  /** rows: [{day, ...}], series: [{key, name}] 최대 2개(쌓기). */
  function daily(title, rows, series) {
    const total = row => series.reduce((sum, s) => sum + Number(row[s.key]), 0);
    const step = axisStep(Math.max(...rows.map(total))), top = Math.max(step, Math.ceil(Math.max(...rows.map(total)) / step) * step);
    const plot = HEIGHT - TOP - BOTTOM, band = (WIDTH - LEFT) / rows.length, bar = Math.min(24, Math.max(1, band - 2));
    const y = value => TOP + plot * (1 - value / top);
    const sum = rows.reduce((value, row) => value + total(row), 0);
    const chart = html("div", "chart"), root = svg("svg", { viewBox: `0 0 ${WIDTH} ${HEIGHT}`, role: "img", "aria-label": `${title}: ${rows.length}일 합계 ${format(sum)}` });
    for (let value = 0; value <= top; value += step) {
      root.append(svg("line", { class: "gridline", x1: LEFT, x2: WIDTH, y1: y(value), y2: y(value) }),
        svg("text", { x: LEFT - 8, y: y(value) + 4, "text-anchor": "end" }, compact(value)));
    }
    const tooltip = html("div", "tooltip"); tooltip.hidden = true;
    const labelEvery = Math.ceil(rows.length / 6);
    rows.forEach((row, index) => {
      const x = LEFT + band * index + (band - bar) / 2;
      let base = 0;
      const visible = series.filter(s => Number(row[s.key]) > 0);
      visible.forEach((s, order) => {
        const value = Number(row[s.key]), gap = order > 0 ? 2 : 0;
        const height = Math.max(1, y(base) - y(base + value) - gap);
        root.append(svg("path", { class: `s${series.indexOf(s) + 1}`, d: column(x, y(base) - gap - height, bar, height, order === visible.length - 1) }));
        base += value;
      });
      if (index % labelEvery === 0) root.append(svg("text", { x: x + bar / 2, y: HEIGHT - 6, "text-anchor": index === 0 ? "start" : "middle" }, row.day.slice(5).replace("-", ".")));
      const hit = svg("rect", { class: "hit", x: LEFT + band * index, y: TOP, width: band, height: plot });
      const show = () => {
        tooltip.replaceChildren(html("strong", "", row.day), ...series.map(s => html("div", "", `${s.name} ${format(row[s.key])}`)));
        tooltip.hidden = false;
        const share = (LEFT + band * (index + .5)) / WIDTH;
        tooltip.style.left = `${Math.min(88, Math.max(12, share * 100))}%`;
      };
      hit.addEventListener("pointerenter", show);
      hit.addEventListener("pointerleave", () => { tooltip.hidden = true; });
      root.append(hit);
    });
    chart.append(root, tooltip);
    const card = html("section", "card");
    card.append(html("h2", "", title));
    if (series.length > 1) {
      const legend = html("div", "legend");
      series.forEach((s, index) => { const item = html("span"); item.append(html("i", `k${index + 1}`), s.name); legend.append(item); });
      card.append(legend);
    }
    card.append(html("p", "note", `${rows.length}일 합계 ${series.map(s => `${series.length > 1 ? s.name + " " : ""}${format(rows.reduce((v, row) => v + Number(row[s.key]), 0))}`).join(" · ")}`), chart);
    const details = html("details"), table = html("table", "data"), head = html("tr");
    head.append(html("th", "", "날짜"), ...series.map(s => html("th", "num", s.name)));
    table.append(head, ...[...rows].reverse().map(row => { const tr = html("tr"); tr.append(html("td", "", row.day), ...series.map(s => html("td", "num", format(row[s.key])))); return tr; }));
    details.append(html("summary", "", "표로 보기"), table);
    card.append(details);
    return card;
  }

  /** 가로 막대. 값이 모두 막대 옆에 적혀 있어 별도 표가 필요 없습니다. */
  function bars(title, rows, label = name => name, note) {
    const card = html("section", "card"); card.append(html("h2", "", title));
    if (note) card.append(html("p", "note", note));
    if (!rows.length) { card.append(html("p", "note", "아직 기록이 없어요.")); return card; }
    const maximum = Math.max(1, ...rows.map(row => Number(row.count))), list = html("div", "bars");
    for (const row of rows) {
      const track = html("span", "bar-track"), fill = html("i"); fill.style.width = `${Number(row.count) / maximum * 100}%`; track.append(fill);
      list.append(html("span", "", label(row.name)), track, html("span", "", format(row.count)));
    }
    card.append(list);
    return card;
  }
  return { daily, bars };
})();
