// 只在当前教务主帧运行的随包采集器。返回固定字段投影，后续纯解析器不接触浏览器。
function (plan, target, key, limit) {
  const initialDocument = document;
  const initialUrl = location.href;
  const current = () => window.top === window && document === initialDocument && location.href === initialUrl &&
    location.origin === plan.origin && location.origin + location.pathname === target;
  if (!current() || !document.body || document.readyState === 'loading') return false;

  const abort = new AbortController();
  const attempt = { result: null, cancel: () => abort.abort() };
  Object.defineProperty(window, key, { configurable: true, value: attempt });
  const timeout = setTimeout(attempt.cancel, 7500);
  const reject = code => { throw new Error(code); };

  // Template 的内容保持惰性，不挂载返回的 HTML，也不执行其中的脚本或资源。
  function inert(html) {
    const template = document.createElement('template');
    template.innerHTML = html;
    return template.content;
  }

  async function read(request) {
    if (!current()) reject('entry_mismatch');
    const url = new URL(request.url, plan.origin);
    if (url.origin !== plan.origin) reject('entry_mismatch');
    const init = {
      method: request.method, credentials: 'same-origin', mode: 'same-origin', redirect: 'error',
      cache: 'no-store', signal: abort.signal,
    };
    if (request.method === 'POST') {
      init.headers = {'Content-Type': 'application/x-www-form-urlencoded;charset=UTF-8', 'X-Requested-With': 'XMLHttpRequest'};
      init.body = request.body;
    }
    const response = await fetch(url.href, init);
    if (!current()) reject('entry_mismatch');
    if (!response.ok || response.redirected || response.url !== url.href || !response.body) reject('capture_failed');
    const charset = (response.headers.get('Content-Type') || '').match(/charset\s*=\s*["']?(utf-8|gbk|gb2312|gb18030)\b/i);
    const decoder = new TextDecoder(charset ? charset[1] : 'utf-8', {fatal: true});
    const reader = response.body.getReader();
    let size = 0;
    let body = '';
    try {
      while (true) {
        const chunk = await reader.read();
        if (chunk.done) break;
        size += chunk.value.byteLength;
        if (size > limit) reject('capture_too_large');
        body += decoder.decode(chunk.value, {stream: true});
      }
      return {body: body + decoder.decode(), date: response.headers.get('Date')};
    } finally {
      // 超限时尽早停止读取，无需等待剩余响应。
      if (size > limit) void reader.cancel().catch(() => {});
      reader.releaseLock();
    }
  }

  const trim = value => typeof value === 'string' ? value.trim() : '';
  const scalar = value => typeof value === 'number' ? String(value) : trim(value);
  const optionsContain = (doc, select, value) =>
    [...doc.querySelectorAll(select + ' option[value]')].some(option => !option.disabled && option.value === value);
  const validTerm = value => {
    const match = /^(20\d{2})-(20\d{2})-([12])$/.exec(trim(value));
    return match && Number(match[1]) + 1 === Number(match[2]) ? match[0] : null;
  };

  // 课程响应必须自行声明学期，不能把请求回显、实时页面控件或单独的 terms 响应当作回执。
  function cugReceipt(value) {
    if (!value || typeof value !== 'object') return null;
    const identity = [];
    if ('term' in value) identity.push(validTerm(value.term));
    if ('xnm' in value || 'xqm' in value) {
      const year = scalar(value.xnm);
      const part = {'3': '1', '12': '2'}[scalar(value.xqm)];
      identity.push(part && /^20\d{2}$/.test(year) ? `${year}-${Number(year) + 1}-${part}` : null);
    }
    if (!identity.length) return null;
    if (identity.some(term => !term)) reject('semester_unverified');
    if (identity.some(term => term !== plan.term)) reject('semester_mismatch');
    return plan.term;
  }

  function cugCourses(reply) {
    if (!reply || !Array.isArray(reply.kbList) || reply.kbList.length > 2000) reject('unrecognized_page');
    const rootReceipt = cugReceipt(reply);
    if (!reply.kbList.length) reject('no_courses');
    return reply.kbList.map(row => {
      const rowReceipt = cugReceipt(row);
      if (!rootReceipt && !rowReceipt) reject('semester_unverified');
      if (!row || typeof row !== 'object') reject('unrecognized_page');
      const projected = {};
      for (const field of ['kcmc', 'xm', 'xqmc', 'cdmc', 'jcs', 'xqj', 'zcd']) {
        projected[field] = scalar(row[field]);
        if (projected[field].length > 512) reject('unrecognized_page');
      }
      return projected;
    });
  }

  // 只接受实际数据表、表身、行或课槽自己的学期字段。页面选项、标题和 caption 独立于这些数据。
  function mkuTermBinding(element, receipt) {
    const claims = ['data-term', 'data-xnxq01id'].map(name => element.getAttribute(name)).filter(value => value !== null);
    if (claims.some(value => value !== receipt && validTerm(value) === value)) reject('semester_mismatch');
    if (claims.some(value => value !== receipt)) reject('semester_unverified');
    return claims.length > 0;
  }

  function mkuCourses(doc) {
    const cells = [...doc.querySelectorAll('td[name="kbDataTd"]')];
    const tables = new Set(cells.map(td => td.closest('table')));
    if (tables.size !== 1 || tables.has(null)) reject('unrecognized_page');
    const [table] = tables;
    const selected = [...doc.querySelectorAll('select#xnxq01id option[selected]')];
    const receipt = selected.length === 1 && !selected[0].disabled && validTerm(selected[0].value);
    if (!receipt) reject('semester_unverified');
    if (receipt !== plan.term) reject('semester_mismatch');
    const tableBound = mkuTermBinding(table, receipt);
    const boundCells = new Set(cells.filter(cell => mkuTermBinding(cell, receipt)));

    const rows = [];
    const blocks = [];
    const occupied = [];
    const tableRows = [...table.rows];
    if (tableRows.length > 96) reject('unrecognized_page');
    for (const [rowIndex, tr] of tableRows.entries()) {
      const heading = tr.cells[0]?.querySelector('.index-title');
      const label = trim(heading?.textContent).match(/^(\d{1,2})(?:\s*[-~]\s*(\d{1,2}))?$/);
      if (!label) {
        if (tr.querySelector('td[name="kbDataTd"] li')) reject('unrecognized_page');
        continue;
      }
      const body = tr.parentElement;
      const bodyBound = body.tagName === 'TBODY' && mkuTermBinding(body, receipt);
      const rowBound = mkuTermBinding(tr, receipt);
      const from = Number(label[1]);
      const to = Number(label[2] || label[1]);
      if (from < 1 || to < from || to > 64 || tr.cells[0].colSpan !== 1 || tr.cells[0].rowSpan !== 1) reject('unrecognized_page');
      const clock = trim(tr.cells[0].textContent).match(/(\d{1,2}:\d{2})\s*[~～]\s*(\d{1,2}:\d{2})/);
      if (clock) blocks.push({from, to, start: clock[1], end: clock[2]});
      let day = 1;
      for (const td of [...tr.cells].slice(1)) {
        while (occupied[day] > rowIndex) day++;
        const width = td.colSpan;
        if (day + width > 8 || td.rowSpan < 1 || td.rowSpan > tableRows.length - rowIndex) reject('unrecognized_page');
        for (let col = day; col < day + width; col++) {
          if (occupied[col] > rowIndex) reject('unrecognized_page');
          occupied[col] = rowIndex + td.rowSpan;
        }
        const lessons = [...td.querySelectorAll('li')];
        if (lessons.length) {
          if (width !== 1 || td.tagName !== 'TD' || td.getAttribute('name') !== 'kbDataTd') reject('unrecognized_page');
          if (!tableBound && !bodyBound && !rowBound && !boundCells.has(td)) reject('semester_unverified');
        }
        for (const li of lessons) {
          const name = trim(li.querySelector('.qz-hasCourse-title')?.textContent);
          const info = trim(li.querySelector('.qz-hasCourse-abbrinfo')?.textContent);
          if (!name || name.length > 512 || !info || info.length > 1536 || rows.length === 2000) reject('unrecognized_page');
          // 只投影编排字段，其他详情标签、DOM 与响应头不进入纯解析器。
          const field = label => trim(info.match(new RegExp(`(?:^|[;；])\\s*${label}[:：]\\s*([^;；]*)`))?.[1]);
          rows.push({day, from, to, name, teacher: field('老师'), position: field('地点'), time: field('时间')});
        }
        day += width;
      }
    }
    if (!rows.length) reject('no_courses');
    return {rows, sectionTimes: blocks};
  }

  function cugStart(body) {
    const days = JSON.parse(body);
    if (!Array.isArray(days)) return undefined;
    const firstWeeks = days.filter(row => scalar(row?.zs ?? row?.zsmc) === '1');
    const dates = new Set(firstWeeks.filter(cugReceipt).map(row => trim(row.rq ?? row.zcrq ?? row.ksrq)));
    if (dates.size === 1) return [...dates][0];
  }

  function mkuStart(reply) {
    const text = trim(inert(reply.body).querySelector('#headerShowTime')?.textContent);
    const match = /^(20\d{2}-20\d{2}-[12])\s+第\s*(\d{1,2})\s*周$/.exec(text);
    if (!match || match[1] !== plan.term || Number(match[2]) < 1 || Number(match[2]) > 53 || !reply.date) return undefined;
    // 使用响应时刻和中国民用日期推算周一，避免设备时区或设备时钟影响结果。
    const date = new Date(Date.parse(reply.date) + 8 * 3600000);
    if (!Number.isFinite(date.getTime())) return undefined;
    date.setUTCDate(date.getUTCDate() - (date.getUTCDay() + 6) % 7 - (Number(match[2]) - 1) * 7);
    return date.toISOString().slice(0, 10);
  }

  async function capture() {
    const requests = Object.fromEntries(plan.requests.map(request => [request.id, request]));
    const terms = inert((await read(requests.terms)).body);
    const cug = plan.kind === 'cug-undergrad';
    const available = cug
      ? optionsContain(terms, '#xnm', plan.year) && optionsContain(terms, '#xqm', plan.semesterCode)
      : optionsContain(terms, '#xnxq01id', plan.term);
    if (!available) reject('semester_unverified');
    const response = await read(requests.courses);
    const result = cug ? {rows: cugCourses(JSON.parse(response.body))} : mkuCourses(inert(response.body));
    if (requests.calendar) {
      try {
        const extra = await read(requests.calendar);
        result.semesterStartDate = cug ? cugStart(extra.body) : mkuStart(extra);
      } catch (_) { /* 附加配置缺证或请求失败时，课程仍可预览。 */ }
    }
    if (!cug && requests.weeks) {
      try {
        const weeks = JSON.parse((await read(requests.weeks)).body);
        const bound = Array.isArray(weeks) && weeks.length === 1 && weeks[0];
        if (bound?.xnxq01id === plan.term && scalar(bound.qszc) === '1') result.totalWeeks = Number(bound.jszc);
      } catch (_) { /* 不使用上游脚本中的默认总周数。 */ }
    }
    if (!current()) reject('entry_mismatch');
    const input = JSON.stringify({term: plan.term, ...result});
    if (input.length > limit) reject('capture_too_large');
    return {target, mainFrame: true, kind: 'pilot_json', contentTerm: plan.term, input};
  }

  const errors = new Set(['entry_mismatch', 'semester_unverified', 'semester_mismatch', 'unrecognized_page',
    'capture_too_large', 'no_courses', 'capture_failed']);
  void capture().then(result => { attempt.result = result; }, error => {
    attempt.result = {error: errors.has(error?.message) ? error.message : 'capture_failed'};
  }).finally(() => clearTimeout(timeout));
  return true;
}
