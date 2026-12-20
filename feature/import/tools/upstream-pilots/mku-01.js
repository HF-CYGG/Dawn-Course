/*
 * 改编自 Mutx163/qingyu_warehouse@708cf9f20e568529e6c1c8966efa68e7adca41db resources/MKU/mku.js
 * 上游维护者 Mutx163
 *
 * MIT License
 *
 * Copyright (c) 2025 星河欲转
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

// 输入 MKU 已定位星期和大节的表格字段投影，保留同格多门课及跳周。
function scheduleHtmlParser(jsonText) {
  const input = JSON.parse(jsonText);
  if (!Array.isArray(input.rows) || !input.rows.length || input.rows.length > 2000) throw new Error("invalid_rows");
  // 自动适配只替换这两个经边界和实测形状回放的分钟数。
  const sectionMinutes = 45;
  const breakMinutes = 10;
  function weekSet(text) {
    const values = new Set();
    for (const piece of text.split(/[,，、]/)) {
      const bounds = piece.trim().match(/^(\d{1,2})(?:\s*[-~～]\s*(\d{1,2}))?\s*(?:[（(]([单双])[）)]|([单双]))?$/);
      if (!bounds) throw new Error("invalid_weeks");
      const first = Number(bounds[1]);
      const last = Number(bounds[2] || bounds[1]);
      const parity = bounds[3] || bounds[4];
      if (first < 1 || last < first || last > 53) throw new Error("invalid_weeks");
      for (let week = first; week <= last; week++) {
        if (!parity || week % 2 === Number(parity === "单")) values.add(week);
      }
    }
    if (!values.size) throw new Error("invalid_weeks");
    return [...values].sort((a, b) => a - b);
  }
  function clock(value) {
    const match = /^(\d{1,2}):(\d{2})$/.exec(value);
    if (!match || Number(match[1]) > 23 || Number(match[2]) > 59) return NaN;
    return Number(match[1]) * 60 + Number(match[2]);
  }
  const formatClock = value => String(Math.floor(value / 60)).padStart(2, "0") + ":" + String(value % 60).padStart(2, "0");

  // 只有返回的连堂时刻与上游声明的课长及休息时长吻合时才推导，不使用静态兜底表。
  function sectionTimes(blocks) {
    if (!Array.isArray(blocks) || blocks.length > 64) return undefined;
    const times = [];
    let previousEnd = -1;
    for (const block of blocks.slice().sort((a, b) => a.from - b.from)) {
      const start = clock(block.start);
      const end = clock(block.end);
      const count = block.to - block.from + 1;
      if (block.from !== times.length + 1 || count < 1 || block.to > 64 || start < previousEnd ||
          end - start !== count * sectionMinutes + (count - 1) * breakMinutes) return undefined;
      for (let index = 0; index < count; index++) {
        const minute = start + index * (sectionMinutes + breakMinutes);
        times.push({startTime: formatClock(minute), endTime: formatClock(minute + sectionMinutes)});
      }
      previousEnd = end;
    }
    return times.length ? times : undefined;
  }

  const courses = input.rows.map(row => {
    // 兼容单周、双周、跳周和跨节。显式节次优先于所在大节标签。
    const match = row.time.match(/^([\d\s,，、~～单双()（）-]+)周(?:\s*[（(]?([单双])周?[）)]?)?\s*(?:[\[［]\s*(\d{1,2})(?:\s*[-~～]\s*(\d{1,2}))?\s*节\s*[\]］])?$/);
    if (!match || !row.name || !Number.isInteger(row.day) || row.day < 1 || row.day > 7) throw new Error("invalid_course");
    const start = match[3] ? Number(match[3]) : row.from;
    const end = match[3] ? Number(match[4] || match[3]) : row.to;
    if (!Number.isInteger(start) || !Number.isInteger(end) || start < 1 || end < start || end > 64) {
      throw new Error("invalid_course");
    }
    const weeks = weekSet(match[1]).filter(week => !match[2] || week % 2 === Number(match[2] === "单"));
    if (!weeks.length) throw new Error("invalid_weeks");
    return {
      name: row.name, teacher: row.teacher, position: row.position, day: row.day, weeks,
      sections: Array.from({length: end - start + 1}, (_, index) => start + index)
    };
  });
  return {courses, sectionTimes: sectionTimes(input.sectionTimes), semesterStartDate: input.semesterStartDate,
    totalWeeks: input.totalWeeks};
}
