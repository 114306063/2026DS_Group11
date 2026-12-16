(() => {
  'use strict';
  let generation = 0, active = null;
  const BUSY_RETRY_DELAYS = [4000, 8000, 12000, 16000];
  function retryDelay(ms, signal) {
    if (signal.aborted) return Promise.resolve();
    return new Promise(resolve => {
      let timer;
      const finish = () => {
        clearTimeout(timer); signal.removeEventListener('abort', finish); resolve();
      };
      timer = setTimeout(finish, ms);
      signal.addEventListener('abort', finish, {once:true});
    });
  }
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
  function appendText(parent, text) {
    const parts = String(text).split(/(\*\*[^*]+\*\*)/g);
    for (const part of parts) {
      if (part.startsWith('**') && part.endsWith('**') && part.length > 4) parent.append(element('strong', '', part.slice(2,-2)));
      else parent.append(document.createTextNode(part));
    }
  }
  function render(p, data) {
    const sources = new Map((data.sources || []).map(s => [s.id, s]));
    if (!Array.isArray(data.sections) || !data.sections.length) throw Error('invalid');
    const content = element('div', 'moogle-ai-content');
    const sections = data.sections.map((section, sectionIndex) => {
      const block = element('section', 'moogle-ai-section');
      block.append(element('h3', '', section.heading));
      const list = element('ul');
      for (const item of section.items) {
        const li = element(sectionIndex === 0 ? 'p' : 'li', '');
        appendText(li, item.text);
        for (const id of item.sourceIds) {
          const s = sources.get(id), url = safeLink(s?.url); if (!url) continue;
          const link = element('a', 'moogle-ai-cite', '[' + id + ']');
          link.href = url.href; link.target = '_blank'; link.rel = 'noopener noreferrer';
          link.title = s.title; link.setAttribute('aria-label', '來源 ' + id + ': ' + s.title); li.append(' ', link);
        }
        (sectionIndex === 0 ? block : list).append(li);
      }
      if (sectionIndex !== 0) block.append(list); return block;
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
      const a = element('a', 'moogle-ai-source'); a.href = url.href; a.target = '_blank'; a.rel = 'noopener noreferrer'; a.title = s.title;
      a.append(element('span','moogle-ai-domain','[' + s.id + '] ' + url.hostname), element('span','moogle-ai-source-title',s.title)); links.append(a);
    }
    p.append(links, element('p', 'moogle-ai-note', 'AI 根據搜尋摘要整理，可能有誤，請查閱原始來源。'));
  }
  async function start(searchId, anchor) {
    reset(); const token = generation;
    if (!anchor || typeof searchId !== 'string' || !/^[0-9a-f-]{36}$/.test(searchId)) return;
    const controller = new AbortController(); active = controller;
    let p = null, ticker = null; const timer = setTimeout(() => controller.abort(), 125000);
    try {
      const config = await fetch('/api/ai/overview', {signal: controller.signal});
      if (!config.ok || !(await config.json()).enabled || token !== generation || controller.signal.aborted) return;
      p = panel(anchor); const loading = element('p', 'moogle-ai-loading', '正在整理搜尋來源…'); loading.setAttribute('role', 'status'); p.append(loading);
      const started = Date.now(); let waitingForSlot = false;
      ticker = setInterval(() => {
        const seconds = Math.floor((Date.now() - started) / 1000);
        loading.textContent = (waitingForSlot ? 'AI 正在等待可用模型… 已經過 ' : '正在整理搜尋來源… 已經過 ') + seconds + ' 秒（一般搜尋結果可先閱讀）';
      }, 1000);
      let data;
      for (let attempt = 0; ; attempt++) {
        if (token !== generation) return;
        if (controller.signal.aborted) throw Error('aborted');
        const response = await fetch('/api/ai/overview', {method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify({searchId}), signal:controller.signal});
        if (!response.ok) throw Error('unavailable');
        data = await response.json();
        if (token !== generation) return;
        if (controller.signal.aborted) throw Error('aborted');
        if (data.status !== 'BUSY' || attempt >= BUSY_RETRY_DELAYS.length) break;
        waitingForSlot = true;
        loading.textContent = 'AI 正在等待可用模型…（一般搜尋結果可先閱讀）';
        await retryDelay(BUSY_RETRY_DELAYS[attempt], controller.signal);
        if (token !== generation) return;
        if (controller.signal.aborted) throw Error('aborted');
        waitingForSlot = false;
      }
      clearInterval(ticker); loading.remove();
      if (data.status !== 'SUCCESS') {
        const message = {TIMEOUT:'智慧摘要生成逾時，請稍後重試。', BUSY:'AI 正在處理其他查詢，請稍後重試。', INSUFFICIENT_DATA:'搜尋素材不足或已過期，請重新搜尋。', INVALID_RESPONSE:'AI 未能產生有效摘要，請參考一般搜尋結果。'};
        p.append(element('p','moogle-ai-note', message[data.status] || '智慧摘要暫時無法使用，請參考一般搜尋結果。')); return;
      }
      render(p, data);
    } catch { if (token === generation && p) { p.querySelector('.moogle-ai-loading')?.remove(); p.append(element('p','moogle-ai-note','智慧摘要暫時無法使用，請參考一般搜尋結果。')); } }
    finally { clearInterval(ticker); clearTimeout(timer); if (token === generation) active = null; }
  }
  window.MoogleAI = {reset, start};
})();
