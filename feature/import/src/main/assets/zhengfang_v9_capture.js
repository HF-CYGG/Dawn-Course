// 只在用户已经打开的 HTTPS 主文档工作。泰山新版学期页须由用户触发一次同源查询。
(function (target, desktopAllowed, limit, nonce = '', sameOrigin = true, allowDesktopReview = false, allowMobileReview = false,
    mobileAction) {
  const fail = (error) => ({error});
  if (window.top !== window || location.protocol !== 'https:' ||
      location.origin + location.pathname !== target) return fail('entry_mismatch');

  if (/\/xskbcxMobile_cxQtkbView\.html$/i.test(location.pathname)) return fail('other_schedule');
  const mobilePath = /\/xskbcxMobile_[a-z]+\.html$/i.test(location.pathname);
  const taishanOldPath = location.pathname === '/jwglxt/kbcx/xskbcxMobile_cxXskbcxIndex.html';
  const taishanOrigin = location.origin === 'https://jw.tskjxy.edu.cn';
  const pc = desktopAllowed && /^(?:\/jwglxt)?\/kbcx\/xskbcx_cxXskbcxIndex\.html$/i.test(location.pathname);
  const byId = (id) => document.getElementById(id);
  const taishanOldRoute = taishanOldPath && taishanOrigin;
  const taishanShortRoute = taishanOrigin && location.pathname === '/jwglxt/kbcx/xskbcxMobile_cxTimeTableIndex.html';
  const taishanDesktopRoute = taishanOrigin && location.pathname === '/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html';
  const legacyGridRoute = taishanOldRoute || (allowMobileReview === true &&
    /^(?:\/jwglxt)?\/kbcx\/xskbcxMobile_cxXskbcxIndex\.html$/i.test(location.pathname));
  const legacyGrid = legacyGridRoute ? byId('myTab') : null;
  // 同一路由也可能返回严格学期正文。只有专用网格结构参与移动复核，空 table1 是旧页占位。
  const legacyGridLayout = legacyGridRoute && (legacyGrid?.tagName === 'TABLE' || byId('table_tb')?.tagName === 'TBODY');
  const modern = byId('app') && byId('coursesTable');
  const legacyContainer = byId('table1');
  const legacy = byId('xnm')?.tagName === 'DIV' && byId('xqm')?.tagName === 'DIV' && legacyContainer;
  const desktopGrid = pc && byId('kbgrid_table_0');
  const root = legacyGridLayout ? legacyGrid : modern || legacy || desktopGrid;
  if (!root && !pc && !mobilePath) return fail('not_applicable');
  if (!sameOrigin) return fail('entry_mismatch');
  if ((modern && (legacy || legacyGridLayout)) || (legacyGridLayout && (allowMobileReview !== true ||
      legacyContainer?.childElementCount || legacyContainer?.textContent.trim()))) return fail('unrecognized_page');
  const desktop = Boolean(desktopGrid && root === desktopGrid);
  const desktopCompatibility = desktop && allowDesktopReview;
  const filterControls = 'input#kcmc, input[name="kcmc"], input[type="search"], [role="searchbox"], ' +
    '[role="search"], .course-filter, [data-filter-active="true"]';
  const pageControls = '.pagination, .pager, [rel="next"], [rel="prev"], ' +
    '[aria-label="分页"], [aria-label="Pagination" i], [data-has-more="true"]';
  const pageKeys = ['page', 'pageNo', 'pageNumber', 'pageSize'];
  const personalHeadings = 'h1, h2, h3, h4, h5, h6, [role="heading"], .page-title, .panel-title';
  const modeControls = '[aria-selected="true"], [aria-pressed="true"]';
  const resultTabSelector = id => ':is([role="tab"], [data-toggle="tab"])' +
    `:is([href="#${id}"], [data-target="#${id}"], [aria-controls~="${id}"])`;

  const MAX_ROWS = 2000;
  let visits = 0, chars = 0;
  function charge(length = 0) {
    chars += length;
    if (++visits > 20000 || chars > limit) throw new RangeError();
  }

  const rectHasArea = rect => rect.width > 0 && rect.height > 0;

  function visible(node) {
    const rects = node?.getClientRects();
    if (!rects?.length) return false;
    for (let part = node, depth = 0; part; part = part.parentElement) {
      if (++depth > 48) throw new RangeError();
      const style = getComputedStyle(part);
      if (part.hidden || part.getAttribute('aria-hidden') === 'true' || style.display === 'none' ||
          /^(?:hidden|collapse)$/.test(style.visibility) || Number(style.opacity) === 0 ||
          style.contentVisibility === 'hidden' || /^rect\(0px,\s*0px,\s*0px,\s*0px\)$/.test(style.clip) ||
          /^inset\((?:50|100)%/.test(style.clipPath || '')) return false;
      const zeroSizeOverflow = (/^(?:clip|hidden)$/.test(style.overflowX) && part.clientWidth === 0) ||
        (/^(?:clip|hidden)$/.test(style.overflowY) && part.clientHeight === 0);
      if (zeroSizeOverflow) {
        // 普通行内 SPAN 的 client 尺寸为零，行内矩形仍可显示。例外只适用于当前节点自身。
        const renderedInlineSpan = part === node && part.tagName === 'SPAN' && style.display === 'inline' &&
          (style.content === 'normal' || style.content === 'none') && [...rects].some(rectHasArea);
        if (!renderedInlineSpan) return false;
      }
    }
    return true;
  }

  const hasRenderedArea = (node) => visible(node) &&
    [...node.getClientRects()].some(rectHasArea);

  // 排除表单值、隐藏详情、脚本、提示文案和嵌套表，单元格只投影可见文本。
  function text(node) {
    if (!visible(node) || getComputedStyle(node).fontSize === '0px') return '';
    const walker = document.createTreeWalker(node, 5, {acceptNode(part) {
      charge(part.nodeType === 3 ? part.length : 0);
      if (part.nodeType === 3) return 1;
      if (/^(?:SCRIPT|STYLE|TEMPLATE|NOSCRIPT|INPUT|SELECT|TEXTAREA|BUTTON|OPTION|IFRAME|TABLE)$/.test(part.tagName) ||
          !visible(part) || getComputedStyle(part).fontSize === '0px') return 2;
      return 3;
    }});
    const pieces = [];
    for (let part = walker.nextNode(); part; part = walker.nextNode()) pieces.push(part.data);
    // 元素边界保留空格，避免教师、周次等临近字段粘连。
    return pieces.join(' ').replace(/\s+/g, ' ').trim();
  }

  const termPattern = /(?<!\d)(20\d{2})\s*[-–—－/]\s*(20\d{2})(?:\s*学年)?\s*(?:[-–—－/]\s*([12])(?!\d)|(?:第\s*)?([12一二])\s*学期)/g;
  function terms(value) {
    const found = new Set();
    for (const match of value.matchAll(termPattern)) {
      if (Number(match[2]) === Number(match[1]) + 1) {
        found.add(`${match[1]}-${match[2]}-${/[1一]/.test(match[3] || match[4]) ? 1 : 2}`);
      }
    }
    return found;
  }

  const yearLabel = /^(?:学年\s*[:：]?\s*)?(20\d{2})(?:\s*[-–—－/]\s*(20\d{2}))?(?:\s*学年)?$/;
  const partLabel = /^(?:学期\s*[:：]?\s*)?(?:第\s*)?([12一二])(?:\s*学期)?$/;
  const readYear = value => {
    const year = yearLabel.exec(value);
    return year && (!year[2] || Number(year[2]) === Number(year[1]) + 1) ? year[1] : '';
  };
  const readPart = value => {
    const part = partLabel.exec(value);
    return part ? (/[1一]/.test(part[1]) ? '1' : '2') : '';
  };

  // 页面控件仅用于否决结果回执，始终从结果正文取学期。
  function selectedTerm() {
    const label = (id) => {
      const node = byId(id);
      if (!visible(node)) return '';
      if (node.tagName !== 'SELECT') return text(node);
      const selected = node.selectedOptions;
      return selected.length === 1 ? text(selected[0]) || selected[0].label.trim() : '';
    };
    const year = label('xnm').match(yearLabel);
    const part = label('xqm').match(partLabel);
    return year && part ? `${year[1]}-${year[2] || Number(year[1]) + 1}-${/[1一]/.test(part[1]) ? 1 : 2}` : '';
  }

  // Bootstrap Select 的可见按钮必须和原生选中项一致。只读取这两个学期控件。
  function desktopSelectedTerm() {
    const read = (id, decode) => {
      const select = byId(id);
      if (select?.tagName !== 'SELECT' || select.selectedOptions.length !== 1) return '';
      const option = select.selectedOptions[0];
      const choice = decode(option.label.trim());
      const code = option.value?.trim();
      const coded = id === 'xqm' && (code === '3' || code === '12') ? (code === '3' ? '1' : '2') : decode(code);
      if (!choice || (code !== undefined && coded !== choice)) return '';
      const wrapper = select.parentElement;
      const chosen = byId(id + '_chosen');
      if (chosen) {
        const current = chosen.querySelector(':scope > .chosen-single span');
        if (chosen !== select.nextElementSibling || !hasRenderedArea(current) || decode(text(current)) !== choice) return '';
      } else if (wrapper?.classList.contains('bootstrap-select')) {
        const buttons = [...wrapper.querySelectorAll(`:scope > button[data-id="${id}"], :scope > button.dropdown-toggle`)]
          .filter(hasRenderedArea);
        const button = buttons[0];
        if (buttons.length !== 1 || decode(text(button.querySelector('.filter-option') || button)) !== choice) return '';
      } else if (!hasRenderedArea(select)) return '';
      return choice;
    };
    const year = read('xnm', readYear), part = read('xqm', readPart);
    return year && part ? `${year}-${Number(year) + 1}-${part}` : '';
  }

  // 使用既有 kbList 合同。完整解析周次和节次语法，杜绝 parser 静默跳过部分行。
  function numbers(value, weeks) {
    const result = new Set();
    const chunks = value.replace(/[至~～—–－]/g, '-').split(/[,，、;；]/);
    for (const chunk of chunks) {
      const match = (weeks ? /^(?:第\s*)?(\d{1,2})(?:\s*-\s*(\d{1,2}))?\s*周?\s*(?:[（(]\s*([单双])周?\s*[）)])?$/ :
        /^(?:第\s*)?(\d{1,2})(?:\s*-\s*(\d{1,2}))?\s*节?$/).exec(chunk.trim());
      if (!match) return '';
      const start = Number(match[1]), end = Number(match[2] || match[1]);
      if (start < 1 || end < start || end > (weeks ? 53 : 64)) return '';
      let included = false;
      for (let number = start; number <= end; number++) {
        if (!match[3] || number % 2 === (match[3] === '单' ? 1 : 0)) {
          result.add(number);
          included = true;
        }
      }
      if (!included) return '';
    }
    return [...result].sort((a, b) => a - b).join(',');
  }

  function row(name, day, weeks, sections, teacher = '', room = '') {
    if (!name || !day || !weeks || !sections || [name, teacher, room].some(value =>
        value.length > 512 || /[\x00-\x1f\x7f-\x9f]/.test(value))) return null;
    return {kcmc: name, xqj: day, zcd: weeks, jcs: sections, xm: teacher, cdmc: room};
  }

  const personal = /(?:个人|学生|我的)\s*(?:学期\s*)?(?:课程表|课表)/;
  const other = /(?:行政班|教学班|教师|专业|年级|教室|班级|公共|其他)\s*(?:学期\s*)?(?:课程表|课表)/;
  const wholeTerm = /全学期|全部周次|所有周次|全周次|(?:个人|学生|我的)\s*学期\s*(?:课程表|课表)/;
  const singleWeek = /(?:^|[\s，、:：(（])(?:第\s*)?\d{1,2}\s*周(?:$|[\s，、)）])|本周|当前周/;
  const rangeSeparator = '至|到|[-–—－~～]';
  const month = '(?:0?[1-9]|1[0-2])', dayOfMonth = '(?:0?[1-9]|[12]\\d|3[01])';
  const numericMonthDay = `${month}\\s*[-./]\\s*${dayOfMonth}`;
  const chineseMonthDay = `${month}\\s*月\\s*${dayOfMonth}\\s*[日号]`;
  const calendarDate = `20\\d{2}\\s*(?:[-./]\\s*${numericMonthDay}|年\\s*${chineseMonthDay})`;
  const endDate = `(?:${calendarDate}|${numericMonthDay}|${chineseMonthDay})`;
  const dateRange = new RegExp(`(?<!\\d)${calendarDate}\\s*(?:${rangeSeparator})\\s*${endDate}(?!\\d)`);
  const weekRange = new RegExp(`(?:^|[\\s，、:：(（])(?:第\\s*)?\\d{1,2}\\s*周?\\s*(?:${rangeSeparator})\\s*(?:第\\s*)?\\d{1,2}\\s*周`);
  const emptyCell = /^(?:[—-]+|&nbsp;)?$/;
  const omittedText = /…|\.{3,}|(?:仅显示|另有)\s*\d+|(?:部分|省略)课程|^(?:更多课程|查看更多|显示更多|加载更多|展开全部|下一页|上一页)$/;
  const slotPattern = /^([1-7])-(0?[1-9]|[1-5]\d|6[0-4])$/;
  const weekdayPattern = /^(?:星期|周)([一二三四五六日天])$/;

  function resultTermClaim(label) {
    if (label.length > 256 || other.test(label) || !personal.test(label)) return fail('unrecognized_page');
    if (omittedText.test(label)) return fail('incomplete_schedule');
    const weekLabel = text(byId('zs'));
    // 周次和日期范围会缩小结果；全学期标题或逐课学期字段只能证明所属学期。
    if (!wholeTerm.test(label) || [label, weekLabel].some(value =>
      singleWeek.test(value) || weekRange.test(value) || dateRange.test(value))) {
      return fail('week_scope_unverified');
    }
    const receipts = terms(label);
    if (receipts.size !== 1) return fail('semester_unverified');
    return receipts.values().next().value;
  }

  function resultTerm(label) {
    const contentTerm = resultTermClaim(label);
    if (typeof contentTerm !== 'string') return contentTerm;
    const chosen = selectedTerm();
    if (!chosen) return fail('semester_unverified');
    return chosen === contentTerm ? contentTerm : fail('semester_mismatch');
  }

  // 仅识别结果容器内随渲染提供的数据块。正方个人 DTO 的 xsxx 只作为结构标志，不读取其字段。
  function dtoCourses(source, contentTerm) {
    if (source.length > limit || bytes(source) > limit) return fail('capture_too_large');
    const dto = JSON.parse(source);
    const record = value => value !== null && typeof value === 'object' && !Array.isArray(value);
    if (!record(dto) || !record(dto.xsxx) || !Array.isArray(dto.kbList)) return fail('unrecognized_page');
    if (dto.error || dto.success === false) return fail('unrecognized_page');
    if (dto.kbList.length > MAX_ROWS) return fail('capture_too_large');
    // 分页或筛选字段只能否决采集，字段不存在不证明结果覆盖整个学期。
    if (dto.filtered === true) return fail('course_filter_active');
    if (dto.hasMore === true || dto.truncated === true ||
        ['page', 'pageCount', 'totalPages'].some(key => key in dto && !exactCount(dto[key], 1)) ||
        ['total', 'totalCount'].some(key => key in dto && !exactCount(dto[key], dto.kbList.length))) {
      return fail('incomplete_schedule');
    }
    const identity = value => {
      const year = String(value.xnm ?? '');
      const code = String(value.xqm ?? '');
      const part = code === '3' ? 1 : code === '12' ? 2 : 0;
      return /^20\d{2}$/.test(year) && part ? `${year}-${Number(year) + 1}-${part}` : '';
    };
    const receipt = identity(dto);
    if (!receipt) return fail('semester_unverified');
    if (receipt !== contentTerm) return fail('semester_mismatch');
    if (!dto.kbList.length) return fail('no_courses');
    const courses = [];
    for (const entry of dto.kbList) {
      if (!record(entry)) return fail('unrecognized_page');
      if ('xnm' in entry || 'xqm' in entry) {
        const term = identity(entry);
        if (!term) return fail('semester_unverified');
        if (term !== receipt) return fail('semester_mismatch');
      }
      const field = (key) => typeof entry[key] === 'string' ? entry[key].trim() : '';
      const day = typeof entry.xqj === 'number' || typeof entry.xqj === 'string' ? String(entry.xqj) : '';
      const [name, weeks, sections, teacher, room] = ['kcmc', 'zcd', 'jcs', 'xm', 'cdmc'].map(field);
      if ([name, weeks, sections, teacher, room].some(value => omittedText.test(value))) return fail('incomplete_schedule');
      const lesson = row(name, /^[1-7]$/.test(day) ? Number(day) : 0,
        numbers(weeks, true), numbers(sections, false), teacher, room);
      if (!lesson) return fail('unrecognized_page');
      courses.push(lesson);
    }
    return courses;
  }

  const bytes = value => {
    let length = 0;
    for (const character of value) {
      const code = character.codePointAt(0);
      length += code < 0x80 ? 1 : code < 0x800 ? 2 : code < 0x10000 ? 3 : 4;
    }
    return length;
  };

  /** 学校返回的计数只用于与实际正文交叉核对。 */
  function exactCount(value, count) {
    return value === count || value === String(count);
  }

  function rowsMatchDeclaration(table) {
    const count = table.getAttribute('aria-rowcount');
    return (count === null || exactCount(count, table.rows.length)) && [...table.rows].every((row, index) => {
      const declaredIndex = row.getAttribute('aria-rowindex');
      return declaredIndex === null || exactCount(declaredIndex, index + 1);
    });
  }

  // 全学期标题只声明查询范围。当前没有经核实的未筛选且无缺页回执，所有候选均须经新增或合并预览。
  function reply(courses, contentTerm, kind = 'zhengfang_v9', externalHeading = null) {
    if (!Array.isArray(courses)) return courses;
    if (!courses.length) return fail('schedule_pending');
    const input = JSON.stringify({kbList: courses});
    if (input.length > limit || bytes(input) > limit) return fail('capture_too_large');
    return {target, mainFrame: true, kind, input, contentTerm, revision: resultRevision(externalHeading)};
  }

  // 同一 URL 下即使课表切走又切回，仍使解析中的旧回执失效。观察器不保留正文或控件值。
  function revisionState() {
    const key = Symbol.for('dawn.zhengfang.v9.resultRevision');
    let state = document[key];
    if (!state) {
      state = {nonce, version: 0, externalHeading: null};
      const ids = ['coursesTable', 'table1', 'kbgrid_table_0', 'kblist_table', 'shcPDF', 'xnm', 'xqm',
        'xnm_chosen', 'xqm_chosen', 'tab1', 'zcview', 'kcmc', 'zs'];
      // 首次读取可能走严格正文，同页切到专用网格后仍须监测复核涉及的内容。
      if (legacyGridRoute || taishanShortRoute) ids.push('cx-block', 'dx-block');
      if (legacyGridRoute) ids.push('myTab', 'table_tb');
      if (taishanDesktopRoute) ids.push('table2');
      const watched = `${ids.map(id => '#' + id).join(', ')}, ${filterControls}, ${pageControls}, ` +
        'style, link[rel~="stylesheet"], input[name="radio1"], #to-search, .bootstrap-select, [aria-controls="kbgrid_table_0"]' +
        (desktopCompatibility ? `, ${personalHeadings}, [aria-selected], [aria-pressed]` : '') +
        (taishanDesktopRoute ? `, ${resultTabSelector('table1')}, ${resultTabSelector('table2')}` : '') +
        (taishanShortRoute ? ', [aria-busy], [role="progressbar"], input[type="password"]' : '');
      const elementFor = node => node?.nodeType === 1 ? node : node?.parentElement;
      const touches = node => Boolean(elementFor(node)?.closest(watched) || state.externalHeading?.contains(node));
      const addedOrRemoved = node => touches(node) || node.contains?.(state.externalHeading) || Boolean(node.querySelector?.(watched));
      const affectsResult = record => {
        if (touches(record.target)) return true;
        // body 或外层布局的 class 可用 CSS 隐藏课段，即使没有直接改动课表节点。
        if (record.type === 'attributes') {
          return ids.some(id => record.target.contains(byId(id))) || record.target.contains(state.externalHeading) ||
            (desktopCompatibility && /^(?:aria-selected|aria-pressed)$/.test(record.attributeName)) ||
            Boolean(record.target.querySelector(watched));
        }
        return record.type === 'childList' &&
          [...record.addedNodes, ...record.removedNodes].some(addedOrRemoved);
      };
      const advance = () => {
        state.version++;
        state.mobileAttempt?.cancel('mobile_grid_mismatch');
      };
      const onMutations = records => { if (records.some(affectsResult)) advance(); };
      const observer = new MutationObserver(onMutations);
      observer.observe(document.documentElement, {subtree: true, childList: true, characterData: true, attributes: true});
      state.flush = () => onMutations(observer.takeRecords());
      for (const type of ['input', 'change', 'click']) {
        document.addEventListener(type, event => {
          if (touches(event.target)) advance();
        }, true);
      }
      if (taishanShortRoute) {
        for (const type of ['pagehide', 'popstate', 'hashchange']) {
          window.addEventListener(type, () => {
            state.mobileAttempt?.dispose();
            advance();
          });
        }
      }
      Object.defineProperty(document, key, {value: state});
    }
    return state;
  }

  function resultRevision(externalHeading) {
    if (!nonce) return '';
    const state = revisionState();
    state.flush();
    if (state.externalHeading !== externalHeading) {
      if (state.externalHeading) state.version++;
      state.externalHeading = externalHeading;
    }
    return `${state.nonce}:${state.version}`;
  }

  function listCourses(rows, contentTerm) {
    const labels = Array.from(rows[0].cells, text);
    const columns = [/^课程(?:名称|名)$/, /^(?:星期(?:几)?|上课日)$/, /^(?:上课)?周[次数]$/,
      /^(?:上课)?节次$/, /^(?:学年学期|学期)$/, /^(?:任课教师|教师)$/, /^(?:上课地点|教室|地点)$/].map(pattern => {
      const matches = labels.map((label, index) => pattern.test(label) ? index : -1).filter(index => index >= 0);
      return matches.length === 1 ? matches[0] : -1;
    });
    if (columns.slice(0, 4).includes(-1)) return null;
    if (columns[4] < 0) return fail('semester_unverified');
    if (labels.some(label => omittedText.test(label)) ||
        [...rows[0].cells].some(cell => !visible(cell) || cell.colSpan !== 1 || cell.rowSpan !== 1)) {
      return fail('incomplete_schedule');
    }
    const lessons = rows.slice(1);
    if (lessons.length === 1 && lessons[0].cells.length === 1) {
      const [cell] = lessons[0].cells;
      if (cell.colSpan === labels.length && /^(?:暂无课程|无课程|本学期暂无课程)$/.test(text(cell))) {
        return fail('no_courses');
      }
    }
    const courses = [];
    for (const tr of lessons) {
      if (tr.cells.length !== labels.length || [...tr.cells].some(cell => cell.colSpan !== 1 || cell.rowSpan !== 1)) {
        return fail('incomplete_schedule');
      }
      if (columns.some(index => index >= 0 && !hasRenderedArea(tr.cells[index]))) return fail('incomplete_schedule');
      const [name, weekday, weeks, sections, term, teacher, room] = columns.map(index => text(tr.cells[index]));
      if ([name, weekday, weeks, sections, term, teacher, room].some(value => omittedText.test(value)) ||
          [name, weekday, weeks, sections, term].some(value => emptyCell.test(value))) return fail('incomplete_schedule');
      const receipts = terms(term);
      if (receipts.size !== 1) return fail('semester_unverified');
      if (!receipts.has(contentTerm)) return fail('semester_mismatch');
      const day = weekdayPattern.exec(weekday);
      const lesson = row(name, day && Math.min(7, '一二三四五六日天'.indexOf(day[1]) + 1),
        numbers(weeks, true), numbers(sections, false), teacher, room);
      if (!lesson) return fail('unrecognized_page');
      courses.push(lesson);
    }
    return courses;
  }

  const compact = value => value.replace(/\s+/g, '');
  const desktopWeek = /(?:第\s*\d{1,2}\s*周|周课表|周次\s*[:：]\s*\d)/;
  const nonPersonal = /(?:班(?:级)?|专业|年级|学院|全校|教室|教师|老师)(?:学生)?(?:的|[:：])(?:课表|课程表)|(?:课程表|课表)(?:查询)?[:：](?:班级|教师|教室)/;
  const desktopNamedTitle = /^(?:[\p{L}·•]\s*){1,24}的\s*(?:课表|课程表)(?=$|[\s，、|]|(?:学号|姓名|学院|院系|专业|班级)\s*[:：])/u;
  function desktopTerm(labels) {
    const receipts = new Set();
    let personalTitle = false, namedTitle = false, studentLabel = false;
    for (const label of labels) {
      if (omittedText.test(label)) return fail('incomplete_schedule');
      if (other.test(label) || nonPersonal.test(compact(label))) return fail('unrecognized_page');
      if (singleWeek.test(label) || desktopWeek.test(label)) return fail('week_scope_unverified');
      const claims = terms(label);
      if ([...label.matchAll(termPattern)].some(match => Number(match[2]) !== Number(match[1]) + 1)) {
        return fail('semester_unverified');
      }
      if (claims.size > 1) return fail('semester_mismatch');
      const title = label.replace(termPattern, ' ').replace(/全学期|全部周次|所有周次|全周次/g, '')
        .replace(/^\s*(?:学年学期|学年|学期)\s*[:：]/, '').trim();
      // 姓名只参与识别「某人的课表」结构。回执从标题中只保留学期。
      personalTitle ||= /^(?:个人|学生|我的)\s*(?:学期\s*)?(?:课表|课程表)(?:$|\s)/.test(title);
      namedTitle ||= desktopNamedTitle.test(title);
      // 相邻字段名不能充当空学号的值。只识别是否有值，不保留字段内容。
      studentLabel ||= /学\s*号\s*[:：]\s*(?!(?:姓\s*名|学\s*院|院\s*系|专\s*业|班\s*级|学\s*号)\s*[:：])(?!(?:[^\s:：，、;；|]+)\s*[:：])[\p{L}\p{N}][\p{L}\p{N}_.-]*(?=$|[\s，、;；|])/u.test(label);
      for (const receipt of claims) receipts.add(receipt);
    }
    if (!personalTitle && (!namedTitle || (!studentLabel &&
      ![...document.querySelectorAll(personalHeadings)].some(node => /^(?:学生)?个人(?:课程表|课表)查询$/.test(text(node)))))) {
      return fail('unrecognized_page');
    }
    if (receipts.size > 1) return fail('semester_mismatch');
    const [term] = receipts;
    const selected = desktopSelectedTerm();
    if (!term || !selected) return fail('semester_unverified');
    return term === selected ? term : fail('semester_mismatch');
  }

  function desktopHeading(table) {
    const labelledBy = table.getAttribute('aria-labelledby')?.trim();
    if (labelledBy) return /^\S+$/.test(labelledBy) ? byId(labelledBy) : null;
    const sibling = table.previousElementSibling;
    return sibling && (/^H[1-6]$/.test(sibling.tagName) || sibling.getAttribute('role') === 'heading' ||
      sibling.classList.contains('timetable_title')) ? sibling : null;
  }

  // 泰山的标签页样式缺失时会同时渲染两张表。只有已核实的配对面板和一致的选择状态才能排除备用表。
  function inactiveTaishanDesktopList(table, list) {
    if (!taishanDesktopRoute || list.tagName !== 'TABLE') return false;
    const gridPane = byId('table1'), listPane = byId('table2');
    const group = gridPane?.parentElement;
    if (!group?.classList.contains('tab-content') || group.childElementCount !== 2 || listPane?.parentElement !== group ||
        table.parentElement !== gridPane || list.parentElement !== listPane ||
        [gridPane, listPane].some(pane => !pane.classList.contains('tab-pane') || pane.childElementCount !== 1) ||
        !gridPane.classList.contains('active') || ['active', 'in', 'show'].some(name => listPane.classList.contains(name)) ||
        document.querySelectorAll('#table1, #table2, #kbgrid_table_0, #kblist_table').length !== 4) return false;

    const stateMatches = (node, selected, ...additionalAttributes) =>
      ['aria-selected', 'aria-expanded', ...additionalAttributes].every(attribute => {
        const value = node.getAttribute(attribute);
        return value === null || value === String(selected);
      });
    if (!stateMatches(gridPane, true) || !stateMatches(listPane, false) ||
        ![null, 'false'].includes(gridPane.getAttribute('aria-hidden')) ||
        ![null, 'true'].includes(listPane.getAttribute('aria-hidden'))) return false;

    const gridTabs = [...document.querySelectorAll(resultTabSelector('table1'))];
    const listTabs = [...document.querySelectorAll(resultTabSelector('table2'))];
    return gridTabs.every(tab => stateMatches(tab, true, 'aria-pressed') && !listTabs.includes(tab)) && listTabs.every(tab =>
      stateMatches(tab, false, 'aria-pressed') && !tab.classList.contains('active') &&
      !(tab.parentElement?.tagName === 'LI' && tab.parentElement.classList.contains('active')));
  }

  // 用可见星期轴约束课程坐标，标题与图例可和星期轴同体或放在独立 thead 中。
  function reviewDesktopGrid(table) {
    const rows = [...table.rows];
    const cellsText = tr => [...tr.cells].map(text);
    const headerIndex = rows.findIndex(tr =>
      ![...tr.cells].some(cell => slotPattern.test(cell.id)) &&
      cellsText(tr).some(label => weekdayPattern.test(compact(label))));
    if (headerIndex < 0) return null;
    const head = rows[headerIndex];
    const labels = cellsText(head).map(compact);
    const prefix = labels.slice(0, -7).join('');
    const axisWidth = [...head.cells].slice(0, -7).reduce((width, cell) => width + cell.colSpan, 0);
    if (!/^(?:时间段?)?节次$/.test(prefix) || axisWidth < 1 || axisWidth > 2 ||
        labels.slice(-7).some((label, day) => {
          const weekday = weekdayPattern.exec(label);
          return !weekday || Math.min(6, '一二三四五六日天'.indexOf(weekday[1])) !== day;
        }) || [...head.cells].some(cell => !hasRenderedArea(cell) || cell.rowSpan !== 1) ||
        [...head.cells].slice(-7).some(cell => cell.colSpan !== 1) ||
        table.tFoot?.rows.length || table.tBodies.length !== 1 || head.querySelector('.timetable_con')) {
      return fail('incomplete_schedule');
    }

    const body = table.tBodies[0];
    const firstSlot = rows.findIndex((tr, index) => index > headerIndex && tr.parentElement === body &&
      (tr.cells.length >= 8 || [...tr.cells].some(cell => slotPattern.test(cell.id) || cell.querySelector('.timetable_con'))));
    if (firstSlot < 0) return fail('schedule_pending');
    const metadata = rows.slice(0, firstSlot).filter(tr => tr !== head);
    if (metadata.some(tr => {
      const cells = [...tr.cells];
      return !cells.length || cells.some(cell => !hasRenderedArea(cell) || cell.rowSpan !== 1 ||
        slotPattern.test(cell.id) || cell.querySelector('.timetable_con')) ||
        cells.reduce((width, cell) => width + cell.colSpan, 0) > 9 ||
        cellsText(tr).some(label => weekdayPattern.test(compact(label)) || /^第?\s*\d+(?:\s*-\s*\d+)?\s*节$/.test(label));
    })) return fail('incomplete_schedule');
    const resultLabels = metadata.flatMap(tr => {
      const cells = cellsText(tr);
      const segments = [...tr.cells].flatMap(cell => [...cell.children])
        .filter(child => /^(?:SPAN|FONT|STRONG|B|DIV|H[1-6])$/.test(child.tagName)).map(text);
      return [...cells, ...segments, ...(cells.length > 1 ? [cells.join(' ')] : [])];
    });
    if (table.caption && visible(table.caption)) resultLabels.push(text(table.caption));
    const external = desktopHeading(table);
    const externalHeading = external && visible(external) && !table.contains(external) &&
      (external.parentElement === table.parentElement || table.hasAttribute('aria-labelledby')) ? external : null;
    if (externalHeading) resultLabels.push(text(externalHeading));
    if (table.hasAttribute('aria-labelledby') && !externalHeading) return fail('semester_unverified');
    const contentTerm = desktopTerm(resultLabels);
    if (typeof contentTerm !== 'string') return contentTerm;

    const end = rows.findIndex((tr, index) => index > firstSlot &&
      (!tr.cells.length || (tr.cells.length === 1 && tr.cells[0].colSpan === axisWidth + 7)));
    const tail = end < 0 ? [] : rows.slice(end);
    let hasSupplement = false;
    for (const tr of tail) {
      if (tr.parentElement !== body || !visible(tr)) return fail('incomplete_schedule');
      if (!tr.cells.length && emptyCell.test(tr.textContent.trim())) continue;
      const [cell] = tr.cells;
      if (tr.cells.length !== 1 || cell.colSpan !== axisWidth + 7 || cell.rowSpan !== 1 ||
          !visible(cell) || cell.id) return fail('incomplete_schedule');
      if (!cell.childElementCount && emptyCell.test(cell.textContent.trim())) continue;
      if (hasSupplement || !hasRenderedArea(cell) || !desktopSupplement(cell)) return fail('incomplete_schedule');
      hasSupplement = true;
    }
    const layout = desktopSlots(rows.slice(firstSlot, end < 0 ? undefined : end), body, axisWidth);
    return layout ? captureGrid(table, layout.slots, contentTerm, {...layout, externalHeading}) :
      fail('incomplete_schedule');
  }

  // 正方将无星期节次的补充课程单列在跨栏尾行，格式为「课程(周数)/周次/说明」。
  function desktopSupplement(cell) {
    const [wrapper] = cell.children;
    const heading = wrapper?.children[0], note = wrapper?.children[1];
    if (cell.children.length !== 1 || wrapper.tagName !== 'DIV' || !visible(wrapper) ||
        wrapper.children.length !== 3 || wrapper.children[2].tagName !== 'BR' ||
        heading?.tagName !== 'SPAN' || note?.tagName !== 'SPAN' || heading.childElementCount || note.childElementCount ||
        [cell, wrapper].some(node => [...node.childNodes].some(part => part.nodeType === 3 && part.data.trim())) ||
        !/^其[他它]课程\s*[:：]$/.test(text(heading))) return false;
    const content = text(note);
    if (!content || omittedText.test(content) || terms(content).size ||
        /(?:星期|周)\s*[一二三四五六日天1-7]|\d\s*节|节次|上课时间|\b\d{1,2}:\d{2}\b/.test(content)) return false;
    const entries = content.replace(/[;；]\s*$/, '').split(/[;；]/);
    return entries.every(entry => {
      const [name, weeks, detail, ...extra] = entry.trim().split('/');
      const duration = /^.+?[（(]\s*([^()（）]+周)\s*[）)]$/.exec(name.trim());
      return duration && weeks && /\p{L}/u.test(detail || '') && !extra.length &&
        numbers(duration[1].replace(/^共\s*/, ''), true) && numbers(weeks.trim(), true);
    });
  }

  // 按 HTML 的逻辑列放置物理单元格。同一个跨行课格只采一次，空白课格也要参与对齐。
  function desktopSlots(rows, body, axisWidth) {
    const columns = Array(axisWidth + 7).fill(null);
    const coverage = new Map(), slots = [];
    const days = Array.from({length: 7}, () => new Map());
    let end = 0;
    for (const [index, tr] of rows.entries()) {
      if (tr.parentElement !== body) return null;
      for (let i = 0; i < columns.length; i++) {
        if (columns[i]?.until === index) columns[i] = null;
      }
      let column = 0;
      for (const cell of tr.cells) {
        while (columns[column]) column++;
        const right = column + cell.colSpan;
        const until = index + cell.rowSpan;
        if (!hasRenderedArea(cell) || until <= index || until > rows.length || right > columns.length ||
            (column < axisWidth ? right > axisWidth : cell.colSpan !== 1 || cell.tagName !== 'TD') ||
            columns.slice(column, right).some(Boolean)) return null;
        columns.fill({cell, index, until}, column, right);
        column = right;
      }
      if (columns.some(cell => !cell)) return null;
      const period = columns[axisWidth - 1], time = columns[0];
      if (time !== period && (!/^(?:上午|下午|晚间|晚上|早晨|中午|夜间)?$/.test(compact(text(time.cell))) ||
          time.cell.querySelector('.timetable_con') || slotPattern.test(time.cell.id))) return null;
      if (period.cell.querySelector('.timetable_con') || slotPattern.test(period.cell.id)) return null;
      const range = numbers(text(period.cell), false).split(',').map(Number);
      if (!range[0] || range.some((section, offset) => section !== range[0] + offset) ||
          (period.cell.rowSpan > 1 && range.length > 1 && range.length !== period.cell.rowSpan)) return null;
      if (period.index === index) {
        if (end && range[0] !== end + 1) return null;
        end = range.at(-1);
      }
      const expected = period.cell.rowSpan > 1 && range.length > 1 ? range[index - period.index] : range[0];
      const row = [];
      for (const [day, slot] of columns.slice(axisWidth).entries()) {
        if (!coverage.has(slot.cell)) coverage.set(slot.cell, new Set());
        const covered = coverage.get(slot.cell);
        for (const section of period.cell.rowSpan > 1 ? [expected] : range) {
          if (days[day].has(section) && days[day].get(section) !== slot.cell) return null;
          covered.add(section);
          days[day].set(section, slot.cell);
        }
        if (slot.index !== index) continue;
        const coordinate = slotPattern.exec(slot.cell.id);
        if (slot.cell.id && (!coordinate || Number(coordinate[1]) !== day + 1 || Number(coordinate[2]) !== expected)) return null;
        row.push(slot.cell);
      }
      slots.push(row);
    }
    return {coverage, slots, days};
  }

  const gridDecoration = child => (/^(?:BR|HR)$/.test(child.tagName) || !visible(child)) &&
    emptyCell.test((child.textContent || '').trim()) && !child.hasAttribute('title') &&
    !child.querySelector('.title, [title], .timetable_con, table, input');
  const gridTimePattern = /^[（(]\s*([^()（）]+节)\s*[）)]\s*(.+)$/;
  const adjustmentPattern = /【\s*调\s*】/;

  function gridCourseName(title, proof) {
    if (!proof) return text(title);
    const fonts = [...title.querySelectorAll('font')];
    const names = (fonts.length ? fonts : [title]).map(node => text(node).replace(/\s*[●★○◆◇]+$/, '').trim())
      .filter(name => name && !/^【\s*调\s*】$/.test(name));
    if (names.length !== 1) return '';
    const [name] = names;
    if (!fonts.length || adjustmentPattern.test(name)) return name;
    const titleText = text(title);
    const marker = adjustmentPattern.exec(titleText);
    if (!marker) return name;
    // 正方也会把调课标记放在课程名称 font 的相邻节点。
    return marker.index < titleText.indexOf(name) ? `${marker[0]}${name}` : `${name}${marker[0]}`;
  }

  function gridSectionsMatch(proof, cell, day, sections) {
    const periods = sections.split(',').map(Number);
    if (!proof.coverage.get(cell).has(periods[0])) return false;
    return periods.every(section => {
      const slot = proof.days[day - 1].get(section);
      // 有些正方网格用独立空格续排，课程只在起节格展示。
      return slot === cell || (slot && emptyCell.test(text(slot)) &&
        [...slot.children].every(gridDecoration));
    });
  }

  function captureGrid(table, rows, contentTerm, proof = null) {
    const courses = [];
    const slots = new Set();
    let desktopReview = Boolean(proof);
    for (const tr of rows) {
      for (const cell of proof ? tr : tr.cells) {
        charge();
        const blocks = [...cell.querySelectorAll('div.timetable_con')].filter(block =>
          block.closest('table') === table && !(proof && gridDecoration(block)));
        const slot = slotPattern.exec(cell.id);
        if (!proof && !slot && !blocks.length) {
          if (omittedText.test(text(cell))) return fail('incomplete_schedule');
          continue;
        }
        const slotKey = slot && `${slot[1]}-${Number(slot[2])}`;
        if ((!slot && (!proof || blocks.length)) || !hasRenderedArea(cell) || (slot && slots.has(slotKey)) ||
            blocks.some(block => !hasRenderedArea(block))) {
          return fail('incomplete_schedule');
        }
        if (slot) slots.add(slotKey);
        const looseText = [...cell.childNodes].some(part =>
          part.nodeType === 3 && (part.length > 256 || !emptyCell.test(part.data.trim())));
        if ((blocks.length || proof) && (looseText || blocks.some(block => block.parentElement !== cell) ||
            [...cell.children].some(child => !blocks.includes(child) && !(proof && gridDecoration(child))))) {
          return fail('incomplete_schedule');
        }
        if (!proof && !blocks.length && (cell.childElementCount || !emptyCell.test(text(cell)))) return fail('incomplete_schedule');
        let hasAnchor = false;
        for (const block of blocks) {
          if (courses.length >= MAX_ROWS) return fail('capture_too_large');
          const fields = [...block.querySelectorAll('span[title]')];
          const named = (labels) => fields.filter(span => {
            const label = span.getAttribute('title').trim();
            return labels.includes(proof ? label.replace(/\s*[:：]$/, '') : label);
          });
          const valueOf = (label) => {
            if (!visible(label)) return '';
            // 电脑版图标 span 后面的相邻 font 才是对应的可见值。
            const sibling = label.nextElementSibling;
            if (proof && sibling?.tagName === 'FONT') return text(sibling);
            return text(label) || (sibling?.tagName === 'FONT' ? text(sibling) : '');
          };
          const visibleBlock = text(block);
          if (omittedText.test(visibleBlock)) return fail('incomplete_schedule');
          const labels = named(['学期', '学年学期']);
          const receipts = proof ? terms(visibleBlock) : new Set();
          if (proof) {
            const raw = block.textContent;
            charge(raw.length);
            for (const receipt of terms(raw)) receipts.add(receipt);
          }
          for (const part of block.childNodes) {
            if (part.nodeType !== 3) continue;
            charge(part.length);
            const claims = terms(part.data);
            if (proof && /学年|学期/.test(part.data) && !claims.size) return fail('semester_unverified');
            for (const receipt of claims) receipts.add(receipt);
          }
          for (const label of labels) {
            const claim = terms(valueOf(label));
            if (claim.size !== 1) return fail('semester_unverified');
            for (const receipt of claim) receipts.add(receipt);
          }
          if (proof && [...receipts].some(receipt => receipt !== contentTerm)) return fail('semester_mismatch');
          if (receipts.size !== 1 && (!proof || receipts.size)) return fail('semester_unverified');
          if (!proof && !receipts.has(contentTerm)) return fail('semester_mismatch');
          const times = named(['节/周']);
          const teachers = named(['教师', '任课教师']);
          const rooms = named(['上课地点', '教室', '校区/上课地点']);
          let timing = times.length === 1 ? gridTimePattern.exec(valueOf(times[0])) : null;
          if (!proof && !timing && !times.length && desktopCompatibility) {
            // 随包正方解析器也支持无 title 的「(节次) 周次」。只有独立可见字段能走此兼容路径。
            const plain = [...block.children].filter(child =>
              /^(?:SPAN|FONT)$/.test(child.tagName) && !child.hasAttribute('title') && !child.classList.contains('title'))
              .map(child => gridTimePattern.exec(text(child))).filter(Boolean);
            if (plain.length === 1) {
              [timing] = plain;
              desktopReview = true;
            }
          }
          if (!timing) return fail(desktop ? 'desktop_unverified' : 'incomplete_schedule');
          const sections = numbers(timing[1], false);
          const anchored = sections.split(',')[0] === String(Number(slot[2]));
          hasAnchor ||= anchored;
          if (!sections || (proof ? !gridSectionsMatch(proof, cell, Number(slot[1]), sections) : !anchored)) {
            return fail('incomplete_schedule');
          }
          const names = [...block.querySelectorAll('.title')];
          if (names.length !== 1 || !visible(names[0]) || teachers.length > 1 || rooms.length > 1) {
            return fail('incomplete_schedule');
          }
          if (proof && [...teachers, ...rooms].some(field =>
            !visible(field) || (field.nextElementSibling?.tagName === 'FONT' && !visible(field.nextElementSibling)))) {
            return fail('incomplete_schedule');
          }
          const teacher = valueOf(teachers[0]), room = valueOf(rooms[0]);
          const lesson = row(gridCourseName(names[0], proof), Number(slot[1]), numbers(timing[2], true), sections,
            proof ? teacher.replace(/^(?:任课)?教师\s*[:：]\s*/, '') : teacher,
            proof ? room.replace(/^(?:上课地点|教室|校区\/上课地点)\s*[:：]\s*/, '') : room);
          if (!lesson) return fail('incomplete_schedule');
          courses.push(lesson);
        }
        if (proof && blocks.length && !hasAnchor) return fail('incomplete_schedule');
      }
    }
    return courses.length ? reply(courses, contentTerm,
      desktopReview ? 'zhengfang_v9_desktop_review' : 'zhengfang_v9', proof?.externalHeading ?? null) :
      fail(desktop ? 'desktop_unverified' : 'unrecognized_page');
  }

  // 只读取查询面板中的两个学期标签。泰山以此生成待复核候选，通用旧版仅用来核对正文。
  function taishanCandidateTerm(panel) {
    const labels = ['xnm', 'xqm'].map(id => {
      const label = byId(id);
      if (label?.tagName !== 'DIV' || label.childElementCount || !panel.contains(label)) return '';
      charge(label.textContent.length);
      return label.textContent.trim();
    });
    const year = readYear(labels[0]), part = readPart(labels[1]);
    return year && part ? `${year}-${Number(year) + 1}-${part}` : '';
  }

  const looseGridText = node => [...node.childNodes].some(part =>
    part.nodeType === 3 && (part.length > 256 || !emptyCell.test(part.data.trim())));

  // 旧手机版五行详情表依次为课程、班级、地点、教师、周次。班级不进入回执。
  function legacyGridLesson(block, day, sections) {
    const [detail] = block.children;
    const body = detail?.tBodies?.[0];
    if (block.tagName !== 'DIV' || !hasRenderedArea(block) || looseGridText(block) ||
        block.children.length !== 1 || detail.tagName !== 'TABLE' || detail.children.length !== 1 ||
        !body || body.rows.length !== 5 || looseGridText(detail) || looseGridText(body)) return null;
    const fields = [...body.rows].map(tr => {
      const [cell] = tr.cells;
      const field = cell?.children[0];
      return tr.cells.length === 1 && cell.tagName === 'TD' && cell.rowSpan === 1 && cell.colSpan === 1 &&
        cell.children.length === 1 && field?.tagName === 'P' && field.classList.contains('weui-grid__label') &&
        !field.childElementCount && !looseGridText(tr) && !looseGridText(cell) ? field : null;
    });
    if (fields.some(field => !field)) return null;
    const projected = [fields[0], ...fields.slice(2)];
    if (projected.some(field => !visible(field) || getComputedStyle(field).fontSize === '0px')) return null;
    const [name, room, teacher, weeks] = projected.map(text);
    if ([name, room, teacher, weeks].some(value => omittedText.test(value))) return null;
    return row(name, day, numbers(weeks, true), sections, teacher, room);
  }

  // 已核实的旧版样式每节保留七个物理格，跨节续排格的 data 指回起节。
  function captureLegacyMobileGrid(table) {
    const periodPanel = byId('zcview'), queryPanel = byId('cx-block');
    const periodHost = byId('dx-block');
    if (periodPanel?.tagName !== 'FORM' || !periodHost || periodPanel.parentElement !== periodHost ||
        !periodPanel.contains(byId('zs')) || queryPanel?.tagName !== 'DIV' ||
        periodHost.parentElement !== queryPanel.parentElement ||
        periodHost.parentElement !== table.parentElement?.parentElement?.parentElement ||
        !visible(periodHost) || visible(periodPanel) || periodPanel.style.display !== 'none' || visible(queryPanel)) {
      return fail('week_scope_unverified');
    }
    const radios = [...document.querySelectorAll('input[type="radio"][name="radio1"]')];
    const [week, semester] = ['1', '2'].map(value => radios.find(radio => radio.value === value));
    if (radios.length !== 2 || !week || !semester || !radios.every(radio => queryPanel.contains(radio)) ||
        week.previousElementSibling?.textContent.trim() !== '周次课表' ||
        semester.previousElementSibling?.textContent.trim() !== '学期课表') return fail('week_scope_unverified');
    const body = byId('table_tb');
    const caption = taishanOldRoute ? null : table.caption;
    if (table.tagName !== 'TABLE' || !body || table.children.length !== (caption ? 2 : 1) || table.tBodies[0] !== body ||
        caption?.querySelector('table, .lesson, .timetable_con') || !hasRenderedArea(table) ||
        looseGridText(table) || looseGridText(body)) return fail('incomplete_schedule');
    // 通用入口的学期须由可见结果标题证明。泰山沿用原有查询面板候选与复核。
    const captionLabel = hasRenderedArea(caption) ? text(caption) : '';
    const term = taishanOldRoute ? taishanCandidateTerm(queryPanel) : captionLabel ? resultTermClaim(captionLabel) : '';
    if (typeof term !== 'string') return term;
    if (!term) return fail('semester_unverified');
    if (caption) {
      const title = compact(captionLabel.replace(termPattern, '').replace(/全学期|全部周次|所有周次|全周次/g, ''));
      if (!/^(?:个人|学生|我的)(?:学期)?(?:课程表|课表)$/.test(title)) return fail('unrecognized_page');
      const selected = taishanCandidateTerm(queryPanel);
      if (selected && selected !== term) return fail('semester_mismatch');
    }
    const [head, ...periods] = body.rows;
    // 该页的固定课节轴有 10 节。缺行时无法证明剩余格覆盖整个课表。
    if (!head || periods.length !== 10 || !rowsMatchDeclaration(table) || table.querySelector('a, button, [role="button"]') ||
        [...body.rows].some(tr => !hasRenderedArea(tr) || looseGridText(tr) || tr.cells.length !== 8 ||
          [...tr.cells].some(cell => cell.tagName !== 'TD' || cell.colSpan !== 1))) return fail('incomplete_schedule');
    const [corner, ...weekdays] = head.cells;
    if (!emptyCell.test(text(corner)) || [...head.cells].some(cell => cell.id || cell.rowSpan !== 1 ||
        cell.childElementCount || !hasRenderedArea(cell)) || weekdays.some((cell, index) => {
          const day = '一二三四五六日'[index], label = compact(text(cell));
          return label !== `周${day}` && label !== `星期${day}`;
        })) {
      return fail('incomplete_schedule');
    }
    const coverage = Array(7).fill(null), courses = [];
    let lastClock = '';
    for (const [index, tr] of periods.entries()) {
      const section = index + 1;
      const [axis, ...slots] = tr.cells;
      const time = /^(\d{1,2}) ([01]\d|2[0-3]):([0-5]\d):([0-5]\d)$/.exec(text(axis));
      const clock = time?.slice(2).join(':');
      if (!clock || Number(time[1]) !== section || clock <= lastClock || axis.id || axis.rowSpan !== 1 ||
          !hasRenderedArea(axis) || axis.children.length !== 1 || axis.children[0].tagName !== 'BR') {
        return fail('incomplete_schedule');
      }
      lastClock = clock;
      for (const [day, cell] of slots.entries()) {
        charge();
        const previous = coverage[day];
        const continued = previous && section <= previous.end;
        const start = continued ? previous.start : section;
        if (cell.id !== `td_${day + 1}-${section}` || cell.getAttribute('data') !== String(start) ||
            cell.rowSpan < 1 || section + cell.rowSpan - 1 > periods.length || looseGridText(cell)) {
          return fail('incomplete_schedule');
        }
        const lessons = [...cell.children];
        if (continued) {
          if (cell.rowSpan !== 1 || lessons.length) return fail('incomplete_schedule');
          continue;
        }
        if (!hasRenderedArea(cell) || (!lessons.length && cell.rowSpan !== 1)) return fail('incomplete_schedule');
        if (!lessons.length) continue;
        const end = section + cell.rowSpan - 1;
        coverage[day] = {start, end};
        const sections = Array.from({length: cell.rowSpan}, (_, offset) => section + offset).join(',');
        for (const block of lessons) {
          if (courses.length >= MAX_ROWS) return fail('capture_too_large');
          const lesson = block.classList.contains('lesson') && legacyGridLesson(block, day + 1, sections);
          if (!lesson) return fail('incomplete_schedule');
          courses.push(lesson);
        }
      }
    }
    if (!courses.length) return fail('schedule_pending');
    // 保存的页面可能保留默认周次单选。无实时学期选择时，跨课程周次须能排除单周正文。
    if (!(semester.checked && !semester.defaultChecked && !week.checked)) {
      const weeks = courses.map(course => new Set(course.zcd.split(',')));
      if ([...weeks[0]].some(week => weeks.every(course => course.has(week)))) return fail('week_scope_unverified');
    }
    return reply(courses, term, 'zhengfang_v9_mobile_review');
  }

  const officialMobileQuery =
    'https://jw.tskjxy.edu.cn/jwglxt/kbcx/xskbcx_cxXsgrkb.html?gnmkdm=N2151';
  const mobileQueryKey = /^__dawnZf_[\da-f]{8}-[\da-f]{4}-[\da-f]{4}-[\da-f]{4}-[\da-f]{12}$/i;
  const shortBlockSelector = '.Courses-content span.course-hasContent';
  const normalizedMobileText = value => value.normalize('NFKC').replace(/\s+/g, '');
  const mobileAdjustment = /^(?:【调】|\[调\]|［调］)\s*/;
  const mobileName = value => normalizedMobileText(value).replace(mobileAdjustment, '');
  const record = value => value !== null && typeof value === 'object' && !Array.isArray(value);
  const scalar = value => typeof value === 'string' ? value.trim() : typeof value === 'number' ? String(value) : '';
  const termId = (year, part) => year && part ? `${year}-${Number(year) + 1}-${part}` : '';
  const officialPart = code => code === '3' ? '1' : code === '12' ? '2' : '';
  function strictTerm(value) {
    const match = /^(20\d{2})-(20\d{2})-([12])$/.exec(scalar(value));
    return match && Number(match[2]) === Number(match[1]) + 1 ? match[0] : '';
  }

  // 每个物理行保留七列。课块仅证明星期、起节、名称和显示地点，跨节与周次由响应提供。
  function shortGridBlocks(table) {
    const wrapper = byId('courseWrapper');
    const heads = wrapper?.querySelectorAll(':scope > .Courses-head');
    const grids = wrapper?.querySelectorAll(':scope > .Courses-content');
    const weekdays = heads?.[0], grid = grids?.[0];
    if (!wrapper || wrapper.parentElement !== table || !hasRenderedArea(weekdays) || !hasRenderedArea(grid) ||
        heads.length !== 1 || grids.length !== 1 ||
        weekdays.children.length !== 7 || grid.children.length !== 10 ||
        [...weekdays.children].some((node, index) => {
          const label = weekdayPattern.exec(compact(text(node)));
          return !label || ('一二三四五六日'.indexOf(label[1] === '天' ? '日' : label[1]) !== index);
        })) return fail('incomplete_schedule');
    const blocks = [];
    const allBlocks = table.querySelectorAll('span.course-hasContent');
    if (allBlocks.length > MAX_ROWS) return fail('capture_too_large');
    for (const [index, stage] of [...grid.children].entries()) {
      const start = index + 1;
      if (stage.tagName !== 'UL' || !stage.classList.contains(`stage_${start}`) ||
          !hasRenderedArea(stage) || stage.children.length !== 7 || looseGridText(stage)) return fail('incomplete_schedule');
      for (const [column, cell] of [...stage.children].entries()) {
        if (cell.tagName !== 'LI' || !hasRenderedArea(cell) || looseGridText(cell)) return fail('incomplete_schedule');
        const indexes = new Set();
        for (const block of cell.children) {
          const key = block.getAttribute('data-k-index');
          if (blocks.length >= MAX_ROWS) return fail('capture_too_large');
          if (block.tagName !== 'SPAN' || !block.classList.contains('course-hasContent') || !hasRenderedArea(block) ||
              getComputedStyle(block).fontSize === '0px' || block.getAttribute('data-qsj') !== String(start) ||
              !/^\d{1,10}$/.test(key || '') || indexes.has(key)) return fail('incomplete_schedule');
          indexes.add(key);
          const lines = [''];
          for (const part of block.childNodes) {
            if (part.nodeType === 3) {
              charge(part.length);
              lines[lines.length - 1] += part.data;
            } else if (part.tagName === 'BR' && lines.length === 1) {
              lines.push('');
            } else return fail('incomplete_schedule');
          }
          const [label, room] = lines.map(normalizedMobileText);
          if (lines.length !== 2 || !mobileName(label) || lines.some(value => value.length > 512 || omittedText.test(value))) {
            return fail('incomplete_schedule');
          }
          blocks.push({day: column + 1, start, name: mobileName(label), room});
        }
      }
    }
    return blocks.length === allBlocks.length && blocks.length ? blocks : fail('incomplete_schedule');
  }

  // 正方同时提供学期编码与显示名。每个出现的声明都要有效并一致，只读取学期字段。
  function mobileTermClaims(dto, contentTerm) {
    const {xsxx} = dto;
    if (!record(xsxx)) return fail('unrecognized_page');
    const owns = (value, key) => Object.prototype.hasOwnProperty.call(value, key);
    const used = (value, keys) => keys.some(key => owns(value, key));
    const yearCode = ['XNM', 'XNMC'].filter(key => owns(xsxx, key)).map(key => readYear(scalar(xsxx[key])));
    const partCode = ['XQM', 'XQMMC'].filter(key => owns(xsxx, key))
      .map(key => (key === 'XQM' ? officialPart : readPart)(scalar(xsxx[key])));
    const claims = [];
    if (yearCode.length || partCode.length) {
      if (!yearCode.length || !partCode.length || [...yearCode, ...partCode].some(value => !value)) {
        return fail('semester_unverified');
      }
      for (const year of yearCode) {
        for (const part of partCode) claims.push(termId(year, part));
      }
    }
    const fieldClaim = value => termId(readYear(scalar(value.xnm)), officialPart(scalar(value.xqm)));
    if (used(dto, ['term'])) claims.push(strictTerm(dto.term));
    if (used(dto, ['xnm', 'xqm'])) claims.push(fieldClaim(dto));
    if (!claims.length || claims.some(value => !value)) return fail('semester_unverified');
    if (claims.some(value => value !== contentTerm)) return fail('semester_mismatch');
    for (const entry of dto.kbList) {
      if (!record(entry)) return fail('unrecognized_page');
      if (!used(entry, ['term', 'xnm', 'xqm'])) continue;
      const rowClaims = [];
      if (used(entry, ['term'])) rowClaims.push(strictTerm(entry.term));
      if (used(entry, ['xnm', 'xqm'])) rowClaims.push(fieldClaim(entry));
      if (rowClaims.some(value => !value)) return fail('semester_unverified');
      if (rowClaims.some(value => value !== contentTerm)) return fail('semester_mismatch');
    }
    return claims[0];
  }

  // 通过交替路径重新分配已占用的课块，避免带校区的记录优先取走别的课唯一能匹配的简称。
  function matchMobileBlocks(choices, counts) {
    const buckets = new Map([...counts].map(([key, capacity]) => [key, {capacity, rows: new Set()}]));
    const assigned = [];
    for (const [index] of choices.entries()) {
      const reached = new Map(), queue = [index];
      let free;
      for (let i = 0; i < queue.length && free === undefined; i++) {
        const row = queue[i];
        for (const key of choices[row]) {
          const bucket = buckets.get(key);
          if (!bucket || reached.has(key)) continue;
          reached.set(key, row);
          if (bucket.rows.size < bucket.capacity) {
            free = key;
            break;
          }
          for (const owner of bucket.rows) queue.push(owner);
        }
      }
      if (free === undefined) return false;
      while (free !== undefined) {
        const row = reached.get(free);
        const previous = assigned[row];
        if (previous !== undefined) buckets.get(previous).rows.delete(row);
        buckets.get(free).rows.add(row);
        assigned[row] = free;
        free = previous;
      }
    }
    return true;
  }

  const mobileSwitchOpen = value => value === true || value === 1 || value === 'true' || value === '1';

  function shortResponse(dto, snapshot, revision) {
    if (!record(dto) || dto.error || dto.success === false || dto.xnxqsfkz === true || dto.xnxqsfkz === 'true' ||
        !Array.isArray(dto.kbList)) return fail('mobile_query_failed');
    // 校方页面同时要求选课与缴费查课表开关放行，不能凭响应带有课程跳过限制。
    if (!mobileSwitchOpen(dto.xkkg) || !mobileSwitchOpen(dto.jfckbkg)) return fail('mobile_query_failed');
    if (dto.filtered === true) return fail('course_filter_active');
    if (dto.kbList.length > MAX_ROWS) return fail('capture_too_large');
    if (dto.hasMore === true || dto.truncated === true ||
        ['page', 'pageCount', 'totalPages'].some(key => key in dto && !exactCount(dto[key], 1)) ||
        ['total', 'totalCount'].some(key => key in dto && !exactCount(dto[key], dto.kbList.length))) return fail('incomplete_schedule');
    const term = mobileTermClaims(dto, snapshot.contentTerm);
    if (typeof term !== 'string') return term;
    if (dto.kbList.length !== snapshot.blocks.length) return fail('mobile_grid_mismatch');
    const slotKey = (day, start, name, room) => JSON.stringify([day, start, name, room]);
    const remaining = new Map();
    for (const block of snapshot.blocks) {
      const key = slotKey(block.day, block.start, block.name, block.room);
      remaining.set(key, (remaining.get(key) || 0) + 1);
    }
    const courses = [], choices = [];
    for (const entry of dto.kbList) {
      const [name, weeks, sections, teacher, room, campus] = ['kcmc', 'zcd', 'jcs', 'xm', 'cdmc', 'xqmc']
        .map(key => typeof entry[key] === 'string' ? entry[key].trim() : '');
      if ([name, weeks, sections, teacher, room, campus].some(value => value.length > 512 || omittedText.test(value))) {
        return fail('incomplete_schedule');
      }
      const plain = name.replace(mobileAdjustment, '');
      const adjusted = plain !== name || (scalar(dto.xskbsfxstkzt) === '1' && scalar(entry.jxbsftkbj) === '1');
      const normalizedRoom = room.normalize('NFKC'), normalizedCampus = campus.normalize('NFKC');
      const roomAfterCampus = normalizedCampus && normalizedRoom.startsWith(normalizedCampus)
        ? normalizedRoom.slice(normalizedCampus.length) : '';
      // 先核对完整校区名与空白边界，再生成简称。无边界的地点仍按完整名称匹配。
      const shortRoom = normalizedMobileText(/^\s+\S/.test(roomAfterCampus) ? roomAfterCampus : normalizedRoom);
      const fullRoom = campus && room && !normalizedMobileText(room).startsWith(normalizedMobileText(campus))
        ? `${campus} ${room}` : room;
      const day = scalar(entry.xqj);
      const lesson = row(plain && adjusted ? '【调】' + plain : plain, /^[1-7]$/.test(day) ? Number(day) : 0,
        numbers(weeks, true), numbers(sections, false), teacher, fullRoom);
      if (!lesson || !mobileName(plain)) return fail('incomplete_schedule');
      const start = Number(lesson.jcs.split(',')[0]), course = mobileName(plain);
      // 手机显示教室简称，电脑版可加校区前缀。只接受已知字段构成的两种写法。
      const shortKey = slotKey(lesson.xqj, start, course, shortRoom);
      const fullKey = slotKey(lesson.xqj, start, course, normalizedMobileText(fullRoom));
      choices.push(shortKey === fullKey ? [shortKey] : [shortKey, fullKey]);
      courses.push(lesson);
    }
    if (!matchMobileBlocks(choices, remaining)) return fail('mobile_grid_mismatch');
    const input = JSON.stringify({kbList: courses});
    if (input.length > limit || bytes(input) > limit) return fail('capture_too_large');
    return {target, mainFrame: true, kind: 'zhengfang_v9_mobile_review', input, contentTerm: term, revision};
  }

  async function readMobileResponse(response, signal) {
    const decoder = new TextDecoder('utf-8', {fatal: true});
    const reader = response.body.getReader();
    let body = '', size = 0, complete = false;
    try {
      while (!signal.aborted) {
        const chunk = await reader.read();
        if (chunk.done) {
          complete = true;
          return body + decoder.decode();
        }
        size += chunk.value.byteLength;
        if (size > limit) return fail('capture_too_large');
        body += decoder.decode(chunk.value, {stream: true});
      }
      return fail('mobile_query_failed');
    } finally {
      if (!complete) void reader.cancel().catch(() => {});
      reader.releaseLock();
    }
  }

  function startMobileQuery(snapshot, revision, key) {
    const state = revisionState();
    const usedKeys = state.mobileKeys ??= new Set();
    if (usedKeys.has(key) || key in window) return fail('schedule_pending');
    const abort = new AbortController(), initialDocument = document, initialHref = location.href;
    const current = () => document === initialDocument && window.top === window &&
      location.href === initialHref && location.origin + location.pathname === target;
    const cancel = (code = 'mobile_query_failed') => {
      if (pending) finish(fail(code));
      else if (window[key] === attempt && attempt.result && !attempt.result.error) attempt.result = fail(code);
      abort.abort();
    };
    const attempt = {result: null, cancel, dispose, isCurrent: current};
    let pending = true;
    function finish(result) {
      if (!pending) return;
      pending = false;
      clearTimeout(timeout);
      if (window[key] === attempt) attempt.result = result;
    }
    function dispose() {
      if (document !== initialDocument || state.mobileAttempt !== attempt) return;
      pending = false;
      clearTimeout(timeout);
      clearTimeout(expiry);
      attempt.result = null;
      if (window[key] === attempt) delete window[key];
      state.mobileAttempt = null;
      abort.abort();
    }

    state.mobileAttempt?.dispose();
    Object.defineProperty(window, key, {configurable: true, value: attempt});
    usedKeys.add(key);
    state.mobileAttempt = attempt;
    const timeout = setTimeout(() => cancel('mobile_query_failed'), 7500);
    // 回包后仍须保留文档清理权，防止原生尚未消费时换页或 WebView 回调丢失。
    const expiry = setTimeout(dispose, 9000);
    const [xnm, , part] = snapshot.contentTerm.split('-');
    const body = new URLSearchParams({xnm, xqm: part === '1' ? '3' : '12', kzlx: 'ck', xsdm: '', kclbdm: '', kclxdm: ''});

    // 固定地址来自站点个人课表源文件。请求只携带学期与空筛选，不跟随跳转。
    void (async () => {
      try {
        const response = await fetch(officialMobileQuery, {
          method: 'POST', mode: 'same-origin', credentials: 'same-origin', redirect: 'error', cache: 'no-store',
          referrerPolicy: 'no-referrer',
          headers: {'Content-Type': 'application/x-www-form-urlencoded;charset=UTF-8', 'X-Requested-With': 'XMLHttpRequest'},
          body, signal: abort.signal,
        });
        if (!pending) return;
        if (!current()) return cancel('entry_mismatch');
        if (!response.ok || response.redirected || response.url !== officialMobileQuery || !response.body) {
          return cancel(response.status === 401 ? 'login_required' : 'mobile_query_failed');
        }
        const source = await readMobileResponse(response, abort.signal);
        if (!pending) return;
        if (!current()) return cancel('entry_mismatch');
        if (resultRevision() !== revision) return cancel('mobile_grid_mismatch');
        if (typeof source !== 'string') return cancel(source.error);
        if (/^\s*</.test(source) && /login_slogin|<input\b[^>]*\btype\s*=\s*['"]?password\b/i.test(source)) {
          return cancel('login_required');
        }
        finish(shortResponse(JSON.parse(source), snapshot, revision));
      } catch {
        cancel('mobile_query_failed');
      }
    })();
    return true;
  }

  // 缺省保持明细提示。直接采集只消费由原生在同源主帧显式传入的操作。
  function shortMobileGrid(table) {
    if (!taishanShortRoute || !table.querySelector(shortBlockSelector) ||
        table.querySelector('table, script[type="application/json"]')) return null;
    const modes = [...(byId('tab1')?.querySelectorAll('.weui_navbar_item') || [])].filter(visible);
    const active = modes.filter(mode => mode.classList.contains('bg_blue') ||
      mode.classList.contains('weui_bar_item_on') || mode.getAttribute('aria-selected') === 'true');
    if (active.length !== 1 || active[0].getAttribute('value') !== '2' || text(active[0]) !== '学期课表' ||
        visible(table.querySelector('.rq-head'))) return fail('week_scope_unverified');
    if (mobileAction === undefined) return fail('mobile_details_required');
    if (allowMobileReview !== true || !nonce || !record(mobileAction) ||
        !['check', 'query'].includes(mobileAction.action)) return fail('entry_mismatch');
    const panel = byId('cx-block');
    if (panel?.tagName !== 'DIV') return fail('semester_unverified');
    if (visible(panel)) return fail('schedule_pending');
    const contentTerm = taishanCandidateTerm(panel);
    if (!contentTerm) return fail('semester_unverified');
    if (mobileAction.action === 'query') {
      if (typeof mobileAction.key !== 'string' || !mobileQueryKey.test(mobileAction.key)) return fail('entry_mismatch');
      if (mobileAction.term !== '' && !strictTerm(mobileAction.term)) return fail('semester_unverified');
      if (mobileAction.term && mobileAction.term !== contentTerm) return fail('semester_mismatch');
    }
    const blocks = shortGridBlocks(table);
    if (!Array.isArray(blocks)) return blocks;
    const revision = resultRevision();
    if (mobileAction.action === 'check') {
      return {target, mainFrame: true, kind: 'zhengfang_v9_mobile_snapshot', contentTerm, revision};
    }
    return startMobileQuery({contentTerm, blocks}, revision, mobileAction.key);
  }

  function controlsGrid(element) {
    const ids = element.getAttribute('aria-controls').trim().split(/\s+/);
    return ids.some(id => {
      const panel = id && byId(id);
      // 显式控制目标与课表须在同一包含链上，旁栏独立区域可使用自己的控件。
      return panel && (root.contains(panel) || panel.contains(root));
    });
  }

  function linkedGridControl(control) {
    if (root.contains(control)) return true;
    for (let part = control.closest('[aria-controls]'); part; part = part.parentElement?.closest('[aria-controls]')) {
      if (controlsGrid(part)) return true;
    }
    return [...control.querySelectorAll('[aria-controls]')].some(controlsGrid);
  }

  function timetablePageLink(control) {
    const href = control.getAttribute('href');
    if (!href || !/^(?:next|prev)$/i.test(control.getAttribute('rel') || '')) return false;
    try {
      const url = new URL(control.href || href, target);
      return url.origin + url.pathname === target && pageKeys.some(key => url.searchParams.has(key));
    } catch {
      return false;
    }
  }

  // 旁栏只有在未指向课表时才能排除。电脑版还允许课表外无关联的隐藏控件。
  function gridPager(control) {
    const marked = control.getAttribute('data-has-more') === 'true';
    if (linkedGridControl(control) || timetablePageLink(control)) return true;
    if (control.closest('aside, [role="complementary"]')) return false;
    return !desktopCompatibility || visible(control) || (marked && visible(control.parentElement));
  }

  function isSemesterForm(form) {
    return form && [byId('xnm'), byId('xqm')].some(select => select &&
      (select.form === form || form.contains(select)));
  }

  function gridFilter(control) {
    if (linkedGridControl(control)) return true;
    const semesterForm = isSemesterForm(control.form || control.closest('form'));
    if (semesterForm && control.getAttribute('name') === 'kcmc' && visible(control.parentElement)) return true;
    if (control.getAttribute('data-filter-active') === 'true' && visible(control.parentElement) &&
        !control.closest('aside, [role="complementary"]')) return true;
    if (!visible(control)) return false;
    if (control.classList.contains('course-filter') || control.getAttribute('data-filter-active') === 'true') return true;
    if (control.closest('header, [role="banner"], aside, [role="complementary"]')) return false;
    if (semesterForm) return true;
    const parent = root.parentElement;
    return parent && !/^(?:BODY|HTML|MAIN|FORM)$/.test(parent.tagName) && parent.contains(control);
  }

  function unrelatedSidebarSearch(control) {
    return control.closest('aside, [role="complementary"]') && !linkedGridControl(control) &&
      !isSemesterForm(control.form || control.closest('form')) &&
      control.getAttribute('name') !== 'kcmc' && !control.classList.contains('course-filter') &&
      control.getAttribute('data-filter-active') !== 'true';
  }

  function emptyDesktopShell() {
    const form = byId('ajaxForm');
    if (form?.tagName !== 'FORM' || byId('shcPDF')?.tagName !== 'BUTTON' ||
        !['xnm', 'xqm'].every(id => {
          const control = byId(id);
          return control?.tagName === 'SELECT' && (control.form === form || form.contains(control));
        })) return false;
    const primary = byId('table1'), secondary = byId('table2');
    return primary?.classList.contains('active') && [primary, secondary].every(pane =>
      pane?.tagName === 'DIV' && pane.classList.contains('tab-pane') && !pane.childElementCount && !pane.textContent.trim()) &&
      ![...document.querySelectorAll(personalHeadings)].some(node => {
        const heading = text(node);
        return other.test(heading) || nonPersonal.test(compact(heading));
      });
  }

  try {
    if ([...document.querySelectorAll('input[type=password]')].some(visible)) return fail('login_required');
    if (!root) return fail(pc && !(allowDesktopReview && emptyDesktopShell()) ? 'unrecognized_page' : 'schedule_pending');
    if (document.readyState === 'loading' ||
        [...document.querySelectorAll('[aria-busy="true"], [role="progressbar"]')].some(visible)) {
      return fail('schedule_pending');
    }
    // 控件未刷新或搜索框已清空时仍可能显示上次结果，不能把控件的当前值当成回执。
    const query = location.search ? new URLSearchParams(location.search) : null;
    const filters = [...document.querySelectorAll(filterControls)];
    const namedFilter = byId('kcmc');
    const pagers = [...document.querySelectorAll(pageControls)];
    const allowSidebarSearch = modern || (!taishanOldRoute && (legacy || legacyGridLayout));
    const hasFilter = namedFilter?.tagName === 'INPUT' ||
      filters.some(control => !allowSidebarSearch || !unrelatedSidebarSearch(control));
    if (['kcmc', 'filter', 'keyword', 'search'].some(key => query?.has(key)) || (desktopCompatibility ?
      (namedFilter?.tagName === 'INPUT' && (!namedFilter.parentElement || visible(namedFilter.parentElement))) ||
      filters.some(gridFilter) : hasFilter)) return fail('course_filter_active');
    if (pageKeys.some(key => query?.has(key)) || pagers.some(gridPager)) return fail('incomplete_schedule');
    const weekTab = byId('tab1')?.querySelector('.weui_navbar_item[value="1"]');
    if (visible(byId('zcview')) || (text(weekTab) === '周课表' &&
        (weekTab.getAttribute('aria-selected') === 'true' || weekTab.classList.contains('weui_bar_item_on') ||
          weekTab.classList.contains('bg_blue')))) {
      return fail('week_scope_unverified');
    }
    if (legacy && !legacyGridLayout) {
      const modes = [...document.querySelectorAll('input[type="radio"][name="radio1"]')]
        .filter(input => visible(input.parentElement));
      const termMode = modes.find(input => text(input.previousElementSibling) === '学期课表');
      if (termMode && modes.some(input => input !== termMode && input.checked)) return fail('week_scope_unverified');
    }
    if (!visible(root)) return fail('schedule_pending');
    if ([...root.querySelectorAll('a, button, [role="button"]')].some(control => omittedText.test(text(control)))) {
      return fail('incomplete_schedule');
    }
    if (legacyGridLayout) return captureLegacyMobileGrid(root);
    if (modern) {
      const shortGrid = shortMobileGrid(root);
      if (shortGrid) return shortGrid;
    }
    const nested = [...root.querySelectorAll('table')];
    const tables = root.tagName === 'TABLE' ? [root, ...nested] : nested;
    if (tables.length > 1) return fail('incomplete_schedule');
    if (modern) {
      const blocks = root.querySelectorAll(':scope > script[type="application/json"]');
      if (blocks.length) {
        const headings = [...root.querySelectorAll(':scope > h1, :scope > h2, :scope > h3, :scope > [role="heading"]')]
          .filter(visible);
        if (blocks.length !== 1 || headings.length !== 1 || tables.length || root.children.length !== 2) {
          return fail('incomplete_schedule');
        }
        const contentTerm = resultTerm(text(headings[0]));
        if (typeof contentTerm !== 'string') return contentTerm;
        return reply(dtoCourses(blocks[0].textContent, contentTerm), contentTerm);
      }
    }
    if (!tables.length) {
      const first = root.firstChild;
      const unknown = root.childElementCount || first?.length > 256 || (first?.nodeType === 3 && first.data.trim());
      return fail(unknown ? 'unrecognized_page' : 'schedule_pending');
    }
    const table = tables[0];
    if (table.tagName !== 'TABLE') return fail(desktop ? 'desktop_unverified' : 'unrecognized_page');
    if (!table.rows.length) return fail('schedule_pending');
    if (table.rows.length > MAX_ROWS + 2) return fail('capture_too_large');
    const tableHasArea = hasRenderedArea(table);
    // 泰山主网格的外框可能只有零宽零高矩形，仍须逐行、逐格复核且不得进入通用路径。
    const frameRects = !tableHasArea && desktopCompatibility && taishanDesktopRoute &&
      table === root && table === desktopGrid && visible(table) ? [...table.getClientRects()] : [];
    const zeroTaishanGridFrame = frameRects.length > 0 &&
      frameRects.every(rect => rect.width === 0 && rect.height === 0);
    if ((!tableHasArea && !zeroTaishanGridFrame) || !rowsMatchDeclaration(table) ||
        [...table.rows].some(row => {
          const [cell] = row.cells;
          const emptyEnd = desktopCompatibility && visible(row) && (!cell ||
            (row.cells.length === 1 && cell.colSpan >= 8 && visible(cell) && !cell.childElementCount &&
              emptyCell.test(cell.textContent.trim())));
          return !emptyEnd && !hasRenderedArea(row);
        })) return fail('incomplete_schedule');
    if (desktopCompatibility) {
      const weeks = byId('zs');
      const weekLabel = visible(weeks) && weeks.tagName === 'SELECT' ? weeks.selectedOptions[0]?.label || '' : text(weeks);
      const list = byId('kblist_table');
      const hasVisibleList = visible(list);
      if (hasVisibleList && !inactiveTaishanDesktopList(table, list)) return fail('desktop_unverified');
      const selectedMode = [...document.querySelectorAll(modeControls)]
        .some(control => /^(?:周课表|按周查看|周视图)$/.test(text(control)));
      if (selectedMode || singleWeek.test(weekLabel) || desktopWeek.test(weekLabel) ||
          (/^[0-9]{1,2}$/.test(weekLabel.trim()) && Number(weekLabel) > 0)) return fail('week_scope_unverified');
      const reviewed = reviewDesktopGrid(table);
      if (reviewed !== null) return reviewed;
      if (zeroTaishanGridFrame) return fail('incomplete_schedule');
      if (hasVisibleList) return fail('desktop_unverified');
      // 无星期轴的既有严格布局保留原作用域与逐课学期校验。
      if (hasFilter) return fail('course_filter_active');
    }
    // 新版可按多个表体分组。每组必须有正文，每一行仍须独立证明学期并通过完整列校验。
    if (modern && table.caption && table.tHead?.rows.length === 1 && table.tBodies.length) {
      const contentTerm = resultTerm(text(table.caption));
      if (typeof contentTerm !== 'string') return contentTerm;
      const bodies = [...table.tBodies];
      if (table.tFoot?.rows.length || bodies.some(body => !body.rows.length)) return fail('incomplete_schedule');
      const rows = [table.tHead.rows[0], ...bodies.flatMap(body => [...body.rows])];
      if (rows.length !== table.rows.length) return fail('incomplete_schedule');
      return reply(listCourses(rows, contentTerm) ?? fail('unrecognized_page'), contentTerm);
    }
    // 旧布局的正文首行作为范围和学期证据时，必须与课程在同一个 tbody。
    const [heading, ...rows] = table.rows;
    if (!rows.length) return fail('schedule_pending');
    const resultBody = heading.parentElement;
    if (resultBody.tagName !== 'TBODY' || rows.some(tr => tr.parentElement !== resultBody)) {
      return fail('incomplete_schedule');
    }
    if (heading.cells.length !== 1) return fail(desktop ? 'desktop_unverified' : 'incomplete_schedule');
    const contentTerm = resultTerm(text(heading));
    if (typeof contentTerm !== 'string') return contentTerm;
    const courses = listCourses(rows, contentTerm);
    return courses === null ? captureGrid(table, rows, contentTerm) : reply(courses, contentTerm);
  } catch (error) {
    return fail(error instanceof RangeError ? 'capture_too_large' : 'unrecognized_page');
  }
})
