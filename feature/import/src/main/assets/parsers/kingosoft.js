/**
 * @version 3
 * 青果 (Kingosoft) 教务系统解析脚本
 * 适配 Dawn Course 架构 (QuickJS 环境，无 DOM API)
 *
 * 功能：
 * 1. 解析 HTML 表格结构，提取课程数据
 * 2. 智能识别表头 (星期几)，解决不同学校课表格式差异
 * 3. 兼容旧版逻辑 (class="td") 作为兜底方案
 * 4. 清洗数据 (去除 &nbsp;, HTML 标签) 并转换为标准格式
 * 
 * 依赖: common_parser_utils.js
 */

function scheduleHtmlParser(html) {
    var projection = parseTimetableProjection(html);
    if (projection !== null) return projection;
    var cleanHtml = html.replace(/[\r\n]/g, "");
    var tables = cleanHtml.match(/<table\b[^>]*>[\s\S]*?<\/table>/gi) || [cleanHtml];
    var courses = [];
    for (var i = 0; i < tables.length; i++) {
        var rows = timetableRows(tables[i]);
        var list = parseListTable(rows);
        if (list !== null) {
            courses = courses.concat(list);
            continue;
        }
        var grid = parseKingoGrid(rows);
        courses = courses.concat(grid === null ? parseWithLegacyLogic(tables[i]) : grid);
    }
    return dedupeIdenticalLessons(courses);
}

function parseKingoGrid(rows) {
    var courses = [];
    var days = null;
    var timeHeading = /^(?:上课)?(?:时间|时段|节次|节数|星期)(?:\s*[/／]\s*(?:星期|节次))?$/;
    for (var r = 0; r < rows.length; r++) {
        var cells = rows[r].cells;
        var headers = {};
        var explicitDay = false;
        var explicitDayHeading = false;
        var onlyAxisLabels = true;
        for (var c = 0; c < cells.length; c++) {
            var heading = cells[c];
            var label = stripTags(heading.html);
            var day = timetableHeaderDay(label);
            var dayColumn = day && heading.width === 1;
            if (dayColumn) headers[heading.column] = day;
            if (dayColumn && /^(?:星期|周)/.test(label)) {
                explicitDay = true;
                explicitDayHeading = heading.isHeader;
            } else if (label && !timeHeading.test(label)) {
                onlyAxisLabels = false;
            }
        }
        var dayCount = Object.keys(headers).length;
        // 单星期的普通单元格需要整行表头语境，避免把明细中的星期当成列标题。
        if (dayCount >= 2 || (dayCount === 1 && explicitDay && (explicitDayHeading || onlyAxisLabels))) {
            days = headers;
            continue;
        }
        if (!days) continue;
        for (var i = 0; i < cells.length; i++) {
            var cell = cells[i];
            var cellDay = days[cell.column];
            // 跨多个星期的单元格不提供明确的上课日。
            if (!cellDay || cell.width !== 1) continue;
            courses = courses.concat(parseCell(cell.html, cellDay));
        }
    }
    return days ? courses : null;
}

/**
 * 旧版解析逻辑 (Fallback)
 */
function parseWithLegacyLogic(html) {
    var courses = [];
    var cleanHtml = html.replace(/[\r\n]/g, "");
    var trRegex = /<tr[^>]*>(.*?)<\/tr>/gi;
    var trMatch;
    
    while ((trMatch = trRegex.exec(cleanHtml)) !== null) {
        var trContent = trMatch[1];
        var tdRegex = /<td[^>]*class=["']?td["']?[^>]*>(.*?)<\/td>/gi;
        var tdMatch;
        var dayIndex = 0; 
        
        while ((tdMatch = tdRegex.exec(trContent)) !== null) {
            var cellContent = tdMatch[1];
            var day = dayIndex + 1;
            
            var parsedList = parseCell(cellContent, day);
            if (parsedList && parsedList.length > 0) {
                for(var k=0; k<parsedList.length; k++) {
                    courses.push(parsedList[k]);
                }
            }
            dayIndex++;
        }
    }
    return courses;
}

/**
 * 解析单个单元格内容
 */
function parseCell(cellContent, day) {
    // [Proactive Compatibility] 尝试使用新版正方/强智逻辑解析
    if (cellContent.indexOf('class="timetable_con"') !== -1 || 
        (cellContent.indexOf('title=') !== -1 && cellContent.indexOf('教师') !== -1)) {
        var zfCourses = parseZhengfangStyleCell(cellContent, day);
        if (zfCourses && zfCourses.length > 0) {
            return zfCourses;
        }
    }

    var results = [];
    var contentBlocks = [];
    
    // 1. 分块处理
    if (cellContent.indexOf("<div") !== -1) {
        var divRegex = /<div[^>]*>(.*?)<\/div>/gi;
        var divMatch;
        while ((divMatch = divRegex.exec(cellContent)) !== null) {
            contentBlocks.push(divMatch[1]);
        }
    } else {
        if (cellContent.indexOf("div_nokb") === -1) {
            contentBlocks.push(cellContent);
        }
    }
    
    // 2. 遍历每个内容块解析课程详情
    for (var i = 0; i < contentBlocks.length; i++) {
        var block = contentBlocks[i];
        if (!block || block.indexOf("div_nokb") !== -1 || block.trim().length === 0) continue;
        
        // 提取课程名: 通常在 <font> 标签中
        var nameMatch = /<font[^>]*>(.*?)<\/font>/i.exec(block);
        var name = nameMatch ? stripTags(nameMatch[1]) : "";
        if (!name) name = extractName(block);
        if (!name) {
            var blockText = stripTags(block);
            var textParts = blockText.split(/[\r\n]/g);
            for (var tp = 0; tp < textParts.length; tp++) {
                var t = textParts[tp].trim();
                if (t) {
                    name = t;
                    break;
                }
            }
        }
        if (!name) continue;
        
        // 移除课程名，剩余部分包含：教师、周次、节次、地点
        var remaining = block.replace(/<font[^>]*>.*?<\/font>/i, "");
        // 使用 <br> 分割剩余信息
        var parts = remaining.split(/<br\s*\/?>/gi);
        
        var teacher = "";
        var weeksStr = "";
        var sectionsStr = "";
        var location = "";
        
        for (var j = 0; j < parts.length; j++) {
            var p = stripTags(parts[j]);
            if (!p) continue;
            
            // 匹配周次和节次: 格式如 "1-16[1-2]" 或 "1,3,5[1-2]"
            var timeMatch = /([0-9,\-]+)\s*(?:周|周次)?\s*[\[\(（]\s*([0-9,\-]+)\s*(?:节|节次)?\s*[\]\)）]/.exec(p);
            if (timeMatch) {
                weeksStr = timeMatch[1];   // 捕获组 1: 周次
                sectionsStr = timeMatch[2]; // 捕获组 2: 节次
                continue;
            }
            if (!weeksStr) weeksStr = extractWeeksStr(p);
            if (!sectionsStr) sectionsStr = extractSectionsStr(p);
            
            // 增强：通过关键字识别地点
            if (!location && /楼|室|馆|区|号|座|园|部/.test(p)) {
                location = p;
                continue;
            }
            
            // 简单的位置/教师推断逻辑
            if (!weeksStr && !teacher) teacher = p; 
            else if (weeksStr && !location) location = p; 
            else if (!teacher) teacher = p; 
        }
        
        if (!weeksStr) weeksStr = extractWeeksStr(stripTags(remaining));
        if (!sectionsStr) sectionsStr = extractSectionsStr(stripTags(remaining));

        if (name && weeksStr && sectionsStr) {
            var kWeeks = parseWeeks(weeksStr); // 使用通用 parseWeeks
            var kSections = parseSections(sectionsStr); // 使用通用 parseSections
            if (kWeeks.length > 0 && kSections.length > 0) {
                results.push({
                    name: name,
                    teacher: teacher,
                    position: location,
                    day: day,
                    weeks: kWeeks,
                    sections: kSections
                });
            } else if (kWeeks.length === 0) {
                reportDropped("no_weeks");
            } else {
                reportDropped("no_sections");
            }
        } else if (!weeksStr) {
            // name 在函数开头已用 if (!name) continue 保证非空
            reportDropped("no_weeks");
        } else if (!sectionsStr) {
            reportDropped("no_sections");
        }
    }
    return results;
}

/**
 * [Proactive Compatibility] Zhengfang-style Parsing Logic
 * Uses common helpers
 */
function parseZhengfangStyleCell(cellContent, day) {
    var courses = [];
    var blocks = [];
    
    if (cellContent.indexOf('class="timetable_con"') !== -1) {
        var parts = cellContent.split(/<div\s+class=["']?timetable_con/i);
        for (var i = 1; i < parts.length; i++) {
            blocks.push('<div class="timetable_con' + parts[i]);
        }
    } else {
        blocks.push(cellContent);
    }

    for (var i = 0; i < blocks.length; i++) {
        var blockHtml = blocks[i];
        // Use common helpers
        var name = extractName(blockHtml);
        var teacher = extractTextByTitle(blockHtml, "教师");
        if (!teacher) teacher = extractTextByTitle(blockHtml, "任课教师");
        if (teacher) teacher = teacher.replace(/教师\s*[:：]?\s*/g, "").replace(/任课教师\s*[:：]?\s*/g, "").trim();
        
        var location = extractTextByTitle(blockHtml, "上课地点");
        if (!location) location = extractTextByTitle(blockHtml, "教室");
        if (!location) location = extractTextByTitle(blockHtml, "校区/上课地点");
        if (location) location = location.replace(/上课地点\s*[:：]?\s*/g, "").replace(/教室\s*[:：]?\s*/g, "").replace('泰山科技学院', '').trim();
        
        var weeksStr = "";
        var sectionsStr = "";
        var timeText = extractTextByTitle(blockHtml, "节/周");
        if (timeText) {
            sectionsStr = extractSectionsStr(timeText);
            weeksStr = extractWeeksStr(timeText);
        }
        
        if (!name && !teacher && !weeksStr) continue;

        // Fallback extraction
        if (!teacher || !location || !weeksStr || !sectionsStr) {
            var text = normalizeText(blockHtml);
            if (!teacher) {
                var tm = /教师\s*[:：]?\s*([^\s/，,;；]+)/.exec(text);
                if (tm) teacher = tm[1].trim();
                if (!teacher) {
                    var tm2 = /(教师|任课教师)\s*[:：]?\s*([\s\S]*?)(?=周数|节次|上课地点|教室|校区|$)/.exec(text);
                    if (tm2) teacher = tm2[2].trim();
                }
            }
            if (!location) {
                var lm = /上课地点\s*[:：]?\s*([^教师周数节次校区]+)/.exec(text);
                if (lm) location = lm[1].trim();
                if (!location) {
                    var lm2 = /(上课地点|教室)\s*[:：]?\s*([\s\S]*?)(?=教师|周数|节次|校区|$)/.exec(text);
                    if (lm2) location = lm2[2].trim();
                }
            }
            if (!weeksStr) weeksStr = extractWeeksStr(text);
            if (!sectionsStr) sectionsStr = extractSectionsStr(text);
        }

        if (name && weeksStr && sectionsStr) {
            var weeks = parseWeeks(weeksStr);
            var sections = parseSections(sectionsStr);
            if (weeks.length > 0 && sections.length > 0) {
                courses.push({
                    name: name,
                    teacher: teacher,
                    position: location,
                    day: day,
                    weeks: weeks,
                    sections: sections
                });
            } else if (weeks.length === 0) {
                reportDropped("no_weeks");
            } else {
                reportDropped("no_sections");
            }
        } else if (name && !weeksStr) {
            reportDropped("no_weeks");
        }
    }
    return courses;
}

function parseListTable(rows) {
    var indexMap = null;
    var courses = [];
    for (var r = 0; r < rows.length; r++) {
        var cells = rows[r].columns.map(function (cell) { return cell.html; });
        var candidate = buildHeaderIndex(cells);
        if (candidate.name >= 0 && candidate.day >= 0 && (candidate.weeks >= 0 || candidate.sections >= 0)) {
            indexMap = candidate;
            continue;
        }
        if (!indexMap) continue;
        var nameText = getCellText(cells, indexMap.name);
        if (!nameText) continue;
        var teacher = getCellText(cells, indexMap.teacher);
        var location = getCellText(cells, indexMap.location);
        var weeksText = getCellText(cells, indexMap.weeks);
        var sectionsText = getCellText(cells, indexMap.sections);
        var dayText = getCellText(cells, indexMap.day);
        var rowText = stripTags(cells.join(" "));
        var day = parseDayFromText(dayText);

        if (!weeksText) weeksText = extractWeeksStr(rowText);
        if (!sectionsText) sectionsText = extractSectionsStr(weeksText) || extractSectionsStr(rowText);
        var weeks = parseWeeks(weeksText);
        var sections = timetableSections(sectionsText);
        if (!day || !weeks.length || !sections.length) {
            reportDropped(!day ? "no_day" : !weeks.length ? "no_weeks" : "no_sections");
            continue;
        }
        courses.push({
            name: nameText, teacher: teacher, position: location, day: day, weeks: weeks, sections: sections
        });
    }
    return indexMap ? courses : null;
}

function getCellText(cells, index) {
    if (index === undefined || index === null || index < 0) return "";
    if (index >= cells.length || cells[index] === undefined) return "";
    return stripTags(cells[index]);
}

function buildHeaderIndex(headerCells) {
    var indexMap = {
        name: -1,
        teacher: -1,
        location: -1,
        weeks: -1,
        sections: -1,
        day: -1
    };
    for (var i = 0; i < headerCells.length; i++) {
        var text = getCellText(headerCells, i);
        if (indexMap.name === -1 && /^(?:课程(?:名称|名)?|科目(?:名称|名)?)$/.test(text)) indexMap.name = i;
        if (indexMap.teacher === -1 && /教师|任课|讲师/.test(text)) indexMap.teacher = i;
        if (indexMap.location === -1 && /地点|教室|校区|上课地点/.test(text)) indexMap.location = i;
        if (indexMap.weeks === -1 && /周次|周数/.test(text)) indexMap.weeks = i;
        if (indexMap.sections === -1 && /^(?:节次|节数|节|上课节次)$/.test(text)) indexMap.sections = i;
        if (indexMap.day === -1 && /星期|周几|星期几|上课日/.test(text)) indexMap.day = i;
    }
    return indexMap;
}

function parseDayFromText(text) {
    if (!text) return 0;
    var raw = stripTags(text).replace(/\s+/g, "");
    if (raw.indexOf("星期一") !== -1 || raw.indexOf("周一") !== -1) return 1;
    if (raw.indexOf("星期二") !== -1 || raw.indexOf("周二") !== -1) return 2;
    if (raw.indexOf("星期三") !== -1 || raw.indexOf("周三") !== -1) return 3;
    if (raw.indexOf("星期四") !== -1 || raw.indexOf("周四") !== -1) return 4;
    if (raw.indexOf("星期五") !== -1 || raw.indexOf("周五") !== -1) return 5;
    if (raw.indexOf("星期六") !== -1 || raw.indexOf("周六") !== -1) return 6;
    if (raw.indexOf("星期日") !== -1 || raw.indexOf("周日") !== -1 || raw.indexOf("星期天") !== -1) return 7;
    var cnMatch = /(星期|周)\s*([一二三四五六日天])/.exec(raw);
    if (cnMatch) {
        var dayCn = cnMatch[2];
        if (dayCn === "一") return 1;
        if (dayCn === "二") return 2;
        if (dayCn === "三") return 3;
        if (dayCn === "四") return 4;
        if (dayCn === "五") return 5;
        if (dayCn === "六") return 6;
        if (dayCn === "日" || dayCn === "天") return 7;
    }
    if (/^[一二三四五六日天]$/.test(raw)) {
        if (raw === "一") return 1;
        if (raw === "二") return 2;
        if (raw === "三") return 3;
        if (raw === "四") return 4;
        if (raw === "五") return 5;
        if (raw === "六") return 6;
        if (raw === "日" || raw === "天") return 7;
    }
    var numPrefixedMatch = /(星期|周)\s*([1-7])/.exec(raw);
    if (numPrefixedMatch) return parseInt(numPrefixedMatch[2], 10);
    if (/^[1-7]$/.test(raw)) return parseInt(raw, 10);
    return 0;
}
