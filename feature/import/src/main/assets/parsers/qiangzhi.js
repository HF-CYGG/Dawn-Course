/**
 * @version 4
 * 强智教务系统 (QiangZhi) 解析脚本
 * 基于新版正方教务系统解析逻辑提取，并针对强智系统特性进行优化。
 * 包含针对新版页面结构变更（内容在 span 标签内）的兼容性支持。
 * 
 * 依赖: common_parser_utils.js (提供 dedupeCourses, extractTextByTitle 等通用函数)
 */

function scheduleHtmlParser(html) {
    var projection = parseTimetableProjection(html);
    if (projection !== null) return JSON.stringify(projection);
    // 强智系统逻辑与新版正方高度一致，均基于 id="day-section" 或 class="timetable_con" 识别
    var courses = dedupeIdenticalLessons(parseQiangZhi(html).concat(parseStandardQiangZhiTable(html)));
    // 诊断用来源标记（grid/list）在对外返回前剥掉，避免污染下游 schema 校验与落库
    for (var i = 0; i < courses.length; i++) {
        if (courses[i] && courses[i]._src !== undefined) delete courses[i]._src;
    }
    return JSON.stringify(courses);
}

function parseStandardQiangZhiTable(html) {
    var courses = [];
    var tablePattern = /<table\b([^>]*)>([\s\S]*?)<\/table>/gi;
    var table;
    while ((table = tablePattern.exec(html)) !== null) {
        if (timetableAttribute(table[1], "id").toLowerCase() !== "kbtable") continue;
        var rows = timetableRows(table[2]);
        var days = Object.create(null);
        for (var r = 0; r < rows.length; r++) {
            var cells = rows[r].cells;
            for (var c = 0; c < cells.length; c++) {
                var cell = cells[c];
                var headerDay = timetableHeaderDay(stripTags(cell.html));
                if (headerDay && cell.width === 1) days[cell.column] = headerDay;
                var day = days[cell.column];
                if (!day || cell.width !== 1) continue;
                var blocks = qiangzhiContentBlocks(cell.html);
                for (var b = 0; b < blocks.length; b++) {
                    var lessons = blocks[b].split(/-{8,}(?:\s*<br\s*\/?>)?/i);
                    for (var lesson = 0; lesson < lessons.length; lesson++) {
                        var course = parseStandardQiangZhiCourse(lessons[lesson], day, rows, r, cell, days);
                        if (course) courses.push(course);
                    }
                }
            }
        }
    }
    return courses;
}

function qiangzhiContentBlocks(html) {
    var blocks = [];
    var divPattern = /<div\b([^>]*)>|<\/div\s*>/gi;
    var stack = [];
    var match;
    while ((match = divPattern.exec(html)) !== null) {
        if (match[1] !== undefined) {
            var classes = timetableAttribute(match[1], "class").split(/\s+/);
            stack.push(classes.some(function (name) {
                return /^(?:kbcontent1?|timetable_con)$/i.test(name);
            }) ? divPattern.lastIndex : -1);
        } else {
            var start = stack.pop();
            if (start >= 0) blocks.push(html.slice(start, match.index));
        }
    }
    return blocks;
}

function parseStandardQiangZhiCourse(html, day, rows, rowIndex, cell, days) {
    var lines = html.split(/<br\s*\/?>/gi).map(stripTags).filter(Boolean);
    var name = extractName(html) || lines[0];
    if (!name || /^(?:[-—]+|&nbsp;)$/.test(name)) return null;
    var fields = {};
    var fontPattern = /<(font|span)\b([^>]*)>([\s\S]*?)<\/\1>/gi;
    var match;
    while ((match = fontPattern.exec(html)) !== null) {
        var label = timetableAttribute(match[2], "title").trim();
        if (label) fields[label] = stripTags(match[3]);
    }

    var teacher = fields["老师"] || fields["教师"] || fields["任课教师"] || "";
    var position = fields["教室"] || fields["上课地点"] || "";
    var time = fields["周次(节次)"] || fields["周次（节次）"] || fields["节/周"] || fields["周次"] || "";
    var details = [];
    for (var i = 1; i < lines.length; i++) {
        var line = lines[i];
        var labeled = /^(老师|教师|任课教师|教室|地点|上课地点)\s*[:：]\s*(.+)$/.exec(line);
        if (labeled) {
            if (/师$/.test(labeled[1])) teacher = teacher || labeled[2];
            else position = position || labeled[2];
        } else if (/^(?:[（(\[]\s*)?(?:第)?\s*\d|^周次/.test(line) && /周|节/.test(line)) {
            time = time || line;
        } else if (line !== teacher && line !== position && line !== time) {
            details.push(line);
        }
    }
    if (!teacher && !position && details.length === 2) {
        teacher = details[0];
        position = details[1];
    } else if (details.length === 1) {
        if (position && !teacher) teacher = details[0];
        else if (teacher && !position) position = details[0];
    }

    var compact = /^(\d{1,2}(?:[-,，]\d{1,2})*\s*(?:周|[(（][单双]?周[)）])?(?:[(（][单双]周?[)）])?)\s*[[(（]([\d,，\-\s]+)节?[\])）]$/.exec(time);
    var sectionsText = fields["节次"] || (compact ? compact[2] : extractSectionsStr(time));
    var weeksText = compact ? compact[1] : extractWeeksStr(time);
    var weeks = weeksText ? parseWeeks(weeksText) : [];
    var sections = sectionsText ? timetableSections(sectionsText) : [];
    if (!sectionsText) {
        for (var r = rowIndex; r < Math.min(rows.length, rowIndex + cell.height); r++) {
            var firstDayColumn = rows[rowIndex].columns.findIndex(function (_, column) { return days[column]; });
            var labels = rows[r].columns.slice(0, firstDayColumn);
            for (var c = 0; c < labels.length; c++) {
                if (!labels[c]) continue;
                // 节次标签位于星期列之前，带上午/下午文字的分组标签不会通过。
                var rowSections = timetableSections(stripTags(labels[c].html));
                if (!rowSections.length) continue;
                rowSections.forEach(function (section) {
                    if (sections.indexOf(section) < 0) sections.push(section);
                });
                break;
            }
        }
    }
    if (!weeks.length || !sections.length) {
        reportDropped(!weeks.length ? "no_weeks" : "no_sections");
        return null;
    }
    return { name: name, teacher: teacher, position: position, day: day, weeks: weeks, sections: sections };
}

/**
 * 强智教务系统解析逻辑
 * (原 zhengfang.js 中的 parseNewZhengfang 逻辑)
 */
function parseQiangZhi(html) {
    var courses = [];
    // 匹配单元格：id="1-2" (周一第2节) 或 id="1-2" (周一第2节开始)
    // 强智/新正方通常用 id="d-s" 格式，d=星期几(1-7), s=节次
    var tdRegex = /<td[^>]*\bid\s*=\s*["']?(\d+)-(\d+)["']?[^>]*>([\s\S]*?)<\/td>/gi;
    var match;

    while ((match = tdRegex.exec(html)) !== null) {
        var day = parseInt(match[1], 10);
        if (day < 1 || day > 7) continue;
        var cellContent = match[3];

        // 单元格内可能包含多门课程，通常用 class="timetable_con" 分隔
        // 或者直接平铺。这里先尝试按 timetable_con 分割
        var courseBlocks = cellContent.split(/<div\s+class=["']?timetable_con/i);

        for (var i = 0; i < courseBlocks.length; i++) {
            // split 后第一个元素可能是空或者非 timetable_con 内容，
            // 但如果 cellContent 本身就是从 <div class="timetable_con"> 开始，split 的第一个元素是空字符串
            // 如果 cellContent 包含不带 class 的内容，也需要处理。
            
            if (i === 0) {
                 // 检查第一个块是否也包含课程信息 (非 timetable_con 包裹的情况)
                 // 如果 split 长度为 1，说明没有 timetable_con，可能是直接内容
                 if (courseBlocks.length === 1 && courseBlocks[0].trim().length > 0) {
                     // 这种情况下，构造一个虚拟块处理
                 }
                 if (courseBlocks.length > 1) continue;
            }
            
            var blockHtml;
            if (courseBlocks.length > 1) {
                blockHtml = '<div class="timetable_con' + courseBlocks[i];
            } else {
                // 没有 timetable_con 分隔，尝试直接解析整个 content
                blockHtml = cellContent;
                // 如果内容太短或为空，跳过
                if (blockHtml.trim().length < 5) continue;
            }

            var name = "";
            var teacher = "";
            var location = "";
            var weeksStr = "";
            var sectionsStr = "";

            name = extractName(blockHtml);

            teacher = extractTextByTitle(blockHtml, "教师");
            if (!teacher) teacher = extractTextByTitle(blockHtml, "任课教师");
            if (teacher) {
                teacher = teacher.replace(/教师\s*[:：]?\s*/g, "").replace(/任课教师\s*[:：]?\s*/g, "").trim();
            }
            location = extractTextByTitle(blockHtml, "上课地点");
            if (!location) location = extractTextByTitle(blockHtml, "教室");
            if (!location) location = extractTextByTitle(blockHtml, "校区/上课地点");
            if (location) {
                location = location.replace(/上课地点\s*[:：]?\s*/g, "").replace(/教室\s*[:：]?\s*/g, "").replace('泰山科技学院', '').trim();
            }

            var timeText = extractTextByTitle(blockHtml, "节/周");
            if (timeText) {
                sectionsStr = extractSectionsStr(timeText);
                weeksStr = extractWeeksStr(timeText);
            }

            // 补充匹配：有些系统直接用 (1-2节) 1-16周 格式
            var timeMatch = /[\(（](\d+(?:-\d+)?节)[\)）]\s*([^<]*周[^<]*)/i.exec(blockHtml);
            if (timeMatch) {
                sectionsStr = timeMatch[1];
                weeksStr = timeMatch[2];
            }

            // 兜底：如果没有通过 Title 提取到信息，尝试纯文本正则
            if (!teacher || !location || !weeksStr || !sectionsStr) {
                var text = normalizeText(blockHtml);
                if (!teacher) {
                    var teacherTextMatch = /教师\s*[:：]?\s*([^\s/，,;；]+)/.exec(text);
                    if (teacherTextMatch) {
                        teacher = teacherTextMatch[1].trim();
                    }
                    if (!teacher) {
                        var teacherTextMatch2 = /(教师|任课教师)\s*[:：]?\s*([\s\S]*?)(?=周数|节次|上课地点|教室|校区|$)/.exec(text);
                        if (teacherTextMatch2) {
                            teacher = teacherTextMatch2[2].trim();
                        }
                    }
                }
                if (!location) {
                    var locTextMatch = /上课地点\s*[:：]?\s*([^教师周数节次校区]+)/.exec(text);
                    if (locTextMatch) {
                        location = locTextMatch[1].trim().replace('泰山科技学院', '').trim();
                    }
                    if (!location) {
                        var locTextMatch2 = /(上课地点|教室)\s*[:：]?\s*([\s\S]*?)(?=教师|周数|节次|校区|$)/.exec(text);
                        if (locTextMatch2) {
                            location = locTextMatch2[2].trim().replace('泰山科技学院', '').trim();
                        }
                    }
                }
                if (!weeksStr) {
                    weeksStr = extractWeeksStr(text);
                }
                if (!sectionsStr) {
                    sectionsStr = extractSectionsStr(text);
                }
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
                        sections: sections,
                        _src: 'grid'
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
    }

    // 处理列表模式 (tr > td > jc_1-2-3)
    //
    // 网格可能只解析出部分课程，列表视图仍需参与补全；两侧重复项统一交给
    // scheduleHtmlParser 返回前的 dedupeCourses 按业务键收敛。
    var listRegex = /<tr[^>]*>[\s\S]*?<td[^>]*id=["']?jc_(\d+)-(\d+)-(\d+)["']?[^>]*>[\s\S]*?<\/td>\s*<td[^>]*>([\s\S]*?)<\/td>[\s\S]*?<\/tr>/gi;
    var listMatch;
    while ((listMatch = listRegex.exec(html)) !== null) {
        var listDay = parseInt(listMatch[1]);
        var sectionStart = parseInt(listMatch[2]);
        var sectionEnd = parseInt(listMatch[3]);
        var listBlockHtml = listMatch[4];
        var listName = extractName(listBlockHtml);
        var listText = normalizeText(listBlockHtml);
        var listTeacher = extractTextByTitle(listBlockHtml, "教师");
        if (!listTeacher) listTeacher = extractTextByTitle(listBlockHtml, "任课教师");
        if (listTeacher) {
            listTeacher = listTeacher.replace(/教师\s*[:：]?\s*/g, "").replace(/任课教师\s*[:：]?\s*/g, "").trim();
        }
        var listLocation = extractTextByTitle(listBlockHtml, "上课地点");
        if (!listLocation) listLocation = extractTextByTitle(listBlockHtml, "教室");
        if (!listLocation) listLocation = extractTextByTitle(listBlockHtml, "校区/上课地点");
        if (listLocation) {
            listLocation = listLocation.replace(/上课地点\s*[:：]?\s*/g, "").replace(/教室\s*[:：]?\s*/g, "").replace('泰山科技学院', '').trim();
        }
        if (!listTeacher) {
            var listTeacherTextMatch = /(教师|任课教师)\s*[:：]?\s*([\s\S]*?)(?=周数|节次|上课地点|教室|校区|$)/.exec(listText);
            if (listTeacherTextMatch) {
                listTeacher = listTeacherTextMatch[2].trim();
            }
        }
        if (!listLocation) {
            var listLocTextMatch = /(上课地点|教室)\s*[:：]?\s*([\s\S]*?)(?=教师|周数|节次|校区|$)/.exec(listText);
            if (listLocTextMatch) {
                listLocation = listLocTextMatch[2].trim().replace('泰山科技学院', '').trim();
            }
        }
        var listWeeksStr = extractWeeksStr(listText);
        var listSectionsStr = sectionStart ? (sectionStart + "-" + (sectionEnd || sectionStart) + "节") : extractSectionsStr(listText);
        var listTimeText = extractTextByTitle(listBlockHtml, "节/周");
        if (!listWeeksStr && listTimeText) {
            listWeeksStr = extractWeeksStr(listTimeText);
        }
        if (listName && listWeeksStr && listSectionsStr) {
            var listWeeks = parseWeeks(listWeeksStr);
            var listSections = parseSections(listSectionsStr);
            if (listWeeks.length > 0 && listSections.length > 0 && listDay > 0) {
                courses.push({
                    name: listName,
                    teacher: listTeacher,
                    position: listLocation,
                    day: listDay,
                    weeks: listWeeks,
                    sections: listSections,
                    _src: 'list'
                });
            } else if (listDay <= 0) {
                reportDropped("no_day");
            } else if (listWeeks.length === 0) {
                reportDropped("no_weeks");
            } else {
                reportDropped("no_sections");
            }
        } else if (listName && !listWeeksStr) {
            reportDropped("no_weeks");
        }
    }

    return courses;
}
