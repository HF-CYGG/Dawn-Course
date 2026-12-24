// 仅在受信 HTTPS 主帧提取同一份结构化课表响应中的学期和排程。
function(target, provider, limit) {
  const fail = (error) => ({error});
  if (window.top !== window || location.protocol !== 'https:' ||
      location.origin + location.pathname !== target) return fail('entry_mismatch');
  if (!document.body || document.readyState === 'loading') return fail('unrecognized_page');
  const visible = (node) => !!node.getClientRects().length && getComputedStyle(node).visibility !== 'hidden';
  if (Array.from(document.querySelectorAll('input[type=password]')).some(visible)) {
    return fail('unrecognized_page');
  }
  // 浏览器显示的原始 JSON/文本响应可以核实正文回执。HTML 的标题、caption 和表体可分别更新。
  const isDataResponse = document.contentType === 'application/json' || document.contentType === 'text/plain';
  const pre = document.body.children.length === 1 ? document.body.firstElementChild : null;
  if (provider !== 'QIANGZHI' || !isDataResponse || !pre || pre.tagName !== 'PRE' || !visible(pre)) {
    return fail('semester_unverified');
  }
  // 学期选择控件和页面标题与异步课表结果独立，只用于发现冲突。
  const candidates = [];
  const year = document.querySelector('select#xnm,select[name=xnm]');
  const part = document.querySelector('select#xqm,select[name=xqm]');
  const combined = document.querySelectorAll('select#xnxq,select[name=xnxq],select#xnxq01id,select[name=xnxq01id]');
  if ([year, part, ...combined].some(select => select && visible(select) && select.selectedOptions.length > 1)) {
    return fail('semester_unverified');
  }
  const selected = (select) => select && visible(select) && select.selectedOptions.length
    ? select.selectedOptions[0].textContent.trim() : '';
  const termPattern = /(20[0-9]{2})\s*[-–—－/]\s*(20[0-9]{2})(?:\s*学年)?\s*(?:[-–—－/]\s*([12])(?![0-9])|(?:第\s*)?([一二12])\s*学期)/g;
  function terms(text) {
    if (text.length > 1024) return [];
    const found = [];
    termPattern.lastIndex = 0;
    let match;
    while ((match = termPattern.exec(text)) !== null) {
      if ((match.index > 0 && /[0-9]/.test(text.charAt(match.index - 1))) ||
          Number(match[2]) !== Number(match[1]) + 1) continue;
      found.push(match[1] + '-' + match[2] + '-' + (/[1一]/.test(match[3] || match[4]) ? 1 : 2));
    }
    return found;
  }
  if (year && part) {
    const yearMatch = selected(year).match(/^(20[0-9]{2})(?:\s*[-–—－/]\s*(20[0-9]{2}))?(?:\s*学年)?$/);
    const partMatch = selected(part).match(/^(?:第\s*)?([12一二])(?:\s*学期)?$/);
    if (yearMatch && partMatch) {
      const start = Number(yearMatch[1]);
      candidates.push(...terms(start + '-' + (yearMatch[2] || start + 1) + '-' +
        (/[1一]/.test(partMatch[1]) ? 1 : 2)));
    }
  }
  for (const select of combined) candidates.push(...terms(selected(select)));
  candidates.push(...terms(document.title));
  const raw = pre.textContent;
  if (raw.length > limit) return fail('capture_too_large');
  let parsed;
  try { parsed = JSON.parse(raw); } catch (_) { return fail('unrecognized_page'); }
  if (!parsed || !Array.isArray(parsed.data) || parsed.data.length > 2000) return fail('unrecognized_page');
  if (!parsed.data.length) return fail('no_courses');
  // 学期必须随这一份 data 一并下发，页面标题和请求参数不能代替正文回执。
  const receipts = typeof parsed.term === 'string' ? [...new Set(terms(parsed.term))] : [];
  if (receipts.length !== 1) return fail('semester_unverified');
  const contentTerm = receipts[0];
  if (candidates.some(term => term !== contentTerm)) return fail('semester_mismatch');
  const rows = [];
  for (const item of parsed.data) {
    if (!item || !Number.isInteger(item.row) || item.row < 1 || item.row > 32 ||
        !Number.isInteger(item.col) || item.col < 1 || item.col > 7 ||
        typeof item.text !== 'string' || item.text.length > 4096) return fail('unrecognized_page');
    rows.push({row: item.row, col: item.col, text: item.text});
  }
  const input = JSON.stringify({data: rows});
  if (input.length > limit) return fail('capture_too_large');
  return {target, mainFrame: true, kind: 'qiangzhi_grid_json', input, contentTerm};
}
