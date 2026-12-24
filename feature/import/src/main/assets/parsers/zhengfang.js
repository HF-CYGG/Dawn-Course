/**
 * @version 4
 * 泰山科技学院/强智教务系统 解析脚本 (Regex 实现版)
 * 对应 docs/泰山科技学院教务系统脚本开发文档.md 的逻辑
 * 
 * 依赖: common_parser_utils.js
 */

function scheduleHtmlParser(html) {
    // 尝试使用新正方/强智逻辑解析 (Based on ID/Class)
    var jsonCourses = parseZhengfangKbList(html);
    if (jsonCourses !== null) return JSON.stringify(dedupeIdenticalLessons(jsonCourses));
    var projection = parseTimetableProjection(html);
    if (projection !== null) return JSON.stringify(projection);
    var courses = parseNewZhengfang(html);
    
    // 如果没有找到课程，尝试使用旧正方逻辑解析 (Based on Text/Table Structure)
    if (courses.length === 0) {
        courses = parseOldZhengfang(html);
    }
    
    courses = dedupeIdenticalLessons(courses);
    // 诊断用来源标记（grid/list）在对外返回前剥掉，避免污染下游 schema 校验与落库
    for (var si = 0; si < courses.length; si++) {
        if (courses[si] && courses[si]._src !== undefined) delete courses[si]._src;
    }
    return JSON.stringify(courses);
}

function parseZhengfangKbList(html) {
    if (!/^\s*[{[]/.test(html)) return null;
    var payload;
    try {
        payload = JSON.parse(html);
    } catch (_) {
        return null;
    }
    // 只识别根对象自己的 kbList，不从任意嵌套字段、脚本或文本猜测。
    if (!payload || Array.isArray(payload) || !Array.isArray(payload.kbList)) return [];
    var courses = [];
    for (var i = 0; i < payload.kbList.length; i++) {
        var row = payload.kbList[i];
        if (!row || typeof row !== "object" || Array.isArray(row) || typeof row.kcmc !== "string") continue;
        var name = row.kcmc.trim();
        var day = /^[1-7]$/.test(zhengfangTimeField(row.xqj)) ? Number(row.xqj) : 0;
        var sections = timetableSections(zhengfangTimeField(row.jcs));
        var weeks = parseExplicitWeeks(zhengfangTimeField(row.zcd));
        if (!name) continue;
        if (!day || !sections.length || !weeks.length) {
            reportDropped(!day ? "no_day" : !sections.length ? "no_sections" : "no_weeks");
            continue;
        }
        if (row.xm != null && typeof row.xm !== "string") continue;
        if (row.cdmc != null && typeof row.cdmc !== "string") continue;
        courses.push({
            name: name, day: day, sections: sections, weeks: weeks,
            teacher: (row.xm || "").trim(), position: (row.cdmc || "").trim()
        });
    }
    return courses;
}

function zhengfangTimeField(value) {
    return typeof value === "string" || Number.isInteger(value) ? String(value).trim() : "";
}

// 列表的带标签字段可能是纯文本，保留同一字段中的多位教师和完整地点。
function extractZhengfangField(blockHtml, labels) {
    for (var i = 0; i < labels.length; i++) {
        var titled = extractTextByTitle(blockHtml, labels[i]);
        if (titled) return titled;
    }
    var pattern = new RegExp("(?:^|>)\\s*(?:" + labels.join("|") + ")\\s*[:：]\\s*([^<]+)");
    var match = pattern.exec(blockHtml);
    return match ? stripTags(match[1]) : "";
}

function cleanTeacherText(text) {
    if (!text) return "";
    var cleaned = text.replace(/\s+/g, " ").trim();
    var stopRegex = /(教学班组成|教学班|考核方式|课程学时组成|课程学时|课程性质|课程属性|课程类别|课程类型|选课备注|备注|人数|班级组成|班级|课序号|课程号|课程代码|开课单位|上课对象|授课对象|授课形式)/;
    var stopIndex = cleaned.search(stopRegex);
    if (stopIndex > 0) {
        cleaned = cleaned.substring(0, stopIndex).trim();
    }
    cleaned = cleaned.replace(/[，,;；/]+$/g, "").trim();
    return cleaned;
}

/**
 * 新正方/强智教务系统解析逻辑
 */
function parseNewZhengfang(html) {
    var courses = [];
    var tdRegex = /<td[^>]*\bid\s*=\s*["']?(\d+)-(\d+)["']?[^>]*>([\s\S]*?)<\/td>/gi;
    var match;

    while ((match = tdRegex.exec(html)) !== null) {
        var day = parseInt(match[1]);
        var cellContent = match[3];

        var courseBlocks = cellContent.split(/<div\s+class=["']?timetable_con/i);

        for (var i = 0; i < courseBlocks.length; i++) {
            if (i === 0) continue;
            var blockHtml = '<div class="timetable_con' + courseBlocks[i];

            var name = "";
            var teacher = "";
            var location = "";
            var weeksStr = "";
            var sectionsStr = "";

            name = extractName(blockHtml);

            teacher = extractZhengfangField(blockHtml, ["教师", "任课教师"]);
            if (teacher) {
                teacher = cleanTeacherName(teacher);
            }
            location = extractZhengfangField(blockHtml, ["上课地点", "教室", "校区/上课地点"]);
            if (location) {
                location = location.replace(/上课地点\s*[:：]?\s*/g, "").replace(/教室\s*[:：]?\s*/g, "").replace('泰山科技学院', '').trim();
            }

            var timeText = extractTextByTitle(blockHtml, "节/周");
            if (timeText) {
                sectionsStr = extractSectionsStr(timeText);
                weeksStr = extractWeeksStr(timeText);
            }

            var timeMatch = /[\(（](\d+(?:-\d+)?节)[\)）]\s*([^<]*周[^<]*)/i.exec(blockHtml);
            if (timeMatch) {
                sectionsStr = timeMatch[1];
                weeksStr = timeMatch[2];
            }

            if (!teacher || !location || !weeksStr || !sectionsStr) {
                var text = normalizeText(blockHtml);
                if (!teacher) {
                    var teacherTextMatch = /教师\s*[:：]?\s*([^\s/，,;；]+)/.exec(text);
                    if (teacherTextMatch) {
                        teacher = cleanTeacherName(teacherTextMatch[1].trim());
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
            teacher = cleanTeacherText(teacher);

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

    // 网格可能只解析出部分课程，列表视图仍需参与补全；两侧重复项统一交给
    // scheduleHtmlParser 返回前按课程、时段、教师和地点收敛。
    var listRegex = /<tr[^>]*>[\s\S]*?<td[^>]*id=["']?jc_(\d+)-(\d+)-(\d+)["']?[^>]*>[\s\S]*?<\/td>\s*<td[^>]*>([\s\S]*?)<\/td>[\s\S]*?<\/tr>/gi;
    var listMatch;
    while ((listMatch = listRegex.exec(html)) !== null) {
        var listDay = parseInt(listMatch[1]);
        var sectionStart = parseInt(listMatch[2]);
        var sectionEnd = parseInt(listMatch[3]);
        var listBlockHtml = listMatch[4];
        var listName = extractName(listBlockHtml);
        var listText = normalizeText(listBlockHtml);
        var listTeacher = extractZhengfangField(listBlockHtml, ["教师", "任课教师"]);
        if (listTeacher) {
            listTeacher = cleanTeacherName(listTeacher);
        } else {
            var listTeacherMatch = /教师\s*[:：]?\s*([^\s/，,;；]+)/.exec(listText);
            if (listTeacherMatch) {
                listTeacher = cleanTeacherName(listTeacherMatch[1].trim());
            }
        }
        var listLocation = extractZhengfangField(listBlockHtml, ["上课地点", "教室", "校区/上课地点"]);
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
        listTeacher = cleanTeacherText(listTeacher);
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

/**
 * 旧正方教务系统解析逻辑 (兼容 DOM/Provider 逻辑)
 */
function parseOldZhengfang(html) {
    var courses = [];
    var rows = [];
    var trRegex = /<tr[^>]*>([\s\S]*?)<\/tr>/gi;
    var match;
    while ((match = trRegex.exec(html)) !== null) {
        rows.push(match[1]);
    }

    for (var i = 0; i < rows.length; i++) {
        // i 对应 provider.js 中的 index
        // provider.js: index -= 1; if (index < 1) return;
        // 即跳过 index 0 和 1 (Header 和 早晨/标签行)
        // 有效数据从 i=2 开始
        // 默认节次 defaultSection = index - 1 (因为 index 0 是 header, index 1 是空/标签, index 2 是第一节)
        
        var rowHtml = rows[i];
        var cells = [];
        var tdRegex = /<td[^>]*>([\s\S]*?)<\/td>/gi;
        var tdMatch;
        while ((tdMatch = tdRegex.exec(rowHtml)) !== null) {
            cells.push(tdMatch[1]);
        }
        
        for (var j = 0; j < cells.length; j++) {
            var cellHtml = cells[j];
            // Split by <br>
            var parts = cellHtml.split(/<br\s*\/?>/gi);
            // Filter empty and clean
            var rawInfo = [];
            for(var k=0; k<parts.length; k++) {
                // 使用通用工具库的 stripTags
                var p = stripTags(parts[k]);
                if (p) rawInfo.push(p);
            }
            
            if (rawInfo.length < 2) continue;
            
            var idx = 0;
            // 遍历行寻找以 "周" 开头的时间描述
            while (idx < rawInfo.length) {
                if (!/^周/.test(rawInfo[idx])) {
                    idx++;
                    continue;
                }
                
                // 找到时间行 idx
                // 结构通常为: Name, Time, Teacher, Location
                // provider.js: Name=index, Time=index+1, Teacher=index+2, Location=index+3
                
                if (idx - 1 < 0) { idx++; continue; }
                
                var name = rawInfo[idx-1];
                var timeStr = rawInfo[idx];
                var teacher = (idx + 1 < rawInfo.length) ? cleanTeacherName(rawInfo[idx+1]) : "";
                var location = (idx + 2 < rawInfo.length) ? rawInfo[idx+2] : "";
                
                // 解析 Day
                var dayChar = timeStr.charAt(1);
                var day = 0;
                var char2Day = {'一':1, '二':2, '三':3, '四':4, '五':5, '六':6, '日':7, '七':7};
                if (char2Day[dayChar]) day = char2Day[dayChar];
                
                // 解析 Ranges (节次 和 周次)
                var ranges = parseOldTimeRanges(timeStr);
                var sections = [];
                var weeks = [];
                
                if (ranges.length >= 2) {
                    // 首个数字块是节次，其余全部并入周次
                    // （兼容 "1-8,10-16周" 这类会被拆成多段的周次列表 —— issue #109）
                    sections = ranges[0];
                    weeks = [];
                    for (var r = 1; r < ranges.length; r++) {
                        weeks = weeks.concat(ranges[r]);
                    }
                } else if (ranges.length === 1) {
                    // 只有周次，节次由行号推断
                    // defaultSection logic: 假设 Row 2 -> Section 1
                    var defaultSection = i - 1;
                    if (defaultSection > 0) sections.push(defaultSection);
                    weeks = ranges[0];
                }
                // 去重周次，避免多段合并后出现重复
                if (weeks.length > 0) {
                    var seenW = {};
                    weeks = weeks.filter(function (w) {
                        if (seenW[w]) return false;
                        seenW[w] = 1;
                        return true;
                    });
                }
                if (day > 0 && sections.length === 0) reportDropped("no_sections");
                if (day > 0 && sections.length > 0 && weeks.length === 0) reportDropped("no_weeks");
                
                // 处理单双周
                if (/\|单周/.test(timeStr)) {
                    weeks = weeks.filter(function(w) { return w % 2 !== 0; });
                } else if (/\|双周/.test(timeStr)) {
                    weeks = weeks.filter(function(w) { return w % 2 === 0; });
                }
                
                if (day > 0 && weeks.length > 0 && sections.length > 0) {
                    courses.push({
                        name: name,
                        teacher: teacher,
                        position: location,
                        day: day,
                        weeks: weeks,
                        sections: sections
                    });
                }
                
                idx += 3; // 跳过已处理的块
            }
        }
    }
    return courses;
}

/**
 * 把 "周三第1-2节 1-16周" 这类时间描述拆成若干"数字块"数组。
 *
 * 加固点（issue #109）：区分 '-'（区间）与 ','（列表）。
 * 原实现 /(\d+)[-,]?(\d*)/g 把 "1,3,5" 当成 "1-3" + "5" 两段，
 * 既算错周次、又让 ranges 的分组数变成 3，导致既非 1 也非 2 → 整行被丢弃。
 */
function parseOldTimeRanges(rawTime) {
    var result = [];
    // 按"非数字/逗号/短横线"的字符切段，每段内部再按逗号拆 token、按短横线展开区间
    var segs = String(rawTime).split(/[^0-9,，\-]+/);
    for (var s = 0; s < segs.length; s++) {
        var seg = (segs[s] || "").trim();
        if (!seg || !/\d/.test(seg)) continue;
        var nums = [];
        var tokens = seg.split(/[,，]/);
        for (var t = 0; t < tokens.length; t++) {
            var tok = tokens[t].trim();
            if (!tok) continue;
            var m = /^(\d+)-(\d+)$/.exec(tok);
            if (m) {
                var a = parseInt(m[1], 10);
                var b = parseInt(m[2], 10);
                if (isNaN(a) || isNaN(b)) continue;
                if (b < a) { var tmp = a; a = b; b = tmp; }
                for (var k = a; k <= b; k++) nums.push(k);
            } else {
                var n = parseInt(tok, 10);
                if (!isNaN(n)) nums.push(n);
            }
        }
        if (nums.length) result.push(nums);
    }
    return result;
}
function sanitizePlainText(rawHtml) {
    if (!rawHtml) return "";
    var text = String(rawHtml);
    text = removeHtmlTags(text);
    text = decodeHtmlEntities(text);
    // Decode后再次清洗，防止实体解码产生新标签
    text = removeHtmlTags(text);
    return text.replace(/\s+/g, " ").trim();
}

/**
 * 移除HTML标签（循环移除防止嵌套绕过）
 */
function removeHtmlTags(rawText) {
    var result = String(rawText);
    var previous;
    do {
        previous = result;
        result = result.replace(/<[^>]*>/g, "");
    } while (result !== previous);
    return result.replace(/[<>]/g, "");
}

/**
 * 解码HTML实体
 */
function decodeHtmlEntities(text) {
    if (!text) return "";
    var entities = {
        '&nbsp;': ' ', '&amp;': '&', '&lt;': '<', '&gt;': '>',
        '&quot;': '"', '&apos;': "'", '&#039;': "'"
    };
    return text.replace(/&[a-zA-Z0-9#]+;/g, function(match) {
        return entities[match] || match;
    });
}

function stripTags(html) {
    var text = removeHtmlTags(html);
    text = decodeHtmlEntities(text);
    return removeHtmlTags(text).replace(/\s+/g, " ").trim();
}

function normalizeText(html) {
    return stripTags(html).replace(/\s+/g, " ").replace(/：/g, ":").trim();
}

function cleanTeacherName(raw) {
    if (!raw) return "";
    var text = stripTags(raw);
    text = text.replace(/教师\s*[:：]?\s*/g, "").trim();
    var keywordRegex = /(教学班组成|教学班|选课备注|考核方式|课程学时组成|总学时|学时|学分|班级|课程性质|课程类别)\s*[:：]?/;
    var match = keywordRegex.exec(text);
    if (match) {
        text = text.substring(0, match.index).trim();
    }
    text = text.replace(/[，,;；]\s*$/, "").trim();
    return text;
}

function extractName(blockHtml) {
    var titleMatch = /<([a-zA-Z]+)[^>]*class=["']?title[^>]*>([\s\S]*?)<\/\1>/i.exec(blockHtml);
    if (titleMatch) {
        return stripTags(titleMatch[2]).trim();
    }
    var altMatch = /<u[^>]*class=["']?title[^>]*>([\s\S]*?)<\/u>/i.exec(blockHtml);
    if (altMatch) {
        return stripTags(altMatch[1]).trim();
    }
    return "";
}

function extractTextByTitle(blockHtml, titleText) {
    var pattern = 'title=["\']?' + titleText + '\\s*["\']?[^>]*>[\\s\\S]*?<\\/span>\\s*<font[^>]*>([\\s\\S]*?)<\\/font>';
    var match = new RegExp(pattern, "i").exec(blockHtml);
    if (match) {
        return stripTags(match[1]).trim();
    }
    return "";
}

// 注意：extractWeeksStr 已移除本地副本，改用 common_parser_utils.js 中经 issue #109
// 加固过的版本（common_parser_utils.js 会拼接在本脚本之前加载）。

function extractSectionsStr(text) {
    var sectionMatch = /节次\s*[:：]?\s*(\d+)\s*[-至~～—－]\s*(\d+)/i.exec(text);
    if (sectionMatch) return sectionMatch[1] + "-" + sectionMatch[2] + "节";
    var rangeMatch = /第?\s*(\d+)\s*[-至~～—－]\s*(\d+)\s*节/i.exec(text);
    if (rangeMatch) return rangeMatch[1] + "-" + rangeMatch[2] + "节";
    var singleMatch = /第?\s*(\d+)\s*节/i.exec(text);
    if (singleMatch) return singleMatch[1] + "节";
    return "";
}

// 注意：dedupeCourses 已移除本地副本，改用 common_parser_utils.js 中归一化去重键
// （name|day|weeks|sections，teacher/position 归一化后合并）的唯一实现。

// 注意：parseWeeks 已移除本地副本，改用 common_parser_utils.js 中经 issue #109
// 加固过的版本（正确处理单周 "9周"、节次粘连 "9周(1-2节)"、"第9周"、写反的区间等）。

function parseSections(sectionsString) {
    var sections = [];
    var str = sectionsString.replace(/第/g, "").replace(/节次[:：]/g, "").replace(/节/g, "").replace(/[\(（\)）]/g, "");
    str = str.replace(/[至~～—－]/g, "-");
    var parts = str.split("-");
    var start = parseInt(parts[0]);
    var end = parseInt(parts[1] || parts[0]);
    
    if (!isNaN(start)) {
        for (var s = start; s <= end; s++) {
            sections.push(s);
        }
    }
    return sections;
}
