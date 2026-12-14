/**
 * 目录随包解析器及静态课表专用。先规范字段，再按包含教师和地点的完整课段身份去重。
 * 该文件在 common_parser_utils.js 后加载，保留共用解析器的表格识别及字段清理。
 */
(function () {
    function coursePosition(raw) {
        if (raw == null) return "";
        var text = String(raw).replace(/\s+/g, " ").trim()
            .replace(/^(上课地点|教室|地点)\s*[:：]\s*/, "")
            .replace(/泰山科技学院/g, "").trim();
        var campus = /^(本部|校本部|[一-龥]{1,6}校区)\s+/.exec(text);
        if (!campus) return normalizeMergeField(text);
        var room = normalizeMergeField(text.slice(campus[0].length));
        return room ? campus[1] + " " + room : campus[1];
    }

    function timeKey(values) {
        return Array.from(new Set(values)).sort(function (left, right) { return left - right; });
    }

    dedupeCourses = function (courses) {
        var seen = new Set();
        return courses.filter(function (course) {
            course.teacher = normalizeMergeField(course.teacher);
            course.position = coursePosition(course.position);
            var key = JSON.stringify([
                course.name, course.teacher, course.position,
                course.day === undefined ? course.dayOfWeek : course.day,
                timeKey(course.weeks), timeKey(course.sections)
            ]);
            if (seen.has(key)) return false;
            seen.add(key);
            return true;
        });
    };
})();
