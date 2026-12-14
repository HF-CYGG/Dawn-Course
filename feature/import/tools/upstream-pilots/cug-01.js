/*
 * 改编自 ShiGuangSchedule/shiguang_warehouse@54f1603e446645b2a6d712be3b5e7d619f27d8ed resources/CUG/cug.js
 * 上游维护者 kncatl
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

// 输入 CUG kbList 的字段投影。严格展开单双周、组合周次和节次，坏课段使本次预览失败。
function scheduleHtmlParser(jsonText) {
  const input = JSON.parse(jsonText);
  if (!Array.isArray(input.rows) || !input.rows.length || input.rows.length > 2000) throw new Error("invalid_rows");
  function weeks(text) {
    const values = new Set();
    const normalized = text.replace(/（/g, "(").replace(/）/g, ")").replace(/周/g, "");
    for (const part of normalized.split(/[,，、]/)) {
      const span = part.trim().match(/^(\d{1,2})(?:\s*[-~～]\s*(\d{1,2}))?\s*(?:\(([单双])\))?$/);
      if (!span) throw new Error("invalid_weeks");
      const start = Number(span[1]);
      const end = Number(span[2] || span[1]);
      if (start < 1 || end < start || end > 53) throw new Error("invalid_weeks");
      for (let week = start; week <= end; week++) {
        if (!span[3] || week % 2 === Number(span[3] === "单")) values.add(week);
      }
    }
    if (!values.size) throw new Error("invalid_weeks");
    return [...values].sort((a, b) => a - b);
  }
  const courses = input.rows.map(row => {
    const span = row.jcs.match(/^(\d{1,2})(?:\s*-\s*(\d{1,2}))?$/);
    const day = /^[1-7]$/.test(row.xqj) ? Number(row.xqj) : 0;
    if (!span || !day || !row.kcmc) throw new Error("invalid_course");
    const start = Number(span[1]);
    const end = Number(span[2] || span[1]);
    if (start < 1 || end < start || end > 64) throw new Error("invalid_course");
    const position = row.xqmc && row.cdmc && !row.cdmc.includes(row.xqmc)
      ? row.xqmc + " " + row.cdmc : row.cdmc || row.xqmc;
    return {
      name: row.kcmc, teacher: row.xm, position, day, weeks: weeks(row.zcd),
      sections: Array.from({length: end - start + 1}, (_, index) => start + index)
    };
  });
  return {courses, semesterStartDate: input.semesterStartDate};
}
