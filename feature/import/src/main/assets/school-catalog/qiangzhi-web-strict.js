// 只在手动强智网页的隔离运行时追加到随包解析器。共享脚本的其他调用保留原有容错。
function (maxWeeks, maxSections) {
  const builtInWeeks = parseWeeks;
  const builtInWeekText = extractWeeksStr;
  const builtInName = extractName;
  const builtInRows = parseQiangZhi;

  function ranges(text, limit) {
    const spans = [];
    for (const part of text.split(/[,，、;；]/)) {
      const match = /^(\d+)(?:-(\d+))?$/.exec(part);
      if (!match) return null;
      const start = Number(match[1]);
      const end = Number(match[2] || match[1]);
      if (start < 1 || end < start || end > limit) return null;
      spans.push([start, end]);
    }
    return spans;
  }

  // 同时读取前后单双周标记和未截断的周次字段，验证既有提取器选中的数值来自完整字段。
  const weekSpan = String.raw`\d+(?:\s*[-至~～—–－]\s*\d+)?`;
  const weekUnit = String.raw`周(?![数次])`;
  const weekList = String.raw`${weekSpan}(?:\s*(?:${weekUnit})?\s*[,，、;；]\s*${weekSpan})*`;
  const parity = String.raw`(?:[（(\[|/／｜]\s*[单双]\s*周?\s*[）)\]]?|[单双]周)`;
  const before = String.raw`(?:${parity}\s*)?`;
  const after = String.raw`(?:\s*${parity})?`;
  const label = String.raw`周\s*[数次]\s*[:：]?`;
  const endOfClaim = String.raw`(?!\s*(?:\d|[-至~～—–－]|[,，、;；]\s*\d))`;
  const labeled = String.raw`${label}\s*${before}(${weekList})(?:\s*${weekUnit})?${after}${endOfClaim}`;
  const unlabeled = String.raw`${before}(${weekList})\s*${weekUnit}${after}${endOfClaim}`;
  const weekClaims = new RegExp(`${labeled}|${unlabeled}`, 'g');
  const weekLabels = new RegExp(label, 'g');
  extractWeeksStr = function (text) {
    const source = String(text ?? '');
    const claims = [...source.matchAll(weekClaims)];
    const values = claims.map(claim => stripWeekNoise(claim[1] || claim[2]));
    const selected = builtInWeekText(source);
    if (claims.filter(claim => claim[1]).length !== [...source.matchAll(weekLabels)].length ||
        values.some(value => !ranges(value, maxWeeks)) || (selected && !values.includes(stripWeekNoise(selected)))) {
      reportDropped('no_weeks');
      return '';
    }
    return selected;
  };
  parseWeeks = function (text) {
    if (ranges(stripWeekNoise(text), maxWeeks)) return builtInWeeks(text);
    reportDropped('no_weeks');
    return [];
  };
  parseSections = function (text) {
    const normalized = text.replace(/节次[:：]?|[第节\s()（）]/g, '').replace(/[至~～—–－]/g, '-');
    const spans = ranges(normalized, maxSections);
    if (!spans) {
      reportDropped('no_sections');
      return [];
    }
    const values = new Set();
    for (const [start, end] of spans) for (let section = start; section <= end; section++) values.add(section);
    return [...values].sort((left, right) => left - right);
  };

  // 借用既有网格和列表识别。在去重前比较候选和结果，捕捉解析器静默跳过的已知课槽。
  parseQiangZhi = function (html) {
    let candidates = 0;
    extractName = function (block) {
      const name = builtInName(block);
      if (name || (/\bclass=["'](?:timetable_con|title)\b/i.test(block) && normalizeText(block))) candidates++;
      return name;
    };
    try {
      const courses = builtInRows(html);
      if (courses.length < candidates) reportDropped('no_sections');
      return courses;
    } finally {
      extractName = builtInName;
    }
  };
}
