// 地址栏提示探针。只读活页，唯一回执为一组固定证据的位掩码。
(function (inspectRoute, gridSelectors, scheduleRoutes, courseSelectors) {
  const TIMETABLE = 1, LOGIN = 2, HOME = 4, GRADES = 8, EXAMS = 16, EMPTY = 32, INCOMPLETE = 64;
  const ZHENGFANG_PENDING = 128;
  const weekday = /^(?:星期|周)[一二三四五六日天]$|^(?:mon|tue|wed|thu|fri|sat|sun)(?:day)?$/i;
  const period = /^(?:第\s*)?\d{1,2}(?:\s*[-－–、]\s*\d{1,2})?\s*节$|^period\s+\d{1,2}$/i;
  const weeks = /(?:第\s*)?\d{1,2}(?:\s*[-－–~至、,，]\s*\d{1,2})*\s*周|(?:周次|weeks?)\s*[:：]?\s*\d{1,2}/i;
  const name = /[\u3400-\u9fff]{2}|[a-z]{3}/i;
  const placeholder = /^(?:[—-]+|暂无(?:课程|课表|排课)(?:数据)?|(?:本学期|当前学期|本周)\s*(?:无|暂无)(?:课程|排课)|no (?:classes|courses) scheduled)[。.!！]?$/i;
  const emptyMessage = /^(?:暂无(?:课程|课表|排课)(?:数据)?|(?:本学期|当前学期|本周)\s*(?:无|暂无)(?:课程|排课)|no (?:classes|courses) scheduled)[。.!！]?$/i;
  const timetableTitle = /^(?:(?:学生|个人|我的|本学期)\s*课表|个人课程表|my (?:class )?timetable)$/i;
  const loginTitle = /^(?:登录|用户登录|统一身份认证(?:登录)?|教务系统登录|sign in|log in)$/i;
  const heading = /^H[1-6]$/;
  const statusNode = /^(?:P|DIV|SPAN|TD)$/;
  const loginEndpoint = /^(?:login|login_slogin|signin|logon|loginaction|logintoxk)(?:\.[a-z]+)?$/;
  const homeEndpoint = /^(?:index_initmenu\.html|xs_main\.aspx|xsmain\.aspx|homeext\.action)$/;
  const gradeEndpoint = /^(?:xscjcx_cxdgxsxkcj\.html|xscjcx\.aspx|cjcx_list\.do)$/;
  const examEndpoint = /^(?:xsksxxcx_cx|xskscx|kscx_list|xsksap)(?:\.[a-z]+)?$/;
  const omitted = /^(?:SCRIPT|STYLE|TEMPLATE|NOSCRIPT|SELECT|TEXTAREA|INPUT|BUTTON|OPTION)$/;
  const courseSelector = courseSelectors.join(',');
  let evidence = 0, frames = 0, nodes = 0, textNodes = 0;

  // 检查计算样式和祖先，排除隐藏的表格、表单及 iframe。滚动区域内的内容仍可见。
  function visible(element, checkFontSize = false) {
    const rect = element.getBoundingClientRect();
    if (rect.width <= 1 || rect.height <= 1) return false;
    const view = element.ownerDocument.defaultView;
    let depth = 0;
    for (let part = element; part; part = part.parentElement) {
      if (++depth > 32) {
        evidence |= INCOMPLETE;
        return false;
      }
      const style = view.getComputedStyle(part);
      if (part.hidden || part.getAttribute('aria-hidden') === 'true' || style.display === 'none' ||
          Number(style.opacity) === 0 || style.contentVisibility === 'hidden' ||
          /^rect\(0px,\s*0px,\s*0px,\s*0px\)$/.test(style.clip) || style.clipPath === 'inset(50%)' ||
          (part === element && (/^(?:hidden|collapse)$/.test(style.visibility) ||
              (checkFontSize && style.fontSize === '0px')))) return false;
      // 与通用采集一致，零尺寸的裁剪框会遮住其后代。真实滚动容器内未滚到的课节仍可读取。
      const clippedX = /^(?:hidden|clip)$/.test(style.overflowX) && part.clientWidth === 0;
      const clippedY = /^(?:hidden|clip)$/.test(style.overflowY) && part.clientHeight === 0;
      if ((clippedX || clippedY) && part.getClientRects().length) return false;
    }
    return true;
  }

  // 限制文本遍历和长度，只在页内比对固定词形。跳过输入控件和不可见文本。
  function text(element) {
    const walker = element.ownerDocument.createTreeWalker(element, 5);
    const parts = [];
    let length = 0, seen = 0;
    for (let part = walker.nextNode(); part; part = walker.nextNode()) {
      if (++textNodes > 4800 || ++seen > 96) {
        evidence |= INCOMPLETE;
        return '';
      }
      if (part.nodeType !== 3) continue;
      const parent = part.parentElement;
      if (!parent || omitted.test(parent.tagName) || !visible(parent, true)) continue;
      // DOM 节点可能很长，先切片再判断；截断不能作为空课表的证据。
      const remaining = 280 - length;
      if (part.length > remaining) evidence |= INCOMPLETE;
      parts.push(part.substringData(0, remaining));
      length += Math.min(remaining, part.length);
      if (length >= 280) break;
    }
    return parts.join(' ').replace(/\s+/g, ' ').trim();
  }

  function hasCourseText(content) {
    const course = content.split(weeks, 1)[0].split(/(?:任课教师|教师|老师|上课地点|教室)\s*[:：]/, 1)[0];
    return weeks.test(content) && name.test(course);
  }

  function inspectTable(table, scheduleContext) {
    const grid = !!table.closest(gridSelectors.join(','));
    const rows = table.rows;
    let days = [], nonempty = false, slots = false, explicitEmpty = false;
    let list = null, listHasData = false, periodHeader = false;
    if (rows.length > 32) evidence |= INCOMPLETE;
    for (let r = 0; r < Math.min(rows.length, 32); r++) {
      const cells = rows[r].cells;
      if (cells.length > 14) evidence |= INCOMPLETE;
      const values = [];
      let column = 0;
      for (let c = 0; c < Math.min(cells.length, 14); c++) {
        const cell = cells[c];
        const content = visible(cell) ? text(cell) : '';
        values.push({column, width: cell.colSpan, content});
        column += cell.colSpan;
      }
      const labels = values.map(cell => cell.content);
      const headers = values.filter(cell => cell.width === 1 && weekday.test(cell.content));
      if (new Set(headers.map(cell => cell.content.replace(/^星期/, '周'))).size >= 2) {
        days = headers.map(cell => cell.column);
        periodHeader = labels.some(label => /^(?:节次|节数|period)$/i.test(label));
        continue;
      }
      // 青果还可能给出个人课表明细。课程、星期、周次和节次必须同在一行。
      const listColumns = [
        /^(?:课程名称|课程名|科目名称)$/, /^(?:星期|星期几|周几|上课日)$/,
        /^(?:周次|周数|上课周次)$/, /^(?:节次|节数|上课节次)$/,
      ].map(pattern => labels.findIndex(label => pattern.test(label)));
      if (listColumns.every(index => index >= 0)) {
        list = listColumns;
        continue;
      }
      if (list && (scheduleContext || grid)) {
        if (labels.some(label => emptyMessage.test(label))) explicitEmpty = true;
        if (labels.some(label => label && !placeholder.test(label))) listHasData = true;
        const [course, day, week, slot] = list.map(index => labels[index] || '');
        if (name.test(course) && !placeholder.test(course) && weekday.test(day) &&
            /^\d{1,2}(?:\s*[-－–~至、,，]\s*\d{1,2})*\s*周?$/.test(week) &&
            (period.test(slot) || /^\d{1,2}(?:\s*[-－–、,，]\s*\d{1,2})*$/.test(slot))) return TIMETABLE;
      }
      if (!days.length) continue;
      const hasPeriod = values.some(cell => cell.column < days[0] && (period.test(cell.content) ||
        (periodHeader && /^\d{1,2}(?:\s*[-－–、]\s*\d{1,2})?$/.test(cell.content))));
      if (hasPeriod) slots = true;
      for (const cell of values) {
        if (!cell.content || !days.some(day => day >= cell.column && day < cell.column + cell.width)) continue;
        if (emptyMessage.test(cell.content)) explicitEmpty = true;
        if (placeholder.test(cell.content)) continue;
        nonempty = true;
        if (cell.width === 1 && (hasPeriod || (grid && /\d{1,2}\s*节/.test(cell.content))) &&
            (scheduleContext || grid) && hasCourseText(cell.content)) {
          return TIMETABLE;
        }
      }
    }
    // 空课表还须有星期和节次结构，已有其他内容的候选不能支持空表结论。
    const hasScheduleContext = scheduleContext || grid;
    const emptyLayout = hasScheduleContext && ((days.length && slots && !nonempty) || (list && !listHasData));
    if (hasScheduleContext && ((days.length && nonempty) || (list && listHasData))) evidence |= INCOMPLETE;
    return {emptyLayout, explicitEmpty};
  }

  function visit(doc, depth, topOrigin) {
    if (!doc?.defaultView) {
      evidence |= INCOMPLETE;
      return;
    }
    // srcdoc 可读且继承父页面来源。其他非 HTTP 文档可能是 iframe 初始空白。
    const location = doc.location;
    const embeddedDocument = location.protocol === 'about:' && location.pathname === 'srcdoc';
    if ((!embeddedDocument && location.origin !== topOrigin) || !doc.body || doc.readyState === 'loading' ||
        (depth > 0 && doc.readyState !== 'complete')) {
      evidence |= INCOMPLETE;
      return;
    }
    const page = inspectRoute(location);
    const route = page && (!page.vpn || page.wrapped) ? page.route.filter(Boolean) : [];
    const endpoint = route[route.length - 1] || '';
    const eduRoute = route.some(part => ['jwglxt', 'jsxsd', 'jwweb', 'eams'].includes(part));
    // 移动端外壳可先于课程正文载入。仅保留待确认的固定提示，勿把空骨架当成结果。
    const mobileZhengfang = depth === 0 && location.protocol === 'https:' &&
      (route[0] === 'kbcx' || route[0] === 'jwglxt' && route[1] === 'kbcx') &&
      ((doc.getElementById('app') && doc.getElementById('coursesTable')) ||
       (doc.getElementById('table1') && doc.getElementById('xnm')?.tagName === 'DIV' &&
        doc.getElementById('xqm')?.tagName === 'DIV'));
    if (mobileZhengfang) evidence |= ZHENGFANG_PENDING;
    const titles = [], tables = new Set(), loginFields = [];
    let hasEmptyMessage = false;
    for (const selector of gridSelectors) {
      const table = doc.getElementById(selector.slice(1));
      if (table?.tagName === 'TABLE' && visible(table)) tables.add(table);
    }
    const walker = doc.createTreeWalker(doc.body, 1);
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      if (++nodes > 1600 || textNodes > 4800) {
        evidence |= INCOMPLETE;
        break;
      }
      const tag = node.tagName;
      const role = node.getAttribute('role');
      if ((tag === 'IFRAME' || tag === 'FRAME') && visible(node)) {
        if (++frames > 8 || depth >= 2) evidence |= INCOMPLETE;
        else visit(node.contentDocument, depth + 1, topOrigin);
      } else if (tag === 'TABLE' && visible(node) && !node.parentElement?.closest('table')) {
        if (tables.size < 8) tables.add(node);
        else if (!tables.has(node)) evidence |= INCOMPLETE;
      } else if (tag === 'DIV' && node.matches(courseSelector) && visible(node)) {
        // 两种原生课节槽可以没有表头。固定课块和星期-节次坐标须同时存在。
        const cell = node.closest('td');
        const modernSlot = /^[1-7]-(?:0?[1-9]|[12]\d|30)$/.test(cell?.id || '');
        const legacySlot = /^td[1-7](?:0?[1-9]|[12]\d|30)$/.test(node.id);
        if (cell && (modernSlot || legacySlot) && hasCourseText(text(node))) {
          evidence |= TIMETABLE;
          return;
        }
      } else if (tag === 'INPUT' && /^(?:password|text|email|tel)$/.test(node.type) && visible(node)) {
        if (loginFields.length < 24) loginFields.push(node);
      } else if ((heading.test(tag) || role === 'heading') && visible(node)) {
        if (titles.length < 16) titles.push(text(node));
      } else if (((statusNode.test(tag) && !node.firstElementChild) || role === 'status' || role === 'alert') &&
                 !hasEmptyMessage && visible(node)) {
        hasEmptyMessage = emptyMessage.test(text(node));
      }
      if ((node.getAttribute('aria-busy') === 'true' || role === 'progressbar') && visible(node)) evidence |= INCOMPLETE;
      if (evidence & TIMETABLE) return;
    }
    if ((loginEndpoint.test(endpoint) || titles.some(title => loginTitle.test(title))) &&
        loginFields.some(password => password.type === 'password' &&
            loginFields.some(account => account.type !== 'password' && account.form === password.form))) {
      evidence |= LOGIN;
    }
    const scheduleContext = scheduleRoutes.includes(endpoint) || titles.some(title => timetableTitle.test(title));
    for (const table of tables) {
      if (textNodes > 4800) break;
      const result = inspectTable(table, scheduleContext);
      if (result === TIMETABLE) {
        evidence |= TIMETABLE;
        return;
      }
      if (!mobileZhengfang && result.emptyLayout && (hasEmptyMessage || result.explicitEmpty)) evidence |= EMPTY;
    }
    if (scheduleContext) return;
    const grades = (eduRoute || gradeEndpoint.test(endpoint)) &&
      titles.some(title => /^(?:学生成绩查询|成绩查询|我的成绩|grade inquiry|my grades)$/i.test(title));
    const exams = (eduRoute || examEndpoint.test(endpoint)) &&
      titles.some(title => /^(?:考试安排(?:查询)?|我的考试|考试查询|exam schedule|my exams)$/i.test(title));
    if (grades) evidence |= GRADES;
    if (exams) evidence |= EXAMS;
    if (!grades && !exams && (eduRoute || homeEndpoint.test(endpoint)) &&
        titles.some(title => /^(?:教务(?:管理)?系统(?:首页)?|学生教务首页|academic affairs home)$/i.test(title))) {
      evidence |= HOME;
    }
  }

  try { visit(document, 0, window.location.origin); } catch (_) { evidence |= INCOMPLETE; }
  return evidence;
})
