(() => {
  'use strict';
  let generation = 0, active = null;
  const element = (tag, cls, text) => {
    const n = document.createElement(tag); if (cls) n.className = cls;
    if (text !== undefined) n.textContent = text; return n;
  };
  function reset() {
    generation++; if (active) active.abort(); active = null;
    document.getElementById('moogle-ai-overview')?.remove();
  }
  function safeLink(value) {
    try { const u = new URL(value); return ['http:', 'https:'].includes(u.protocol) && !u.username && !u.password ? u : null; } catch { return null; }
  }
  function panel(anchor) {
    const p = element('section', 'moogle-ai'); p.id = 'moogle-ai-overview';
    p.setAttribute('aria-label', 'AI 智慧摘要');
    p.append(element('h2', 'moogle-ai-title', '✦ AI Overview · 智慧摘要'));
    anchor.before(p); return p;
  }
  function render(p, data) {
    const sources = new Map((data.sources || []).map(s => [s.id, s]));
    if (!Array.isArray(data.sections) || !data.sections.length) throw Error('invalid');
    const content = element('div', 'moogle-ai-content');
    const sections = data.sections.map(section => {
      const block = element('section', 'moogle-ai-section');
      block.append(element('h3', '', section.heading));
      const list = element('ul');
      for (const item of section.items) {
        const li = element('li', '', item.text);
        for (const id of item.sourceIds) {
          const s = sources.get(id), url = safeLink(s?.url); if (!url) continue;
          const link = element('a', 'moogle-ai-cite', '[' + id + ']');
          link.href = url.href; link.target = '_blank'; link.rel = 'noopener noreferrer';
          link.title = s.title; link.setAttribute('aria-label', '來源 ' + id + ': ' + s.title); li.append(' ', link);
        }
        list.append(li);
      }
      block.append(list); return block;
    });
    content.append(sections[0]);
    const more = element('div'); more.id = 'moogle-ai-more'; more.hidden = true;
    more.append(...sections.slice(1)); content.append(more);
    p.append(content);
    if (sections.length > 1) {
      const button = element('button', 'moogle-ai-toggle', '顯示更多 ⌄'); button.type = 'button';
      button.setAttribute('aria-controls', more.id); button.setAttribute('aria-expanded', 'false');
      button.addEventListener('click', () => { more.hidden = !more.hidden; button.setAttribute('aria-expanded', String(!more.hidden)); button.textContent = more.hidden ? '顯示更多 ⌄' : '收合摘要 ⌃'; }); p.append(button);
    }
    const links = element('div', 'moogle-ai-sources');
    for (const s of sources.values()) {
      const url = safeLink(s.url); if (!url) continue;
      const a = element('a', '', '[' + s.id + '] ' + s.title); a.href = url.href; a.target = '_blank'; a.rel = 'noopener noreferrer'; links.append(a);
    }
    p.append(links, element('p', 'moogle-ai-note', 'AI 根據搜尋摘要整理，可能有誤，請查閱原始來源。'));
  }
  async function start(query, results, anchor) {
    reset(); const token = generation;
    if (!anchor || !Array.isArray(results) || !results.length) return;
    const controller = new AbortController(); active = controller;
    let p = null; const timer = setTimeout(() => controller.abort(), 125000);
    try {
      const config = await fetch('/api/ai/overview', {signal: controller.signal});
      if (!config.ok || !(await config.json()).enabled || token !== generation) return;
      p = panel(anchor); const loading = element('p', 'moogle-ai-loading', '正在整理搜尋來源…'); loading.setAttribute('role', 'status'); p.append(loading);
      const rows = results.slice(0, 5).map(r => ({title: String(r.title || '').slice(0, 400), url: String(r.url || '').slice(0, 2048), description: String(r.description || '').slice(0, 2000)}));
      const response = await fetch('/api/ai/overview', {method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify({query:query.slice(0,400), results:rows}), signal:controller.signal});
      if (!response.ok) throw Error('unavailable'); const data = await response.json();
      if (token !== generation) return; loading.remove();
      if (data.status !== 'SUCCESS') { p.remove(); return; }
      render(p, data);
    } catch { if (token === generation && p) p.remove(); }
    finally { clearTimeout(timer); if (token === generation) active = null; }
  }
  window.MoogleAI = {reset, start};
})();
