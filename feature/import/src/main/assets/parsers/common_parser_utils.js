/**
 * @version 3
 * 通用教务系统解析工具函数库
 * 包含：HTML清洗、实体解码、周次/节次解析、通用提取逻辑
 * 
 * 此文件将在具体 parser 执行前被加载。
 */

// ---------------- HTML 处理与清洗 ----------------

/**
 * 解码HTML实体 (支持 &nbsp;, &lt;, &#x...;, &#...; 等)
 * 来源: kingosoft.js (最全面版本)
 */
function decodeHtmlEntities(rawText) {
    var text = String(rawText);
    var result = "";
    var i = 0;
    while (i < text.length) {
        var ch = text.charAt(i);
        if (ch !== "&") {
            result += ch;
            i++;
            continue;
        }
        var semi = text.indexOf(";", i + 1);
        if (semi === -1 || semi - i > 12) {
            result += "&";
            i++;
            continue;
        }
        var entity = text.slice(i + 1, semi);
        var decoded = null;
        if (entity === "nbsp") decoded = " ";
        else if (entity === "lt") decoded = "<";
        else if (entity === "gt") decoded = ">";
        else if (entity === "quot") decoded = "\"";
        else if (entity === "#39") decoded = "'";
        else if (entity === "amp") decoded = "&";
        else if (entity === "apos") decoded = "'";
        else if (entity.length > 1 && entity.charAt(0) === "#") {
            var code = entity.charAt(1).toLowerCase() === "x"
                ? parseInt(entity.slice(2), 16)
                : parseInt(entity.slice(1), 10);
            if (!isNaN(code)) decoded = String.fromCharCode(code);
        }
        if (decoded === null) {
            result += "&";
            i++;
            continue;
        }
        result += decoded;
        i = semi + 1;
    }
    return result;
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
 * 清洗 HTML 内容：移除标签 -> 解码实体 -> 再次移除标签 -> 归一化空白
 */
function stripTags(html) {
    var text = removeHtmlTags(html);
    text = decodeHtmlEntities(text);
    return removeHtmlTags(text).replace(/\s+/g, " ").trim();
}

/**
 * 归一化文本：stripTags + 中文标点替换
 */
function normalizeText(html) {
    return stripTags(html).replace(/\s+/g, " ").replace(/：/g, ":").trim();
}

// ---------------- 周次与节次解析 ----------------

/**
 * 记录一条被丢弃的候选课程行的原因（不含页面内容，仅固定短码）
 *
 * ScriptEngine 会在脚本执行后读取 globalThis.__dc_diag，
 * 由 ImportViewModel 汇总成 "N 条记录被跳过" 的提示，便于用户反馈。
 * 允许短码：no_weeks / no_sections / no_day
 */
function reportDropped(reason) {
    try {
        if (!globalThis.__dc_diag) globalThis.__dc_diag = [];
        globalThis.__dc_diag.push(String(reason));
    } catch (e) {}
}

/**
 * 剥离周次字符串里的一切非周次信息
 *
 * 关键点：必须在按 '-' 拆区间之前做，否则像 "9周(1-2节)" 会被拼成 "91-2节"，
 * 再按 '-' 拆成 91..2 的空区间，导致单周课被静默丢弃（issue #109）。
 */
function stripWeekNoise(str) {
    return String(str)
        // 只去掉"含节次"的括号组（如 "(1-2节)" / "[1-2节]"）；不动像 "(1-16周)" / "（9周）" 这种
        // 整体被括号包住的周次，避免把周次一起清掉（末尾白名单会去掉裸括号）。
        // 必须同时处理方括号：Kingosoft 列表周次格里出现 "5周[1-2节]" / "1-16周[03-04节]"
        // 这类方括号节次后缀（Kotlin 侧 QiangZhiApiEngine.bracketWithSectionRegex 已同时处理
        // 圆括号和方括号），只删圆括号会让节次数字与周次数字直接粘连，例如
        // "5周[1-2节]" -> "51-2" -> 被当区间解析成第 2-51 周（Codex PR #112 P1）。
        .replace(/[（(\[][^）)\]]*节[^）)\]]*[）)\]]/g, '')
        .replace(/第/g, '')                      // "第9周" -> "9周"
        .replace(/周\s*[数次]\s*[:：]?/g, '')     // 去掉 "周数:" / "周次:" 标签
        .replace(/共\s*\d+\s*[周次节]/g, '')      // 去掉 "共16周" / "共32次"
        .replace(/[至~～—–－]/g, '-')            // 各种破折号统一为 '-'
        .replace(/[\s　]+/g, '')             // 去空白（含全角空格）
        .replace(/[^0-9,，、;\-]/g, '');          // 只保留数字/分隔符/短横线（顺带去掉 周/单/双/裸括号 等）
}

/**
 * 把一个周次按单双周规则和合理范围加入结果数组
 */
function pushWeek(arr, w, type) {
    if (isNaN(w) || w < 1 || w > 53) return; // 合理性钳制：一学期不会超过 53 周
    if (type === 0 || (type === 1 && w % 2 === 1) || (type === 2 && w % 2 === 0)) {
        arr.push(w);
    }
}

/**
 * 去重并升序排序
 */
function dedupeSortWeeks(arr) {
    var seen = {};
    var out = [];
    for (var i = 0; i < arr.length; i++) {
        if (!seen[arr[i]]) {
            seen[arr[i]] = 1;
            out.push(arr[i]);
        }
    }
    out.sort(function (a, b) { return a - b; });
    return out;
}

/**
 * 解析周次字符串
 * 支持格式：
 * - "1-16周" / "1-16"
 * - "1-8,10-16周"
 * - "1-16周(单)"
 * - "1,3,5周"
 * - "9周" / "9" / "9-9周" / "第9周"（单周，issue #109）
 * - "9周(1-2节)"（节次粘连，issue #109）
 * - "16-9周"（写反的区间，容错）
 * 来源: zhengfang.js (支持单双周) + issue #109 加固
 */
function parseWeeks(str) {
    var weeks = [];
    if (!str) return weeks;

    var type = 0; // 0:全, 1:单, 2:双
    if (str.indexOf('单') > -1) type = 1;
    if (str.indexOf('双') > -1) type = 2;

    var cleaned = stripWeekNoise(str);
    var parts = cleaned.split(/[,，、;]/);

    for (var i = 0; i < parts.length; i++) {
        var part = parts[i].trim();
        if (!part) continue;
        var m = /^(\d+)-(\d+)$/.exec(part);
        if (m) {
            var start = parseInt(m[1], 10);
            var end = parseInt(m[2], 10);
            if (isNaN(start) || isNaN(end)) continue;
            if (end < start) { var t = start; start = end; end = t; } // 容错：区间写反了
            for (var w = start; w <= end; w++) {
                pushWeek(weeks, w, type);
            }
        } else {
            // 单周，或 "9-" / "-9" 这类残缺输入 —— 取其中的整数当单周
            pushWeek(weeks, parseInt(part, 10), type);
        }
    }
    return dedupeSortWeeks(weeks);
}

/**
 * 解析节次字符串
 * 支持格式: "1-2节", "1-2", "1,2"
 * 来源: zhengfang.js
 */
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
    // 简单的逗号分隔支持 (fallback)
    if (sections.length === 0 && sectionsString.indexOf(",") > -1) {
        var commaParts = sectionsString.split(",");
        for (var i = 0; i < commaParts.length; i++) {
            var val = parseInt(commaParts[i]);
            if (!isNaN(val)) sections.push(val);
        }
    }
    return sections;
}

// ---------------- 通用提取逻辑 ----------------

/**
 * 根据 title 属性提取文本 (兼容新旧版 span/font 结构)
 * 来源: qiangzhi.js (含 span 修复)
 */
function extractTextByTitle(blockHtml, titleText) {
    // 1. 尝试匹配 title 在 span 标签内，并提取 span 的内容 (新版结构)
    var patternInside = '<span[^>]*title=["\']?\\s*' + titleText + '\\s*["\']?[^>]*>([\\s\\S]*?)<\\/span>';
    var matchInside = new RegExp(patternInside, "i").exec(blockHtml);
    if (matchInside) {
        var content = stripTags(matchInside[1]).trim();
        if (content) return content;
    }

    // 2. 尝试旧逻辑：title 在某个标签内，后面紧跟着 font (部分旧版结构)
    var patternAfter = 'title=["\']?\\s*' + titleText + '\\s*["\']?[^>]*>[\\s\\S]*?<\\/span>\\s*<font[^>]*>([\\s\\S]*?)<\\/font>';
    var matchAfter = new RegExp(patternAfter, "i").exec(blockHtml);
    if (matchAfter) {
        return stripTags(matchAfter[1]).trim();
    }
    
    return "";
}

/**
 * 提取课程名称 (通常在 class="title" 的 div 或 u 标签中)
 */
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

/**
 * 从一段文本里提取"周次子串"，交给 parseWeeks 进一步解析。
 *
 * 加固点（issue #109）：
 * - 周数上限约束为 [0-9]{1,2}，去掉原来贪婪的 [^\s]*，节次文本不会再被捕获进来。
 * - 带标签分支（"周数"/"周次"）冒号可选，且完整保留逗号列表（如 "周数 1-8,10-16周"）。
 * - 新增独立的单周分支（"9周"），不再要求必须是区间。
 */
function extractWeeksStr(text) {
    if (!text) return "";
    var t = String(text);
    var dash = "[-至~～—–－]";
    var num = "[0-9]{1,2}";
    // 单/双周标记：兼容各种包裹符 —— (单) （双） [单] |单周 /双周 等。
    // 必须有边界：要么被标点包裹，要么紧跟 "周" 组成完整的 "单周"/"双周"；
    // 不能是裸露的 [单双]，否则会把 "1-16周 双创楼" 里 "双创楼" 的 "双" 也当成标记（issue #109 review）。
    // 包裹符分支里的 "单"/"双" 后面允许再跟一个可选的 "周"（消费掉再闭合括号），
    // 否则 "(单周)1-16周" 只会匹配到 "(单"，剩下的 "周)" 挡住后面 list 的起始位置，
    // 导致 labeled 整体匹配失败、退化成无标签分支，从而丢失单双周过滤（Codex PR #112 P1）。
    var parity = "(?:\\s*(?:[（(\\[|/／｜]\\s*[单双]\\s*周?\\s*[）)\\]]?|[单双]周))?";
    // 单个列表段：一个周次或 a-b 区间，允许每段自带 "周" 后缀
    // （如 "1-8周,10-16周" —— 每段都有 "周"，parseWeeks 会忽略这些 "周"）
    var seg = num + "(?:\\s*" + dash + "\\s*" + num + ")?\\s*周?";
    var list = seg + "(?:\\s*[,，、;]\\s*" + seg + ")*";
    // "周" 后缀（排除 "周次"/"周数" 这类标签，避免把节次旁边的标签 "周" 误当作周次单位）
    var zhou = "周(?![次数])";

    // 从整段匹配文本里提取单/双周标记，附加到返回值上（parity 可能出现在周次列表前或后）
    function paritySuffix(matchText) {
        return /单/.test(matchText) ? "(单)" : (/双/.test(matchText) ? "(双)" : "");
    }

    // 1) 带 "周数"/"周次" 标签，后跟数字列表/区间。
    //    冒号可选（兼容 "周数 1,3,5周"、"周数1-8,10-16周"、"周数 1-8周,10-16周" 等）；
    //    单/双标记允许出现在列表前（"周数：(单)1-16周"）或列表后（"1-16周(单)"）。
    var labeled = new RegExp("周\\s*[数次]\\s*[:：]?\\s*" + parity + "\\s*(" + list + ")" + parity, "i").exec(t);
    if (labeled) {
        return labeled[1].replace(/\s+/g, "") + paritySuffix(labeled[0]);
    }
    // 2) 无标签的连续周次串：以数字开头，由 数字/区间/逗号/"周" 组成，
    //    且必须以真正的 "周" 收尾。这样 "1-8,10-16周" 和 "1-8周,10-16周" 都能完整保留，
    //    而 "节次1-2" 因为不以 "周" 收尾不会被误匹配。前置的单/双标记也一并纳入匹配。
    var listMatch = new RegExp(
        parity + "\\s*(" + num + "(?:\\s*[-,，、;至~～—–－]\\s*" + num + "|\\s*" + zhou + ")*\\s*" + zhou + ")" + parity,
        "i"
    ).exec(t);
    if (listMatch) return listMatch[1].replace(/\s+/g, "") + paritySuffix(listMatch[0]);
    // 3) 单周 "N周"（可带单双，标记可在前可在后）—— issue #109
    var single = new RegExp(parity + "\\s*(" + num + "\\s*周)" + parity, "i").exec(t);
    if (single) return single[1].replace(/\s+/g, "") + paritySuffix(single[0]);
    return "";
}

function extractSectionsStr(text) {
    var sectionMatch = /节次\s*[:：]?\s*(\d+)\s*[-至~～—－]\s*(\d+)/i.exec(text);
    if (sectionMatch) return sectionMatch[1] + "-" + sectionMatch[2] + "节";
    var rangeMatch = /第?\s*(\d+)\s*[-至~～—－]\s*(\d+)\s*节/i.exec(text);
    if (rangeMatch) return rangeMatch[1] + "-" + rangeMatch[2] + "节";
    var singleMatch = /第?\s*(\d+)\s*节/i.exec(text);
    if (singleMatch) return singleMatch[1] + "节";
    return "";
}

/**
 * 归一化 teacher / position 这类"可能带噪声"的字段。
 *
 * - 去首尾空白、压缩内部空白
 * - 去掉 "教师:" / "上课地点:" / "教室:" 这类标签前缀
 * - 去掉 "本部 " / "XX校区 " 这类校区前缀，以及 "泰山科技学院"
 * - 从第一个"非姓名/非地点"关键词处截断（教学班: / 学分: / 考核方式 ...）
 *
 * 目的：二维表分支与列表分支清洗力度不同，会产生 "张磊" vs
 * "张磊 教学班:传感器与检测技术-0031B 教学班组成:… 学分:3.0" 这种同一教师的两种写法，
 * 归一化到同一个值后，同一门课才能被 dedupeCourses 识别为重复。
 */
function normalizeMergeField(raw) {
    if (raw === undefined || raw === null) return "";
    var text = String(raw).replace(/\s+/g, " ").trim();
    text = text.replace(/^(教师|任课教师|上课地点|教室|地点)\s*[:：]\s*/, "");
    text = text.replace(/泰山科技学院/g, "");
    text = text.replace(/^(本部|校本部|[一-龥]{2,6}校区)\s+/, "");
    var stop = /(教学班组成|教学班|选课备注|考核方式|课程学时组成|课程学时|总学时|学时|学分|课程性质|课程属性|课程类别|课程类型|课序号|课程号|课程代码|开课单位|上课对象|授课对象|授课形式|人数|班级组成|班级)\s*[:：]?/;
    var m = stop.exec(text);
    if (m && m.index > 0) text = text.substring(0, m.index);
    return text.replace(/[，,;；/]+$/g, "").replace(/\s+/g, " ").trim();
}

/** 合并两个归一化字段值：相同取其一，不同用 "," 连接（去重、保序）。 */
function mergeMergeField(a, b) {
    var na = normalizeMergeField(a);
    var nb = normalizeMergeField(b);
    if (!na) return nb;
    if (!nb || na === nb) return na;
    var parts = na.split(",");
    if (parts.indexOf(nb) === -1) parts.push(nb);
    return parts.join(",");
}

/**
 * 课程去重
 *
 * 身份键：课程名 | 星期 | 周次 | 节次 —— 同一天、同一周次、同一节次的同名课就是同一门课。
 * teacher / position 不参与比较：它们在二维表分支与列表分支里清洗力度不同，
 * 参与比较会让重复课漏网（"课表整体重复"的第二道失效防线）。
 * 改为：首次出现时归一化写回；再次出现（键相同）时把 teacher / position 归一化后合并。
 */
function dedupeCourses(courses) {
    var map = {};
    var result = [];
    for (var i = 0; i < courses.length; i++) {
        var course = courses[i] || {};
        var day = course.day === undefined ? course.dayOfWeek : course.day;
        var key = [
            course.name || "",
            day === undefined || day === null ? "" : day,
            (course.weeks || []).join("_"),
            (course.sections || []).join("_")
        ].join("|");
        var kept = map[key];
        if (!kept) {
            course.teacher = normalizeMergeField(course.teacher);
            course.position = normalizeMergeField(course.position);
            map[key] = course;
            result.push(course);
        } else {
            kept.teacher = mergeMergeField(kept.teacher, course.teacher);
            kept.position = mergeMergeField(kept.position, course.position);
        }
    }
    return result;
}

// 三大解析器只合并字段一致的同一课槽。校区前缀属于地点身份。
function dedupeIdenticalLessons(courses) {
    var seen = Object.create(null);
    return courses.filter(function (course) {
        course.teacher = normalizeMergeField(course.teacher);
        course.position = String(course.position || "").replace(/\s+/g, " ").trim();
        var slot = [course.name, course.day, course.weeks, course.sections];
        var key = JSON.stringify(slot.concat(course.teacher, course.position));
        if (seen[key]) return false;
        seen[key] = true;
        return true;
    });
}

function timetableAttribute(attributes, name) {
    var match = new RegExp("(?:^|\\s)" + name + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))", "i").exec(attributes);
    return match ? (match[1] || match[2] || match[3] || "") : "";
}

function timetableSpan(attributes, name) {
    var value = timetableAttribute(attributes, name);
    return /^\d{1,2}$/.test(value) ? Math.max(1, Number(value)) : 1;
}

// 输出每个单元格在表中的实际列，并保留上一行跨行占用的单元格。
function timetableRows(html, strict) {
    var rows = [];
    var carried = [];
    var rowPattern = /<tr\b[^>]*>([\s\S]*?)<\/tr>/gi;
    var rowMatch;
    while ((rowMatch = rowPattern.exec(html)) !== null) {
        var columns = [];
        var cells = [];
        for (var i = 0; i < carried.length; i++) {
            if (carried[i] && carried[i].until > rows.length) columns[i] = carried[i].cell;
        }
        var index = 0;
        var cellPattern = /<(td|th)\b([^>]*)>([\s\S]*?)<\/\1>/gi;
        var match;
        while ((match = cellPattern.exec(rowMatch[1])) !== null) {
            while (columns[index]) index++;
            var cell = {
                html: match[3],
                column: index,
                isHeader: match[1].toLowerCase() === "th",
                width: timetableSpan(match[2], "colspan"),
                height: timetableSpan(match[2], "rowspan")
            };
            cells.push(cell);
            for (var offset = 0; offset < cell.width; offset++) {
                if (strict && columns[index]) return null;
                columns[index] = cell;
                carried[index++] = { cell: cell, until: rows.length + cell.height };
            }
        }
        rows.push({ cells: cells, columns: columns });
    }
    if (strict && carried.some(function (entry) { return entry && entry.until > rows.length; })) return null;
    return rows;
}

function timetableHeaderDay(text) {
    var match = /^(?:星期|周)?([一二三四五六日天])$/.exec(text);
    return match ? Math.min(7, "一二三四五六日天".indexOf(match[1]) + 1) : 0;
}

function timetableSections(text) {
    if (typeof text !== "string") return [];
    var parts = text.trim().replace(/^(?:节次\s*[:：]?|第)\s*/, "").replace(/\s*节$/, "")
        .replace(/[至~～—–－]/g, "-").split(/[,，、]/);
    var result = [];
    for (var i = 0; i < parts.length; i++) {
        var match = /^(\d{1,2})(?:\s*-\s*(\d{1,2}))?$/.exec(parts[i].trim());
        if (!match) return [];
        var start = Number(match[1]);
        var end = Number(match[2] || match[1]);
        if (start < 1 || end < start || end > 64) return [];
        for (var section = start; section <= end; section++) {
            if (result.indexOf(section) < 0) result.push(section);
        }
    }
    return result.sort(function (a, b) { return a - b; });
}

// v5 诊断正文的独立入口。仅允许纯表格、合法跨度和单元格文本。
// null 表示输入不是这种投影，[] 表示投影没有可无歧义回放的课程。
function parseTimetableProjection(html) {
    var attrs = '(?: (?:rowspan|colspan)="(?:[1-9]|[1-5]\\d|6[0-4])"){0,2}';
    var cell = "(?:<td" + attrs + ">[^<]*</td>|<th" + attrs + ">[^<]*</th>)";
    var row = '<tr>(?:\\s*' + cell + ')*\\s*</tr>';
    var group = ["thead", "tbody", "tfoot"].map(function (name) {
        return "<" + name + ">(?:\\s*" + row + ")*\\s*</" + name + ">";
    }).join("|");
    var pattern = /<table>[\s\S]*?<\/table>/gi;
    var tables = html.match(pattern);
    if (!tables || html.replace(pattern, "").trim()) return null;
    var flatTable = new RegExp("^<table>(?:\\s*" + row + ")*\\s*</table>$", "i");
    var groupedTable = new RegExp("^<table>(?:\\s*(?:" + group + "))*\\s*</table>$", "i");
    if (tables.some(function (table) {
        return /\b(rowspan|colspan)="\d+"\s+\1=/i.test(table) || (!flatTable.test(table) && !groupedTable.test(table));
    })) return null;

    var courses = [];
    for (var i = 0; i < tables.length; i++) {
        var groups = tables[i].match(/<(thead|tbody|tfoot)>[\s\S]*?<\/\1>/gi) || [tables[i]];
        var rowGroups = groups.map(function (part) { return timetableRows(part, true); });
        if (rowGroups.some(function (rows) { return rows === null; })) continue;
        courses = courses.concat(parseProjectionRows([].concat.apply([], rowGroups)));
    }
    return dedupeIdenticalLessons(courses);
}

function projectionColumn(text) {
    if (/^(?:课程(?:名|名称)?|科目(?:名称)?)$/.test(text)) return "name";
    if (/^(?:星期(?:几)?|上课日)$/.test(text)) return "day";
    if (/^周[次数](?:[（(]节次[）)])?$/.test(text)) return "weeks";
    if (/^(?:上课)?节次$/.test(text)) return "sections";
    if (/^(?:老师|教师|任课教师)$/.test(text)) return "teacher";
    if (/^(?:教室|地点|上课地点)$/.test(text)) return "position";
    return "";
}

function parseProjectionRows(rows) {
    for (var i = 0; i < rows.length; i++) {
        var row = rows[i];
        var labels = Object.create(null);
        var days = Object.create(null);
        var usedDays = Object.create(null);
        var ambiguous = false;
        for (var c = 0; c < row.columns.length; c++) {
            var cell = row.columns[c];
            if (!cell || cell.column !== c) continue;
            var text = projectionValue(cell.html);
            var label = projectionColumn(text);
            var day = /^(?:星期|周)/.test(text) ? timetableHeaderDay(text) : 0;
            if ((label || day) && (cell.width !== 1 || (label && labels[label] !== undefined) || usedDays[day])) {
                ambiguous = true;
                break;
            }
            if (label) labels[label] = cell.column;
            if (day) {
                days[cell.column] = day;
                usedDays[day] = true;
            }
        }
        if (ambiguous) continue;
        if (["name", "day", "weeks"].every(function (label) { return labels[label] !== undefined; })) {
            return parseProjectionList(rows.slice(i + 1), labels, row.columns.length);
        }
        var columns = Object.keys(days).map(Number);
        if (labels.sections !== undefined && columns.length && columns.every(function (column, index) {
            return column > labels.sections && column === columns[0] + index;
        })) {
            return parseProjectionGrid(rows.slice(i + 1), labels.sections, days, row.columns.length);
        }
    }
    return [];
}

function isCompleteProjectionRow(row, width) {
    if (row.columns.length !== width) return false;
    for (var c = 0; c < width; c++) {
        if (!row.columns[c]) return false;
    }
    return true;
}

function parseProjectionList(rows, labels, width) {
    var courses = [];
    for (var r = 0; r < rows.length; r++) {
        var row = rows[r];
        if (!isCompleteProjectionRow(row, width)) continue;
        function value(label) {
            var cell = row.columns[labels[label]];
            return cell && cell.width === 1 ? projectionValue(cell.html) : "";
        }
        var name = value("name");
        if (projectionColumn(name) === "name") break;
        var rawDay = value("day");
        var day = timetableHeaderDay(rawDay) || (/^[1-7]$/.test(rawDay) ? Number(rawDay) : 0);
        var time = projectionTime(value("weeks"), value("sections"));
        if (isProjectedCourseName(name) && day && time && time.weeks.length && time.sections.length) {
            courses.push({ name: name, day: day, weeks: time.weeks, sections: time.sections,
                teacher: value("teacher"), position: value("position") });
        }
    }
    return courses;
}

function parseProjectionGrid(rows, sectionColumn, days, width) {
    var courses = [];
    for (var r = 0; r < rows.length; r++) {
        var row = rows[r];
        if (!isCompleteProjectionRow(row, width)) continue;
        var axisLabel = projectionValue(row.columns[sectionColumn].html);
        if (projectionColumn(axisLabel) === "sections") break;
        for (var c = 0; c < row.cells.length; c++) {
            var cell = row.cells[c];
            var day = days[cell.column];
            if (!day || cell.width !== 1 || !cell.html.trim()) continue;
            var sections = [];
            for (var rr = r; rr < r + cell.height; rr++) {
                var occupied = rows[rr];
                var axis = occupied && occupied.columns[sectionColumn];
                var range = axis && axis.width === 1 && isCompleteProjectionRow(occupied, width)
                    ? timetableSections(projectionValue(axis.html)) : [];
                if (!range.length) { sections = []; break; }
                range.forEach(function (section) {
                    if (sections.indexOf(section) === -1) sections.push(section);
                });
            }
            if (!sections.length) continue;
            sections.sort(function (a, b) { return a - b; });
            var course = parseProjectionCell(cell.html, day, sections);
            if (course) courses.push(course);
        }
    }
    return courses;
}

function projectionValue(raw) {
    var text = decodeHtmlEntities(raw).trim();
    return /[<>]|\[已脱敏\]|[\r\n]/.test(text) ? "" : text;
}

function isProjectedCourseName(name) {
    return /[a-z\u3400-\u9fff]/i.test(name) && !projectionColumn(name) && !timetableHeaderDay(name)
        && !/^(?:空|空闲|无课|停课|课表|时间段|上午|下午|晚上)$/.test(name)
        && !/[:：]|^(?:第?\d+[\s\d,，-]*[周节])/.test(name);
}

function parseProjectionCell(raw, day, sections) {
    var lines = raw.split(/\r?\n/).map(function (line) { return line.trim(); }).filter(Boolean);
    var name = projectionValue(lines.shift() || "").replace(/^(?:课程(?:名称|名)?|科目(?:名称)?)\s*[:：]\s*/, "");
    if (!isProjectedCourseName(name)) return null;
    var fields = Object.create(null);
    for (var i = 0; i < lines.length; i++) {
        var optionalRedaction = /^(老师|教师|任课教师|教室|地点|上课地点)\s*[:：]\s*\[已脱敏\]$/.exec(lines[i]);
        var line = optionalRedaction ? optionalRedaction[1] + ":" : projectionValue(lines[i]);
        if (!line) return null;
        var labeled = /^([^:：]+)\s*[:：]\s*(.*)$/.exec(line);
        var key = labeled ? projectionColumn(labeled[1].trim()) : /周/.test(line) ? "weeks" : "";
        var value = labeled ? labeled[2] : line;
        if (!key || key === "name" || key === "day" || fields[key] !== undefined) return null;
        fields[key] = value;
    }
    var time = projectionTime(fields.weeks || "", fields.sections || "");
    if (!time || !time.weeks.length || (time.sections.length && String(time.sections) !== String(sections))) return null;
    return { name: name, day: day, weeks: time.weeks, sections: sections,
        teacher: fields.teacher || "", position: fields.position || "" };
}

function projectionTime(weekText, sectionText) {
    var embedded = /[（(\[]\s*(\d{1,2}(?:\s*-\s*\d{1,2})?)\s*节\s*[）)\]]/.exec(weekText);
    var sections = timetableSections(sectionText || (embedded ? embedded[1] : ""));
    if (sectionText && !sections.length) return null;
    if (embedded) {
        if (String(sections) !== String(timetableSections(embedded[1])) || !sections.length) return null;
        weekText = weekText.replace(embedded[0], "").trim();
    }
    return { weeks: parseExplicitWeeks(weekText), sections: sections };
}

function parseExplicitWeeks(text) {
    var parts = text.replace(/[至~～—–－]/g, "-").split(/[,，、;；]/);
    var weeks = [];
    for (var i = 0; i < parts.length; i++) {
        var part = parts[i].trim();
        var match = /^(?:第\s*)?(\d{1,2})(?:\s*-\s*(\d{1,2}))?\s*周?\s*(?:[（(]\s*([单双])周?\s*[）)])?$/.exec(part);
        if (!match) return [];
        var start = Number(match[1]);
        var end = Number(match[2] || match[1]);
        if (start < 1 || end < start || end > 53) return [];
        parseWeeks(part).forEach(function (week) {
            if (weeks.indexOf(week) < 0) weeks.push(week);
        });
    }
    return weeks.sort(function (a, b) { return a - b; });
}

// ---------------- 测试导出（仅 Node 环境生效，App 内 QuickJS 下 module 为 undefined，此段为死代码） ----------------
if (typeof module !== 'undefined' && module.exports) {
    module.exports = {
        parseWeeks: parseWeeks,
        extractWeeksStr: extractWeeksStr,
        parseSections: parseSections,
        extractSectionsStr: extractSectionsStr,
        stripTags: stripTags,
        stripWeekNoise: stripWeekNoise,
        dedupeCourses: dedupeCourses,
        normalizeMergeField: normalizeMergeField,
        mergeMergeField: mergeMergeField,
        // reportDropped 由各具体解析脚本（zhengfang.js/qiangzhi.js/kingosoft.js）在运行时调用，
        // 它们与本文件是拼接加载的；此处导出同时让静态分析识别其被使用。
        reportDropped: reportDropped
    };
}
