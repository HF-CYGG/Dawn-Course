/* 破晓课程表网页内的独立演示。实际课表、教务账号和备份由 Android 应用处理。 */
import "./phone.css";

const wallClassPrefix = "dp-wall-";
// 使用基于文档 baseURI 的绝对 URL，避免 CSS 自定义属性在 dist/assets/*.css 中被按样式表目录错误解析。
const wallpaperUrl = (name) => {
  const base = typeof document !== "undefined" ? document.baseURI : "./";
  return `url("${new URL(`./art/${name}.webp`, base).href}")`;
};

function buildDawnPhone() {
  "use strict";

  const viewTitles = {
    week: "周课表",
    today: "今日课程",
    detail: "课程详情",
    adjust: "本次改期",
    alarm: "智能课程闹钟",
    import: "导入课程",
    school: "选择学校",
    sync: "教务同步",
    appearance: "外观与显示",
    transfer: "课表共享与互传",
    availability: "多人忙闲",
    backup: "备份与还原",
    settings: "设置",
    widget: "课程桌面小组件",
    add: "添加课程",
    files: "课表文件导入",
    generic: "通用教务导入",
    change: "审阅课程变更",
    notify: "通知与提醒",
    receive: "接收课表",
    profiles: "课表管理",
    records: "同步历史",
  };
  const wallpapers = ["morning", "noon", "sunset", "night", "sakura", "forest", "none"];
  const dayNames = ["周一", "周二", "周三", "周四", "周五", "周六", "周日"];
  const semesterMonday = Date.UTC(2026, 8, 7);
  const currentWeek = 8;
  const currentDay = 2;
  const sectionTimes = [
    [480, 525], [535, 580], [600, 645], [655, 700],
    [840, 885], [895, 940], [960, 1005], [1015, 1060], [1140, 1185], [1195, 1240],
  ];
  const startingRows = [];
  const breaks = [];
  // 与周课表一致，间隔至少 30 分钟才在节次轴里插入休息行。
  sectionTimes.forEach(([, end], index) => {
    const row = index + breaks.length + 1;
    startingRows.push(row);
    if (sectionTimes[index + 1]?.[0] - end >= 30) breaks.push(row + 1);
  });
  const colors = {
    blue: "薄雾蓝",
    sage: "松针绿",
    lavender: "铃兰紫",
    peach: "珊瑚橘",
    yellow: "麦穗黄",
    rose: "樱花粉",
    teal: "晴空青",
  };

  // 周一和第一节在模型中从 0 起算。星期与调课独立，备用课表共享周三三节课。
  const baseCourses = [
    { id: "math", name: "高等数学", room: "主楼东 204", day: 2, slot: 0, length: 2, color: "blue" },
    { id: "mechanics", name: "工程力学", room: "实训楼 102", day: 2, slot: 2, length: 2, color: "lavender" },
    { id: "lab", name: "大学物理实验", room: "理科楼 301", teacher: "陈老师（示例）", note: "实验前阅读示例讲义。",
      day: 2, slot: 4, length: 2, color: "peach" },
  ];
  const campusCourses = [
    { id: "drawing", name: "工程制图", room: "实训楼 206", day: 0, slot: 0, length: 2, color: "teal" },
    { id: "english", name: "大学英语", room: "主楼西 305", day: 0, slot: 4, length: 2, color: "lavender" },
    { id: "reading", name: "经典阅读", room: "图书馆 201", day: 0, slot: 8, length: 2, color: "rose" },
    { id: "physics", name: "大学物理", room: "理科楼 208", day: 1, slot: 2, length: 2, color: "sage" },
    { id: "program", name: "程序设计", room: "信息楼 405", day: 1, slot: 6, length: 2, color: "blue" },
    { id: "linear", name: "线性代数", room: "主楼东 302", day: 3, slot: 0, length: 2, color: "yellow" },
    { id: "sport", name: "大学体育", room: "综合馆", day: 3, slot: 6, length: 2, color: "sage" },
    { id: "circuits", name: "电路基础", room: "理科楼 102", day: 4, slot: 2, length: 2, color: "teal" },
    { id: "design", name: "设计导论", room: "创意楼 202", day: 4, slot: 4, length: 2, color: "rose" },
    { id: "photography", name: "校园摄影", room: "艺术楼 104", day: 5, slot: 4, length: 2, color: "yellow", oddOnly: true },
  ];
  const projectCourses = [
    { id: "model", name: "建模实践", room: "实训楼 303", day: 0, slot: 2, length: 2, color: "sage" },
    { id: "creative", name: "创意写作", room: "创意楼 101", day: 1, slot: 4, length: 2, color: "rose" },
    { id: "workshop", name: "工作坊", room: "实训楼 401", day: 3, slot: 2, length: 2, color: "lavender" },
    { id: "art", name: "艺术鉴赏", room: "艺术楼 203", day: 4, slot: 0, length: 2, color: "yellow" },
    { id: "field", name: "城市观察", room: "图书馆 302", day: 5, slot: 4, length: 2, color: "teal" },
  ];
  const profiles = [
    { name: "校园课表", term: "2026 年秋季学期", courses: [...baseCourses, ...campusCourses] },
    { name: "项目课表", term: "2026 年秋季学期", courses: [...baseCourses, ...projectCourses] },
  ];
  // 同步记录指向固定的第 8 周课次，独立于打开同步中心前浏览的周次。
  const syncLabProposal = { courseId: "lab", week: currentWeek, day: currentDay + 1 };

  // 图标只使用当前色，避免画廊深浅主题切换时残留原图颜色。
  const paths = {
    refresh: '<path d="M20 7v5h-5M20 12a8 8 0 1 0-2.3 5.7M20 12l-3-3"/>',
    plus: '<path d="M12 5v14M5 12h14"/>',
    minus: '<path d="M5 12h14"/>',
    people: '<path fill="currentColor" stroke="none" d="M12 3.4a3.55 3.55 0 1 0 0 7.1 3.55 3.55 0 0 0 0-7.1ZM5.1 7a2.6 2.6 0 1 0 0 5.2 2.6 2.6 0 0 0 0-5.2Zm13.8 0a2.6 2.6 0 1 0 0 5.2 2.6 2.6 0 0 0 0-5.2ZM12 12c-3.15 0-6.6 1.45-6.6 4.05V20h13.2v-3.95c0-2.6-3.45-4.05-6.6-4.05Zm-7.6 1.3C1.8 13.6.4 14.75.4 16.4V20h3.4v-3.95c0-1.05.18-1.96.6-2.75Zm15.2 0c.42.8.6 1.7.6 2.75V20h3.4v-3.6c0-1.65-1.4-2.8-4-3.1Z"/>',
    settings: '<path fill="currentColor" stroke="none" d="M9.8 2h4.4l.5 2.7c.7.26 1.36.63 1.97 1.1l2.6-.94 2.2 3.8-2.1 1.8a8.5 8.5 0 0 1 0 2.25l2.1 1.82-2.2 3.8-2.63-.94a7.7 7.7 0 0 1-1.94 1.1l-.5 2.71H9.8l-.5-2.7a7.7 7.7 0 0 1-1.97-1.1l-2.6.94-2.2-3.8 2.1-1.8a8.5 8.5 0 0 1 0-2.25l-2.1-1.82 2.2-3.8 2.63.94a7.7 7.7 0 0 1 1.94-1.1L9.8 2Zm2.2 6.18a3.83 3.83 0 1 0 0 7.66 3.83 3.83 0 0 0 0-7.66Z"/>',
    chevron: '<path d="m9 6 6 6-6 6"/>',
    down: '<path d="m6 9 6 6 6-6"/>',
    caret: '<path d="m5 8 7 8 7-8Z" fill="currentColor" stroke="none"/>',
    arrow: '<path d="M4 12h15m-6-6 6 6-6 6"/>',
    back: '<path d="M20 12H4m7-7-7 7 7 7"/>',
    close: '<path d="m6 6 12 12M18 6 6 18"/>',
    check: '<path d="m5 12 5 5 9-10"/>',
    grid: '<rect x="3" y="5" width="18" height="14" rx="2"/><path d="M8 5v14m4-14v14m4-14v14"/>',
    calendar: '<rect x="3" y="5" width="18" height="16" rx="2"/><path d="M7 3v4m10-4v4M3 10h18m-14 5h3m4 0h3"/>',
    pin: '<path d="M19 9c0 5-7 11-7 11S5 14 5 9a7 7 0 1 1 14 0Z"/><circle cx="12" cy="9" r="2.3"/>',
    person: '<circle cx="12" cy="7" r="3.5"/><path d="M5 21v-1.5a7 7 0 0 1 14 0V21"/>',
    clock: '<circle cx="12" cy="12" r="9"/><path d="M12 7v5l4 2"/>',
    change: '<path d="M4 7h15m-4-4 4 4-4 4M20 17H5m4-4-4 4 4 4"/>',
    edit: '<path d="m5 15-1 5 5-1L20 8l-4-4L5 15Zm9-9 4 4"/>',
    trash: '<path d="M4 6h16m-14 0 1 15h10l1-15M9 6V3h6v3m-5 4v7m4-7v7"/>',
    globe: '<circle cx="12" cy="12" r="9"/><ellipse cx="12" cy="12" rx="4" ry="9"/><path d="M3 12h18M5 7h14M5 17h14"/>',
    file: '<path d="M6 3h8l4 4v14H6zM14 3v5h4M9 12h6m-6 4h6"/>',
    folder: '<path d="M4 5h6l2 3h8v12H4z"/>',
    share: '<path d="m7 11 9-5M7 13l9 5"/><circle cx="5" cy="12" r="2.5"/><circle cx="18" cy="5" r="2.5"/><circle cx="18" cy="19" r="2.5"/>',
    shield: '<path d="M12 3 4.5 6.5v5c0 4.8 3.4 7.7 7.5 9.5 4.1-1.8 7.5-4.7 7.5-9.5v-5L12 3Z"/><path d="m8.5 12 2.3 2.3 4.8-4.8"/>',
    search: '<circle cx="10.5" cy="10.5" r="5.5"/><path d="m15 15 4.5 4.5"/>',
    bulb: '<path d="M8 16c0-2-3-3.3-3-7a7 7 0 1 1 14 0c0 3.7-3 5-3 7M8 17h8m-7 3h6m-4 2h2"/>',
    alarm: '<circle cx="12" cy="13" r="7.5"/><path d="M12 9v4l3 2M4 6l3-3m13 3-3-3m-9 17-2 2m10-2 2 2"/>',
    bell: '<path d="M5 17h14c-1.5-1.8-2-3.8-2-7a5 5 0 1 0-10 0c0 3.2-.5 5.2-2 7Zm5 3a2 2 0 0 0 4 0"/>',
    download: '<path d="M12 3v12m-5-5 5 5 5-5M5 20h14"/>',
    upload: '<path d="M12 16V4M7 9l5-5 5 5M5 20h14"/>',
    send: '<path fill="currentColor" stroke="none" d="M3 4v6l12 2-12 2v6l19-8Z"/>',
    cap: '<path d="m2.5 9 9.5-5 9.5 5-9.5 5-9.5-5ZM6 11v5l6 3 6-3v-5m3.5-2v7"/>',
    lock: '<rect x="6" y="10" width="12" height="11" rx="2"/><path d="M8.5 10V6.5a3.5 3.5 0 0 1 7 0V10m-3.5 4v3"/>',
    image: '<rect x="3" y="3" width="18" height="18" rx="3"/><circle cx="15.5" cy="8.5" r="1"/><path d="m4 17 5-6 5 6 3-3 4 4"/>',
    palette: '<path d="M21 11a9 9 0 1 0-9 10h1.4a2 2 0 0 0 1.5-3.3A1 1 0 0 1 16 16h2a3 3 0 0 0 3-3Z"/><path stroke-width="2.8" d="M7 11h.01m3-4h.01m5 1h.01m2 4h.01"/>',
    sun: '<circle cx="12" cy="12" r="4"/><path d="M12 2v2m0 16v2M2 12h2m16 0h2M5 5l1.5 1.5m11 11L19 19M19 5l-1.5 1.5m-11 11L5 19"/>',
    moon: '<path fill="currentColor" stroke="none" d="M21 15.1A9.5 9.5 0 0 1 8.9 3 9.5 9.5 0 1 0 21 15.1Z"/>',
    sliders: '<path d="M4 6h16M4 12h16M4 18h16M8 3v6m8 0v6m-6 0v6"/>',
    info: '<circle cx="12" cy="12" r="9"/><path d="M12 11v5m0-8h.01"/>',
    history: '<path d="M4 12a8 8 0 1 1 2.3 5.7M4 12V6m0 6h6m2-5v5l3 2"/>',
    cloud: '<path d="M7 18a4.5 4.5 0 0 1-.9-8.9 6 6 0 0 1 11.5-1A5 5 0 0 1 17 18H7Z"/><path d="M12 10v5m-2-2 2 2 2-2"/>',
    wifi: '<path fill="currentColor" stroke="none" d="M1 7.5a17.3 17.3 0 0 1 22 0L12 21Z"/>',
    signal: '<path fill="currentColor" stroke="none" d="M21 3v18H3Z"/>',
    battery: '<path fill="currentColor" stroke="none" d="M9 2h6v2h3a1 1 0 0 1 1 1v15a1 1 0 0 1-1 1H6a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1h3Z"/>',
    mirror: '<rect x="7" y="4" width="13" height="14" rx="1"/><path d="M4 7v14h13"/>',
    list: '<rect x="3" y="3" width="18" height="18" rx="2"/><path d="M10 7h7m-7 5h7m-7 5h7M7 7h.01M7 12h.01M7 17h.01"/>',
    cloudSync: '<path d="M7 18H5a4 4 0 0 1-.2-8 7.1 7.1 0 0 1 13.8 1.2A4 4 0 0 1 19 19h-1m-8-4 2-2 2 2m-4 4 2 2 2-2m-2-6v8"/>',
  };
  const icon = (name) => '<svg class="dp-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">' + paths[name] + "</svg>";

  // 模板仅接收本模块常量、已归一化的选项和生成的日期。演示不接收表单或网络数据。
  function control(state, content, action, className = "", attributes = "") {
    if (state.interactive && action) {
      return '<button type="button" class="dp-control ' + className + '" data-dp-action="' + action + '" ' + attributes + ">" + content + "</button>";
    }
    return '<span class="' + className + (state.interactive && !action ? " dp-preview-only" : "") + '">' + content + "</span>";
  }

  function iconControl(state, name, label, action = "") {
    if (state.interactive && action) {
      return control(state, icon(name), action, "dp-icon-hit", 'aria-label="' + label + '"');
    }
    return '<span class="dp-icon-hit dp-icon-display" aria-hidden="true">' + icon(name) + "</span>";
  }

  const pill = (label, className = "") => '<span class="dp-pill ' + className + '">' + label + "</span>";
  const group = (content) => '<div class="dp-group">' + content + "</div>";
  const section = (label, content, badge = "") => '<section class="dp-section"><h3>' + label + badge + "</h3>" + content + "</section>";
  const segment = (labels, selected) => '<div class="dp-segment">' + labels.map((label, index) =>
    '<span class="' + (index === selected ? "dp-selected" : "") + '">' + label + "</span>").join("") + "</div>";
  const toggle = (enabled) => '<span class="dp-toggle' + (enabled ? " dp-on" : "") + '" role="img" aria-label="' + (enabled ? "已开启" : "已关闭") + '"></span>';
  const choice = (selected) => '<span class="dp-choice' + (selected ? " dp-on" : "") + '" role="img" aria-label="' + (selected ? "已选" : "未选") + '">' + (selected ? icon("check") : "") + "</span>";

  function row(state, { name, title, description, end, action, tint, badge, value, arrow = false }) {
    const symbol = name ? '<span class="dp-row-icon' + (tint ? " dp-tint-" + tint : "") + '">' + icon(name) + "</span>" : "";
    const label = '<span class="dp-row-label"><strong>' + title + "</strong>" + (badge || "") +
      (description ? '<small>' + description + "</small>" : "") + "</span>";
    const trailing = (value ? '<small class="dp-row-value">' + value + "</small>" : "") +
      (end || ((action || arrow) ? icon("chevron") : ""));
    const content = symbol + label + (trailing ? '<span class="dp-row-end">' + trailing + "</span>" : "");
    if (state.interactive && action) return control(state, content, action, "dp-row");
    return '<div class="dp-row">' + content + "</div>";
  }

  function actionButton(state, text, action, options = {}) {
    const content = (options.icon ? icon(options.icon) : "") + text;
    return control(state, content, action, options.secondary ? "dp-button dp-secondary" : "dp-button", options.attributes);
  }

  const time = (minutes) => String(Math.floor(minutes / 60)).padStart(2, "0") + ":" + String(minutes % 60).padStart(2, "0");
  const dayAt = (week, day) => new Date(semesterMonday + ((week - 1) * 7 + day) * 86400000);
  const dateLabel = (date) => (date.getUTCMonth() + 1) + "月" + date.getUTCDate() + "日";
  const todayDate = dayAt(currentWeek, currentDay);
  const tomorrowDate = dayAt(currentWeek, currentDay + 1);
  const period = (course) => "第 " + (course.slot + 1) + (course.length > 1 ? "–" + (course.slot + course.length) : "") + " 节";
  const range = (course) => time(sectionTimes[course.slot][0]) + "–" + time(sectionTimes[course.slot + course.length - 1][1]);

  // 放大图鉴按现有滚动节点接管焦点，试用实例由手机自身提供滚动入口。
  function scrollRegion(state, title, isSheet = false) {
    return state.interactive && (!state.layer || isSheet) ? ' tabindex="0" role="region" aria-label="' + title + '"' : "";
  }

  function colorFor(state, course) {
    return state.schedule.colors.get(course.id) || course.color;
  }

  function dayFor(state, course, week) {
    return course.id === "lab" && state.schedule.labMoved && week === currentWeek ? currentDay + 1 : course.day;
  }

  function coursesFor(state, week, day) {
    return profiles[state.profile].courses
      .filter((course) => (!course.oddOnly || week % 2 === 1) && (day === undefined || dayFor(state, course, week) === day))
      .sort((first, second) => first.slot - second.slot || dayFor(state, first, week) - dayFor(state, second, week));
  }

  function selectedCourse(state) {
    return profiles[state.profile].courses.find((course) => course.id === state.course);
  }

  // 今日始终显示当前周。保留浏览周，返回周课表时仍可回到原位置。
  function displayedWeek(state) {
    return state.view === "today" ? currentWeek : state.week;
  }

  function toolbar(state) {
    const week = displayedWeek(state);
    const label = '<span class="dp-week-number">第 ' + week + " 周" + icon("caret") + "</span>" +
      '<span class="dp-week-current">' + (week === currentWeek ? "本周" : profiles[state.profile].name) + "</span>";
    return '<div class="dp-week-toolbar">' +
      control(state, label, "weeks", "dp-week-selector", 'aria-expanded="' + state.weekMenu + '"') +
      '<div class="dp-toolbar-actions">' +
      iconControl(state, "refresh", "教务同步", "open:sync") +
      iconControl(state, "plus", "添加课程", "open:add") +
      iconControl(state, "people", "课表共享与互传", "open:transfer") +
      iconControl(state, "settings", "设置", "open:settings") + "</div></div>";
  }

  function weekMenu(state) {
    const selectedWeek = displayedWeek(state);
    return '<div class="dp-menu" role="group" aria-label="选择周次">' +
      Array.from({ length: 20 }, (_, index) => {
        const week = index + 1;
        return control(state, (week === selectedWeek ? icon("check") : "") + "第 " + week + " 周" +
          (week === currentWeek ? pill("本周") : ""), "week:" + week, "dp-menu-option", 'aria-pressed="' + (week === selectedWeek) + '"');
      }).join("") + "</div>";
  }

  function weekTimeMarkerMetrics({ week, minutes }) {
    if (week !== currentWeek || minutes < sectionTimes[0][0]) return null;
    const slot = sectionTimes.findIndex(([, end]) => minutes < end);
    if (slot < 0) return null;
    const [start, end] = sectionTimes[slot];
    const row = startingRows[slot];
    const inPause = minutes < start;
    const periods = slot + (inPause ? 0 : (minutes - start) / (end - start));
    // 长休息沿休息行插值，短课间的两个相邻时间锚点共用同一纵坐标。
    const remainingPause = inPause && breaks.includes(row - 1) ?
      (start - minutes) / (start - sectionTimes[slot - 1][1]) : 0;
    const pauseRows = row - 1 - slot - remainingPause;
    return {
      offset: `calc(${periods} * var(--dp-period-height) + ${pauseRows} * var(--dp-break-height))`,
      label: time(minutes),
    };
  }

  function weekTimeMarker(state) {
    const metrics = weekTimeMarkerMetrics(state);
    if (!metrics) return "";
    return '<div class="dp-time-marker" style="--dp-time-offset:' + metrics.offset + '" aria-hidden="true"><span>' + metrics.label + "</span></div>";
  }

  function weekView(state) {
    const days = dayNames.map((name, day) => {
      const date = dayAt(state.week, day);
      const today = state.week === currentWeek && day === currentDay;
      const label = "<strong>" + name + "</strong><small>" + date.getUTCDate() + "</small>";
      return control(state, label, today ? "today:header" : "", "dp-day" + (today ? " dp-current" : ""),
        'aria-label="' + dateLabel(date) + name + '，查看今日课程"');
    }).join("");
    const axis = sectionTimes.map(([start, end], index) =>
      '<div class="dp-axis" style="grid-row:' + startingRows[index] + '"><strong>' + (index + 1) + "</strong><small>" +
      time(start) + "</small><small>" + time(end) + "</small></div>").join("");
    const rules = startingRows.map((line) => '<div class="dp-grid-rule" style="grid-row:' + line + '" aria-hidden="true"></div>').join("");
    const pauses = breaks.map((line) => '<div class="dp-grid-break" style="grid-row:' + line + '">休息</div>').join("");
    const cards = coursesFor(state, state.week).map((course) => {
      const start = startingRows[course.slot];
      const last = startingRows[course.slot + course.length - 1];
      const day = dayFor(state, course, state.week);
      const moved = day !== course.day;
      const label = (moved ? '<span class="dp-course-badge">已调课</span>' : "") +
        '<strong>' + course.name + '</strong><small>' + course.room + "</small>";
      return '<div class="dp-course-slot" style="grid-area:' + start + "/" + (day + 2) + "/" + (last + 1) + "/" + (day + 3) + '">' +
        control(state, label, "course:" + course.id, "dp-course dp-color-" + colorFor(state, course) + (moved ? " dp-moved" : ""),
          'aria-label="' + dayNames[day] + "，" + range(course) + "，" + course.name + "，" + course.room + (moved ? "，已调课" : "") + '"') +
        (state.interactive && course.id === "lab" ? '<span class="dp-course-highlight" aria-hidden="true"></span>' : "") +
        "</div>";
    }).join("");
    const trackRows = sectionTimes.flatMap((_, index) => breaks.includes(startingRows[index] + 1) ?
      ["var(--dp-period-height)", "var(--dp-break-height)"] : ["var(--dp-period-height)"]).join(" ");
    return '<div class="dp-week">' + toolbar(state) +
      '<div class="dp-days">' + days + "</div>" +
      '<div class="dp-week-scroll dp-scroll"' + scrollRegion(state, "周课表节次与课程") + '>' +
      '<div class="dp-week-grid" style="grid-template-rows:' + trackRows + '">' + rules + axis + pauses + weekTimeMarker(state) + cards + "</div></div>" +
      '<div class="dp-week-foot">' + control(state, icon("down") + "今日课程", "today:footer", "dp-inline-pill") +
      (state.interactive && state.schedule.labMoved && state.week === currentWeek ?
        '<span class="dp-move-feedback">' + pill("实验课已调至周四") +
          control(state, "撤销", "undo", "dp-inline-pill") + "</span>" : "") + "</div>" +
      (state.weekMenu && state.interactive ? weekMenu(state) : "") + "</div>";
  }

  function todayCard(state, course, phase) {
    const [start, end] = [sectionTimes[course.slot][0], sectionTimes[course.slot + course.length - 1][1]];
    const color = " dp-color-" + colorFor(state, course);
    const active = phase === "active";
    const percentage = Math.round((state.minutes - start) / (end - start) * 100);
    const detail = '<small class="dp-today-detail"><span class="dp-today-room"><bdi dir="ltr">' + course.room + "</bdi></span>" +
      (course.teacher ? '<span aria-hidden="true">·</span><span class="dp-today-teacher">' + course.teacher + "</span>" : "") + "</small>";
    const content = '<span class="dp-today-time"><strong>' + time(start) + "</strong><small>" + time(end) +
      '</small></span><span class="dp-course-stroke" aria-hidden="true"></span><span class="dp-today-course"><strong>' +
      course.name + "</strong>" + detail + (active ? '<small class="dp-today-remaining">剩余 ' + (end - state.minutes) +
        ' 分钟</small>' : "") + "</span>" +
      (active ? '<span class="dp-today-progress" role="progressbar" aria-label="当前课程进度" aria-valuenow="' +
        percentage + '" style="--dp-progress:' + percentage + '%"></span>' : "");
    return control(state, content, phase === "tomorrow" ? "" : "course:" + course.id, "dp-today-card dp-today-" + phase + color);
  }

  function todayView(state) {
    const week = displayedWeek(state);
    const courses = coursesFor(state, week, currentDay);
    const ongoing = courses.filter((course) => sectionTimes[course.slot][0] <= state.minutes && state.minutes < sectionTimes[course.slot + course.length - 1][1]);
    const pending = courses.filter((course) => sectionTimes[course.slot][0] > state.minutes);
    const ended = courses.filter((course) => sectionTimes[course.slot + course.length - 1][1] <= state.minutes);
    const tomorrow = coursesFor(state, week, currentDay + 1);
    const title = '<div class="dp-today-header"><div><h2>' + dateLabel(todayDate) + "</h2><p>第 " + week + " 周 · " +
      dayNames[currentDay] + " · 今日 " + courses.length + " 节课</p></div>" +
      control(state, icon("grid") + "周课表", "weekly", "dp-inline-pill") + "</div>";
    return '<div class="dp-today">' + toolbar(state) + title + '<div class="dp-today-content dp-scroll"' +
      scrollRegion(state, "今日课次") + '>' +
      (ongoing.length ? section("正在上课", ongoing.map((course) => todayCard(state, course, "active")).join("")) : "") +
      (pending.length ? section("待上课程", pending.map((course) => todayCard(state, course, "upcoming")).join("")) : "") +
      (ended.length ? section("已结束课程", ended.map((course) => todayCard(state, course, "ended")).join("")) : "") +
      (!ongoing.length && !pending.length ? section("明日课程", tomorrow.map((course) => todayCard(state, course, "tomorrow")).join("")) : "") +
      "</div>" + (state.weekMenu && state.interactive ? weekMenu(state) : "") + "</div>";
  }

  function widgetView(state) {
    const remainingToday = coursesFor(state, currentWeek, currentDay).filter((course) =>
      sectionTimes[course.slot + course.length - 1][1] > state.minutes);
    const showTomorrow = state.tomorrow;
    const day = currentDay + Number(showTomorrow);
    const available = showTomorrow ? coursesFor(state, currentWeek, day) : remainingToday;
    const first = available[0];
    let featured = '<div class="dp-widget-empty">' + (showTomorrow ? "明日无课" : "今日课程已结束") + "</div>";
    if (first) {
      const start = sectionTimes[first.slot][0];
      const end = sectionTimes[first.slot + first.length - 1][1];
      const soon = start - state.minutes;
      const live = !showTomorrow && state.minutes >= start;
      const badge = live ? pill("进行中", "dp-widget-live") :
        !showTomorrow && soon <= 60 ? pill(soon + " 分钟后", "dp-widget-soon") : "";
      const progress = live ? '<progress class="dp-widget-progress" max="100" value="' +
        Math.round((state.minutes - start) / (end - start) * 100) + '" aria-label="当前课程进度"></progress>' : "";
      featured = '<div class="dp-widget-feature dp-color-' + colorFor(state, first) + '"><div class="dp-widget-time' +
        (badge ? " dp-widget-priority" : "") + '"><strong>' + time(start) + "</strong><small>" + time(end) + "</small></div>" +
        '<div class="dp-widget-inner"><div class="dp-widget-course"><span class="dp-course-stroke" aria-hidden="true"></span><strong>' +
        first.name + "</strong>" + badge + '</div><small class="dp-widget-place">' +
        [first.room, first.teacher].filter(Boolean).join(" · ") + "</small>" + progress + "</div></div>";
    }
    const countAfterFirst = Math.max(0, available.length - 1);
    const rest = available.slice(1, 3).map((course, index) =>
      '<div class="dp-widget-row dp-widget-follow-' + (index + 1) + ' dp-color-' + colorFor(state, course) + '">' +
      '<strong class="dp-widget-time">' + time(sectionTimes[course.slot][0]) +
      '</strong><span class="dp-course-stroke" aria-hidden="true"></span><strong class="dp-widget-name">' +
      course.name + "</strong><small>" + course.room + "</small></div>").join("");
    const overflow = [0, 1, 2].map((visible) => {
      const more = countAfterFirst - visible;
      return more > 0 ? '<small class="dp-widget-overflow dp-widget-overflow-' + visible + '">另有 ' + more + " 节课</small>" : "";
    }).join("");
    const toggleLabel = showTomorrow ? "看今天" : "看明日";
    return '<div class="dp-widget"><div class="dp-widget-head"><div class="dp-widget-heading"><strong>第 ' + currentWeek +
      ' 周</strong><small>' + dayNames[day] + " · " + dateLabel(dayAt(currentWeek, day)) + "</small></div>" +
      control(state, '<span>' + toggleLabel + "</span>", "widget-day", "dp-widget-switch") +
      '</div><div class="dp-widget-list">' + featured + rest + '</div>' + overflow + "</div>";
  }

  function courseSheetHeader(state, title, { course, subtitle, back = false, closeLabel = "关闭" } = {}) {
    return '<div class="dp-course-sheet-head" data-dp-focus tabindex="-1">' +
      (back ? iconControl(state, "back", "返回课程详情", "layer:detail") : "") +
      (course ? '<span class="dp-course-title-mark dp-color-' + colorFor(state, course) + '" aria-hidden="true"></span>' : "") +
      '<div class="dp-course-sheet-title"><h2>' + title + "</h2>" +
      (subtitle ? "<small>" + subtitle + "</small>" : "") + "</div>" +
      iconControl(state, "close", closeLabel, "close-sheet") + "</div>";
  }

  function detailView(state) {
    const course = selectedCourse(state);
    const week = state.courseWeek;
    const day = dayFor(state, course, week);
    const moved = day !== course.day;
    const date = dateLabel(dayAt(week, day)) + dayNames[day];
    const adjustable = course.id === "lab" && week === currentWeek;
    return courseSheetHeader(state, course.name, { course, closeLabel: "关闭课程详情" }) +
      (moved ? '<div class="dp-course-sheet-tags">' + pill("已调课", "dp-modified-pill") + "</div>" : "") +
      group(row(state, { name: "clock", title: "上课时间", description: date + " · " + range(course) }) +
        (course.room ? row(state, { name: "pin", title: "上课地点", description: course.room }) : "") +
        (course.teacher ? row(state, { name: "person", title: "任课教师", description: course.teacher }) : "") +
        row(state, { name: "calendar", title: "节次与周次", description: "第 " + week + " 周 · " + period(course) }) +
        (course.note ? row(state, { name: "info", title: "备注", description: course.note }) : "")) +
      '<div class="dp-sheet-actions"><span class="dp-detail-delete">' + iconControl(state, "trash", "删除课程") + "</span>" +
      actionButton(state, moved ? "调整记录" : "调课", adjustable ? (moved ? "layer:adjust-history" : "layer:adjust") : "", { secondary: true }) +
      actionButton(state, "编辑", "edit-course") + "</div>";
  }

  function adjustView(state) {
    const course = selectedCourse(state);
    return courseSheetHeader(state, viewTitles.adjust, { back: true, subtitle: course.name }) +
      group(row(state, { title: "上课日期（YYYY-MM-DD）", description: tomorrowDate.toISOString().slice(0, 10), end: icon("calendar") }) +
        row(state, { title: "开始时间（HH:mm）", description: time(sectionTimes[course.slot][0]), end: icon("clock") }) +
        row(state, { title: "结束时间（HH:mm）", description: time(sectionTimes[course.slot + course.length - 1][1]), end: icon("clock") }) +
        row(state, { title: "教室", description: course.room })) +
      '<p class="dp-sheet-note">只调整这一次，其他周的课程安排不变。</p><div class="dp-sheet-actions">' +
      actionButton(state, "取消", "layer:detail", { secondary: true }) +
      actionButton(state, state.schedule.labMoved ? "撤销调整" : "保存", state.schedule.labMoved ? "undo" : "move") + "</div>";
  }

  function adjustmentHistory(state) {
    const moved = state.schedule.labMoved;
    return courseSheetHeader(state, "调整记录", { back: true, subtitle: selectedCourse(state).name }) +
      section("大学物理实验", group(row(state, { name: "change", title: moved ? "单次调课 · 第 8 周" : "暂无调整",
        description: moved ? dateLabel(todayDate) + "周三 14:00 → " + dateLabel(tomorrowDate) + "周四 14:00" : "该课次仍在周三 14:00",
        end: moved ? pill("仅本周") : "" }))) +
      '<div class="dp-sheet-actions">' + actionButton(state, "关闭", "close-sheet", { secondary: true }) +
      actionButton(state, "撤销调整", moved ? "undo" : "") + "</div>";
  }

  function pageHeader(state, title, trailing = "") {
    return '<div class="dp-page-bar" data-dp-focus tabindex="-1">' + iconControl(state, "back", "返回", "back") +
      "<h2>" + title + "</h2>" + trailing + "</div>";
  }

  function page(state, view, content, footer = "", trailing = "", title = viewTitles[view]) {
    return '<div class="dp-page dp-page-' + view + '">' + pageHeader(state, title, trailing) +
      '<div class="dp-page-body dp-scroll"' + scrollRegion(state, title + "内容") + '>' + content +
      "</div>" + (footer ? '<div class="dp-page-foot">' + footer + "</div>" : "") + "</div>";
  }
  function importBody(state) {
    return '<div class="dp-lead"><h3>选择导入方式</h3><p>使用学校教务系统、课表文件或 WakeUp 分享。</p></div>' +
      group(row(state, { name: "globe", title: "教务系统网页导入", description: "按学校、校区和学生身份选择入口",
        action: "layer:school", badge: pill("推荐"), tint: "blue" })) +
      section("其他方式", group(row(state, { name: "file", title: "课表文件导入",
        description: "支持 HTML、XLSX、UTF-8 CSV、ICS 和 WakeUp 导出", action: "layer:files" }) +
        row(state, { name: "share", title: "WakeUp 分享", description: "粘贴分享文本或口令", arrow: true }) +
        row(state, { name: "shield", title: "强智 API 导入", description: "从强智教务系统获取个人课表", arrow: true })));
  }

  function schoolView(state) {
    const schools = [
      ["A", "安徽财经大学", "安徽电气工程职业技术学院", "安徽中医药高等专科学校"],
      ["B", "北部湾大学", "北方工业大学", "北京工商大学", "北京交通大学", "北京师范大学珠海校区", "北京邮电大学"],
      ["C", "常州大学", "常州机电职业技术学院"],
    ];
    return '<div class="dp-directory-heading" data-dp-focus tabindex="-1"><h2>选择学校</h2>' +
      iconControl(state, "refresh", "刷新目录") + iconControl(state, "close", "关闭", "close-sheet") + "</div>" +
      '<div class="dp-search">' + icon("search") + "校名、别名或网址</div>" +
      '<div class="dp-directory"><div>' + schools.map(([letter, ...names]) =>
        section(letter, group(names.map((title) => row(state, { title })).join("")))).join("") +
      '</div><div class="dp-directory-index" aria-hidden="true">' +
      "ABCDFGHJKLMNQSTWXYZ".split("").map((letter) => "<span>" + letter + "</span>").join("") + "</div></div>" +
      '<div class="dp-directory-footer"><span>找不到学校？</span>' + actionButton(state, "通用教务导入", "layer:generic", { secondary: true }) + "</div>";
  }

  function genericView(state) {
    return courseSheetHeader(state, "选择通用教务系统") +
      group(row(state, { name: "bulb", title: "智能识别", description: "自动识别教务系统和课表提取方式", tint: "blue", badge: pill("推荐") })) +
      group(row(state, { title: "正方教务系统", description: "使用对应系统解析器" }) +
        row(state, { title: "强智教务系统", description: "使用对应系统解析器" }) +
        row(state, { title: "金智教务系统", description: "使用对应系统解析器" }) +
        row(state, { title: "树维教务系统", description: "使用智能识别或文件导入" }));
  }

  function filesView(state) {
    return courseSheetHeader(state, "选择课表文件") +
      '<p class="dp-sheet-note">支持本地解析与预览课程。以下为应用支持的格式。</p>' +
      group(row(state, { name: "globe", title: "HTML 网页", description: "教务系统保存的个人课表网页" }) +
        row(state, { name: "grid", title: "XLSX 或 UTF-8 CSV", description: "表格课表文件" }) +
        row(state, { name: "calendar", title: "ICS 日历", description: "从日历导出的课程安排" }) +
        row(state, { name: "folder", title: "WakeUp 导出", description: "从 WakeUp 导出的课表文件" }));
  }

  function field(label, value) {
    return '<div class="dp-field"><small>' + label + "</small><strong>" + value + "</strong></div>";
  }

  function editorView(state) {
    const editing = state.editing ? selectedCourse(state) : null;
    const color = editing ? colorFor(state, editing) : "blue";
    const swatches = Object.entries(colors).map(([key, label]) =>
      control(state, key === color ? icon("check") : "", editing ? "color:" + key : "",
        "dp-swatch dp-color-" + key, 'aria-label="' + label + '" aria-pressed="' + (key === color) + '"')).join("");
    const fields = group('<div class="dp-field-grid">' + field("课程名称", editing?.name || "高等数学") +
      field("上课地点", editing?.room || "主楼东 204") + field("任课教师", editing?.teacher || "未设置") + "</div>") +
      section("上课安排", group(row(state, { name: "calendar", title: "上课时间",
        description: (editing ? dayNames[dayFor(state, editing, state.courseWeek)] : "周三") + " · " + period(editing || baseCourses[0]) }) +
        row(state, { name: "grid", title: "上课周次", description: editing?.oddOnly ? "第 1–20 周 · 单周" : "第 1–20 周 · 每周" }))) +
      section("课程颜色", group('<div class="dp-swatches">' + swatches + "</div>"));
    if (editing) {
      return page(state, "add", fields, actionButton(state, "完成", "back"), "", "编辑课程");
    }
    return page(state, "add", fields,
      actionButton(state, "导入课程", "open:import", { secondary: true, icon: "download" }) +
      actionButton(state, "保存课程", ""));
  }

  function syncView(state) {
    return page(state, "sync", section("同步状态", group(
      row(state, { title: "仅支持手动导入", description: "当前未绑定教务账号", end: pill("L0", "dp-neutral-pill") }) +
      row(state, { title: "查看学校、登录或反馈入口", action: "layer:school" }))) +
      section("同步历史", group(row(state, { name: "history", title: "查看同步记录", action: "open:records" }))));
  }

  function syncLabComparison(state) {
    const { courseId, week, day: proposedDay } = syncLabProposal;
    const course = profiles[state.profile].courses.find(({ id }) => id === courseId);
    const localDay = dayFor(state, course, week);
    return { course, week, localDay, proposedDay, hasConflict: localDay !== proposedDay };
  }

  function changeView(state) {
    const { course, week, localDay, proposedDay, hasConflict } = syncLabComparison(state);
    const start = time(sectionTimes[course.slot][0]);
    const localStart = dayNames[localDay] + " " + start;
    const proposedStart = dayNames[proposedDay] + " " + start;
    const arrangement = (day) => "第 " + week + " 周 · " + dayNames[day] + " " + range(course) + " · " + course.room;
    const reviewChoices = hasConflict ? '<div class="dp-pad dp-review-actions">' +
      actionButton(state, "采用教务", "", { secondary: true }) +
      actionButton(state, "保留本地", "", { secondary: true }) + "</div>" : "";
    const labReview = section(hasConflict ? "待审阅 · 1 项" : "安排已一致", group(
      row(state, { name: "calendar", title: course.name,
        description: hasConflict ? localStart + " → " + proposedStart : localStart,
        end: hasConflict ? pill("时间冲突") : pill("时间已一致", "dp-success-pill") }) +
      reviewChoices +
      row(state, { title: "本地安排", description: arrangement(localDay) }) +
      row(state, { title: "教务提议", description: arrangement(proposedDay) }) +
      (hasConflict ? row(state, { title: "冲突字段", description: "上课日期" }) : "") +
      row(state, { title: "查看本地课程详情", action: "layer:detail" })));
    const english = profiles[state.profile].courses.find(({ id }) => id === "english");
    const otherChanges = english ? section("其他改动", group(row(state, { name: "pin", title: english.name,
      description: english.room + " → 主楼西 309", end: pill("更新", "dp-neutral-pill") }))) : "";
    return page(state, "change", labReview + otherChanges,
      hasConflict || otherChanges ? actionButton(state, "确认应用变更", "") : "");
  }

  function appearanceView(state) {
    const wallpaperClass = state.wallpaper === "none" ? "" : " dp-appearance-wall dp-wall-" + state.wallpaper;
    const wallpaperStyle = state.wallpaper === "none" ? "" : ' style="--dp-wall-cover:' + wallpaperUrl(state.wallpaper) + '"';
    const preview = '<div class="dp-appearance-preview' + wallpaperClass + '"' + wallpaperStyle +
      '><span>08:00</span><div class="dp-course dp-color-peach"><strong>示例课程</strong><small>图书馆</small></div></div>';
    const themeChoices = ["跟随系统", "浅色", "深色"].map((mode, index) => {
      const selected = index === (state.theme === "dark" ? 2 : 1);
      return control(state, mode, index ? "theme:" + (index === 2 ? "dark" : "light") : "",
        selected ? "dp-selected" : "", 'aria-pressed="' + selected + '"');
    }).join("");
    return page(state, "appearance", section("课表预览", preview) +
      section("主题与壁纸", group(row(state, { name: "sun", title: "主题模式" }) +
        '<div class="dp-segment dp-inset-segment">' + themeChoices + "</div>" +
        row(state, { name: "palette", title: "动态取色（Material You）", description: "根据壁纸生成主题色", end: toggle(true) }) +
        row(state, { name: "edit", title: "字体风格", description: "跟随系统", arrow: true }) +
        row(state, { name: "image", title: "自定义壁纸", description: state.wallpaper === "none" ? "默认背景" : "当前壁纸", arrow: true }))) +
      section("课表卡片", group(row(state, { name: "sliders", title: "背景与卡片细节", arrow: true }) +
        row(state, { name: "image", title: "显示课程图标", description: "在课程卡片上显示课程图标", end: toggle(false) }))) +
      section("网格线", group(row(state, { title: "线样式", description: "实线" }))));
  }

  function alarmView(state) {
    return page(state, "alarm", group(row(state, { name: "alarm", title: "开启课程闹钟", end: toggle(true), tint: "amber" }) +
      '<div class="dp-pad dp-alarm-preview"><div><strong>07:00</strong>' + pill("下一次闹钟", "dp-success-pill") +
      "</div><p>明日 · 线性代数</p></div>") +
      section("闹钟规则", group('<div class="dp-pad dp-alarm-rule"><p>唤醒课程</p>' + segment(["早课", "当天第一节"], 1) +
        "<p>唤醒方式</p>" + segment(["课前提醒", "固定时间"], 0) +
        '<div class="dp-alarm-lead"><div><small>提前时间</small><strong>60 分钟</strong></div><span>' + icon("minus") + icon("plus") +
        '</span></div><div class="dp-alarm-options">' + ["30 分钟", "45 分钟", "60 分钟", "90 分钟"].map((label, index) =>
          pill(label, index === 2 ? "" : "dp-neutral-pill")).join("") + "</div></div>" +
        row(state, { name: "moon", title: "暂时暂停", description: "跳过至明天的课程闹钟", end: pill("暂停"), tint: "blue" }))) +
      section("权限", group(row(state, { name: "shield", title: "闹钟权限已就绪", tint: "green", end: icon("down") })), pill("已就绪", "dp-success-pill")) +
      section("未来 7 天", group(row(state, { name: "alarm", title: "周四 · 07:00", description: "线性代数", end: pill("已安排", "dp-success-pill") }))));
  }

  function transferView(state) {
    return page(state, "transfer",
      section("接收课表", group(row(state, { name: "download", title: "接收分享包", tint: "green", action: "open:receive" }))) +
      section("发给同学", group(row(state, { title: "来源课表", value: profiles[state.profile].name, arrow: true }) +
        row(state, { title: "来源学期", value: profiles[state.profile].term, arrow: true }))) +
      section("分享内容", group(row(state, { name: "calendar", title: "完整课表",
        description: "包含课程、学期、教学日历与节次时间", tint: "blue", end: choice(true) }) +
        row(state, { name: "cap", title: "学校配置", description: "共享学校、教学日历与节次时间", tint: "blue", end: choice(false) }))) +
      section("隐私", group(row(state, { title: "包含学校名称", end: toggle(false) }) +
        row(state, { title: "隐藏教师", end: toggle(true) }) +
        row(state, { title: "隐藏地点（含调课地点）", end: toggle(true) }))) +
      section("文件保护", group(row(state, { name: "lock", title: "使用口令保护分享包", end: toggle(false) }))),
      actionButton(state, "发送分享包", "", { icon: "send" }));
  }

  function receiveView(state) {
    const stats = '<div class="dp-stats"><div><small>开学日期</small><strong>9 月 7 日</strong></div>' +
      '<div><small>周次 / 节次</small><strong>20 周 / 10 节</strong></div><div><small>课程</small><strong>8 门</strong></div></div>';
    return page(state, "receive", group('<div class="dp-pad dp-receive-summary">' +
      pill("完整性校验通过") + pill("完整课表", "dp-neutral-pill") + '<h3>项目课表</h3><p>2026 年秋季学期</p>' + stats + "</div>") +
      section("导入策略", group(row(state, { title: "新建独立课表", description: "推荐 · 将接收的课表单独存放", end: choice(true) }) +
        row(state, { title: "添加为现有课表的新学期", description: "保留接收数据的独立学期", end: choice(false) }) +
        row(state, { title: "合并选定课程", description: "添加选中的课程并跳过已有重复项", end: choice(false) }) +
        row(state, { title: "仅应用学校时间设置", description: "将节次时间和教学日规则应用到目标学期", end: choice(false) }) +
        row(state, { name: "info", title: "替换现有学期", description: "替换前需再次确认", end: choice(false) }) +
        '<div class="dp-pad">' + field("新课表名称", "项目课表") + "</div>")),
      actionButton(state, "取消", "back", { secondary: true }) + actionButton(state, "查看导入变更", ""));
  }

  function availabilityView(state) {
    const heatRows = Array.from({ length: 10 }, (_, index) => {
      const hour = index + 8;
      const cells = dayNames.map((weekday, day) => {
        const partial = (hour + day * 3) % 7 === 2;
        const uncertain = (hour * 2 + day) % 17 === 4;
        const label = uncertain ? "未知" : partial ? "3 人中 2 人有空" : "3 人均有空";
        return '<span class="dp-heat-tile' + (uncertain ? " dp-unknown" : partial ? " dp-partial" : "") +
          '" role="img" aria-label="' + weekday + " " + time(hour * 60) + "，" + label + '">' +
          (uncertain ? "—" : partial ? "2/3" : "3/3") + "</span>";
      }).join("");
      return '<small>' + String(hour).padStart(2, "0") + "</small>" + cells;
    }).join("");
    const heatHeader = dayNames.map((label, day) => {
      const active = day === currentDay;
      return '<span class="dp-heat-day' + (active ? " dp-current" : "") + '">' + label + "<b>" +
        dayAt(currentWeek, day).getUTCDate() + "</b></span>";
    }).join("");
    const legend = '<div class="dp-heat-legend"><span>全部有空</span><span>部分有空</span><span>暂无空闲</span><span>未知</span></div>';
    const workspace = group('<div class="dp-pad dp-workspace"><div><strong>离线比对</strong>' + pill("3 人参与", "dp-success-pill") +
      '</div><div>' + pill("我") + pill("同学 A", "dp-neutral-pill") + pill("同学 B", "dp-neutral-pill") +
      '</div><div class="dp-pair">' + actionButton(state, "接收快照", "", { icon: "download" }) +
      actionButton(state, "分享我的", "", { secondary: true, icon: "upload" }) + "</div></div>");
    return page(state, "availability", workspace +
      section("忙闲热力图", group('<div class="dp-pad dp-heat-options">' + segment(["白天 08–22", "全天 00–24"], 0) + legend +
      '</div><div class="dp-heat-grid" aria-label="时段和有空人数"><span></span>' + heatHeader + heatRows + "</div>")),
      "", pill(icon("people") + "小组", "dp-neutral-pill"));
  }

  function backupView(state) {
    return page(state, "backup", section("云端同步", group(
      row(state, { name: "cloud", title: "WebDAV 云同步", description: "未配置", end: '<span class="dp-connection-dot" aria-hidden="true"></span>' }))) +
      section("本地数据", group(row(state, { title: "导出本地备份", description: "将课表、学期和设置保存为备份文件", arrow: true }) +
        row(state, { title: "导入本地备份", description: "确认备份内容后再还原", arrow: true }))) +
      '<p class="dp-panel-note">' + icon("shield") + "备份文件由你保管，可以离线创建和恢复。</p>");
  }

  function settingsView(state) {
    const profile = profiles[state.profile];
    const current = control(state, '<span class="dp-sr">当前课表</span><span class="dp-settings-profile-icon">' + icon("list") +
      '</span><span class="dp-settings-profile-copy"><strong>' + profile.name + "</strong><small>" + profile.term +
      "</small></span>" + pill("管理"), "open:profiles", "dp-settings-profile",
      'aria-label="管理当前课表，' + profile.name + "，" + profile.term + '"');
    return page(state, "settings", current +
      section("课表与外观", group(
        row(state, { name: "calendar", title: "课表与作息", value: profile.term, tint: "blue", arrow: true }) +
        row(state, { name: "palette", title: "外观与显示", value: state.theme === "dark" ? "深色" : "浅色", action: "open:appearance", tint: "tertiary" }) +
        row(state, { name: "bell", title: "通知与提醒", action: "open:notify", tint: "amber" }))) +
      section("协作与智能工具", group(
        row(state, { name: "share", title: "课表共享与互传", action: "open:transfer", tint: "green" }) +
        row(state, { name: "people", title: "多人比对与排班", action: "open:availability", tint: "tertiary" }) +
        row(state, { name: "alarm", title: "智能课程闹钟", action: "open:alarm", tint: "amber" }))) +
      section("数据与应用", group(
        row(state, { name: "cloudSync", title: "同步与备份", value: "未绑定", action: "open:settings-data", tint: "green" }) +
        row(state, { name: "info", title: "关于与更新", value: "2.0.0.0", tint: "secondary", arrow: true }))));
  }

  function settingsDataView(state) {
    return page(state, "settings-data", section("云端", group(
      row(state, { name: "cloud", title: "WebDAV 云同步", description: "未配置", end: '<span class="dp-connection-dot" aria-hidden="true"></span>' }))) +
      section("本地", group(
        row(state, { title: "导出到本地", description: "将课表与设置导出为备份文件，方便换机或离线保存。", arrow: true }) +
        row(state, { title: "从本地文件恢复", description: "选择之前导出的备份文件进行恢复。", arrow: true }) +
        row(state, { title: "导出日历 (ICS)", description: "将当前学期导出为系统日历格式", arrow: true }))) +
      section("教务", group(
        row(state, { name: "refresh", title: "教务同步", description: "L0 · 人工导入", action: "open:sync" }) +
        row(state, { name: "person", title: "账号绑定", description: "未绑定教务账号" }))), "", "", "同步与备份");
  }

  function notificationView(state) {
    return page(state, "notify",
      section("提醒与静音", group(
        row(state, { name: "alarm", title: "智能课程闹钟", description: "根据第一节课安排闹钟", action: "open:alarm", tint: "amber" }) +
        row(state, { name: "bell", title: "课前提醒", description: "上课前 10 分钟", end: toggle(true) }) +
        row(state, { name: "list", title: "常驻课程状态", description: "在通知栏查看当前与下一节课", end: toggle(true) }) +
        row(state, { name: "moon", title: "上课自动静音", description: "下课后恢复原响铃模式", end: toggle(false) }))) +
      section("调度可靠性", group(row(state, { name: "shield", title: "通知权限", end: pill("已授权", "dp-success-pill") }) +
        row(state, { name: "settings", title: "后台运行", description: "检查电池优化与提醒权限", arrow: true }))));
  }

  function profilesView(state) {
    const cards = profiles.map((profile, index) => {
      const current = index === state.profile;
      const headline = '<span class="dp-profile-mark' + (current ? " dp-profile-active" : "") + '"></span><span><strong>' + profile.name + "</strong>" +
        (current ? pill("当前") : "") + "<small>" + profile.term + "</small></span>" + (current ? icon("check") : icon("chevron"));
      return group(control(state, headline, "profile:" + index, "dp-profile-choice", 'aria-pressed="' + current + '"') +
        '<div class="dp-profile-semester"><p>在读学期</p><strong>' + profile.term + "</strong><small>9 月 7 日开学 · " +
        profile.courses.length + " 门课程</small></div>");
    }).join("");
    return page(state, "profiles", '<p class="dp-profile-note">点按课表卡片切换</p>' + cards,
      actionButton(state, "导入课程", "open:import", { secondary: true, icon: "download" }));
  }

  function recordsView(state) {
    const profile = profiles[state.profile];
    const { hasConflict } = syncLabComparison(state);
    const earlierSyncs = profile === profiles[0] ?
      row(state, { name: "check", title: "10 月 21 日 · 07:50", description: "已写入 2 项", tint: "green", end: pill("已完成", "dp-success-pill") }) +
      row(state, { name: "check", title: "10 月 14 日 · 07:51", description: "当前课表已是最新", tint: "green", end: pill("无变化", "dp-neutral-pill") }) : "";
    const importRecord = profile === profiles[0] ? section("导入记录", group(
      row(state, { name: "file", title: "9 月 7 日 · 教务系统导入", description: "首次导入校园课表", end: pill("新增 12 门", "dp-neutral-pill") }))) : "";
    return page(state, "records", section(profile.name + " · " + profile.term, group(
      row(state, { name: "clock", title: "10 月 28 日 · 07:50", description: hasConflict ? "1 项变更等待审阅" : "实验课时间已一致",
        tint: "blue", action: "open:change" }) + earlierSyncs)) + importRecord);
  }

  const sheetViews = {
    detail: detailView,
    adjust: adjustView,
    "adjust-history": adjustmentHistory,
    school: schoolView,
    files: filesView,
    generic: genericView,
  };

  const pageViews = {
    week: weekView,
    today: todayView,
    alarm: alarmView,
    import: (state) => page(state, "import", importBody(state)),
    sync: syncView,
    appearance: appearanceView,
    transfer: transferView,
    availability: availabilityView,
    backup: backupView,
    settings: settingsView,
    "settings-data": settingsDataView,
    add: editorView,
    change: changeView,
    notify: notificationView,
    receive: receiveView,
    profiles: profilesView,
    records: recordsView,
  };

  function phoneSurface(state) {
    const scheduleView = state.view === "week" || state.view === "today";
    const showWallpaper = scheduleView && state.wallpaper !== "none";
    const layer = state.layer;
    const background = showWallpaper ? '<div class="dp-wallpaper" aria-hidden="true"></div>' : "";
    const appearance = showWallpaper ? " dp-painted dp-wall-" + state.wallpaper : "";
    const wallStyle = showWallpaper ? ' style="--dp-wall-cover:' + wallpaperUrl(state.wallpaper) + '"' : "";
    const status = '<div class="dp-status" aria-hidden="true"><span>' + time(state.minutes) + icon("mirror") +
      "</span><span>" + icon("wifi") + icon("signal") + icon("battery") + "</span></div>";
    const sheetTitle = viewTitles[layer] || "调整记录";
    const sheet = layer ? '<div class="dp-scrim" data-dp-backdrop aria-hidden="true"></div><div class="dp-sheet dp-sheet-' + layer +
      '" role="' + (state.interactive ? "dialog" : "group") + '" aria-label="' + sheetTitle + '">' +
      '<div class="dp-grab" aria-hidden="true"></div><div class="dp-sheet-scroll dp-scroll"' +
      scrollRegion(state, sheetTitle + "内容", true) + '>' +
      sheetViews[layer](state) + "</div></div>" : "";
    return '<div class="dp-device"><i class="dp-side-keys" aria-hidden="true"></i><div class="dp-screen' + appearance + '"' + wallStyle + ">" +
      background + status + '<div class="dp-camera" aria-hidden="true"></div>' +
      '<div class="dp-view"' + (layer ? " inert" : "") + ">" + pageViews[state.view](state) + "</div>" +
      sheet + '<div class="dp-gesture' + (layer ? " dp-sheet-gesture" : "") + '" aria-hidden="true"></div></div></div>';
  }

  /**
   * 将演示挂载到由调用方定宽的空容器。
   *
   * 各实例单独保存周次、课表、颜色和单次调课状态，刷新网页即还原。
   * 在拥有容器的浏览器页面主线程调用。分钟数取当天经过的分钟（0–1439）。
   *
   * @param {HTMLElement} host 供此实例独占的空容器。
   * @param {object} options 初始视图、主题、壁纸、时间和交互开关。
   * @returns {{update: function(object):void, destroy: function():void}} 更新选项或卸载实例。
   */
  function mount(host, options = {}) {
    const root = document.createElement("div");
    root.className = "dawn-phone";
    const frame = document.createElement("div");
    const live = document.createElement("span");
    live.className = "dp-sr";
    live.setAttribute("role", "status");
    root.append(frame, live);
    host.append(root);

    const schedules = profiles.map(() => ({ labMoved: false, colors: new Map() }));
    const state = {
      view: "week",
      layer: "",
      theme: "light",
      wallpaper: "none",
      minutes: 470,
      interactive: false,
      week: currentWeek,
      weekMenu: false,
      profile: 0,
      schedule: schedules[0],
      course: "lab",
      courseWeek: currentWeek,
      tomorrow: false,
      editing: false,
    };
    const history = [];
    const motionPreference = window.matchMedia?.("(prefers-reduced-motion: reduce)");
    const runningMotion = new Set();
    let layerReturn = "";
    let changeNotice = "";
    let destroyed = false;

    function cancelMotion() {
      runningMotion.forEach((animation) => animation.cancel());
      runningMotion.clear();
      frame.querySelectorAll(".dp-motion-exit").forEach((element) => element.remove());
    }

    function acceptsMotion() {
      return state.interactive && motionPreference && !motionPreference.matches && typeof frame.animate === "function";
    }

    function animate(element, frames, duration, options = {}) {
      if (!element) return;
      const animation = element.animate(frames, {
        duration, easing: "cubic-bezier(.05, .7, .1, 1)", fill: "backwards", ...options,
      });
      runningMotion.add(animation);
      animation.onfinish = () => {
        runningMotion.delete(animation);
        if (element.classList.contains("dp-motion-exit")) element.remove();
      };
    }

    function snapshotMotion(action) {
      if (!acceptsMotion()) return null;
      const lab = action === "move" || action === "undo" ?
        frame.querySelector('.dp-view [data-dp-action="course:lab"]')?.getBoundingClientRect() : null;
      return {
        view: state.view,
        week: state.week,
        layer: state.layer,
        lab,
        exit: action === "close-sheet" ? Array.from(frame.querySelectorAll(".dp-screen > :is(.dp-scrim, .dp-sheet)")) : [],
      };
    }

    function animateAction(action, previous) {
      if (!previous || !acceptsMotion()) return;
      const screen = frame.querySelector(".dp-screen");
      if (!screen) return;
      if (state.layer) {
        const sheet = screen.querySelector(".dp-sheet");
        if (!previous.layer) {
          animate(screen.querySelector(".dp-scrim"), [{ opacity: 0 }, { opacity: 1 }], 190);
          animate(sheet, [{ transform: "translateY(min(6cqw, 11%))", opacity: .82 },
            { transform: "none", opacity: 1 }], 235);
        } else if (previous.layer !== state.layer) {
          animate(sheet.querySelector(".dp-sheet-scroll"), [{ transform: "translateX(1.5cqw)", opacity: .82 },
            { transform: "none", opacity: 1 }], 145);
        }
        return;
      }

      // 退出过程的旧抽屉只负责绘制，新页面立即接收输入和焦点。
      for (const element of previous.exit) {
        element.classList.add("dp-motion-exit");
        element.inert = true;
        element.setAttribute("aria-hidden", "true");
        screen.append(element);
        const leavingSheet = element.classList.contains("dp-sheet");
        animate(element, [{ opacity: 1, transform: "none" },
          { opacity: 0, transform: leavingSheet ? "translateY(min(5cqw, 9%))" : "none" }], 140,
          { easing: "cubic-bezier(.3, 0, .8, .15)", fill: "both" });
      }

      if (action === "move" || action === "undo") {
        const course = screen.querySelector('[data-dp-action="course:lab"]');
        if (!course) return;
        const delta = previous.lab ? previous.lab.left - course.getBoundingClientRect().left : 0;
        const distance = Math.sign(delta) * Math.min(Math.abs(delta), screen.clientWidth * .075);
        animate(course, [{ transform: "translateX(" + distance + "px)" }, { transform: "none" }], 190);
        animate(course.parentElement.querySelector(".dp-course-highlight"), [{ opacity: .93 }, { opacity: .55, offset: .4 }, { opacity: 0 }], 420);
      } else if (state.view === "today" && previous.view !== "today") {
        const cards = Array.from(screen.querySelectorAll(".dp-today-card")).slice(0, 4);
        for (const [index, card] of cards.entries()) {
          animate(card, [{ transform: "translateY(1.5cqw)", opacity: .72 }, { transform: "none", opacity: 1 }],
            170, { delay: index * 12 });
        }
      } else if (state.view === "week" && (state.week !== previous.week || previous.view === "today")) {
        const shift = state.week < previous.week ? "-2.0cqw" : "2.0cqw";
        animate(screen.querySelector(".dp-week-grid"), [{ transform: "translateX(" + shift + ")", opacity: .79 },
          { transform: "none", opacity: 1 }], 170);
      }
    }

    function focusTarget(target) {
      if (!target) return;
      const next = target === "heading" ?
        frame.querySelector(".dp-sheet [data-dp-focus], .dp-view:not([inert]) [data-dp-focus]") :
        Array.from(frame.querySelectorAll("button[data-dp-action]")).find((button) =>
          button.dataset.dpAction === target && !button.closest("[inert]"));
      if (!next) return;
      next.focus({ preventScroll: true });
      if (next.closest(".dp-menu")) {
        next.parentElement.scrollTop = Math.max(0, next.offsetTop - next.parentElement.clientHeight / 2 + next.offsetHeight / 2);
        return;
      }
      // 焦点返回时只移动演示机内的滚动区域，避免带动宣传页滚动。
      const viewport = next.closest(".dp-scroll");
      if (!viewport) return;
      const bounds = next.getBoundingClientRect();
      const visible = viewport.getBoundingClientRect();
      if (bounds.top < visible.top || bounds.bottom > visible.bottom) viewport.scrollTop += bounds.top - visible.top;
    }

    function render(focus = "", keepPageScroll = false, keepSheetScroll = false) {
      cancelMotion();
      const pageScroll = keepPageScroll ? frame.querySelector(".dp-view .dp-scroll")?.scrollTop : 0;
      const sheetScroll = keepSheetScroll ? frame.querySelector(".dp-sheet-scroll")?.scrollTop : 0;
      root.dataset.dpTheme = state.theme;
      frame.innerHTML = state.view === "widget" ? widgetView(state) : phoneSurface(state);
      if (pageScroll && state.view !== "widget") frame.querySelector(".dp-view .dp-scroll").scrollTop = pageScroll;
      if (sheetScroll && state.layer) frame.querySelector(".dp-sheet-scroll").scrollTop = sheetScroll;
      focusTarget(focus);
      if (changeNotice) {
        live.textContent = changeNotice;
        changeNotice = "";
      }
    }

    // 仅静态时间预览随指定时刻调整视口，图鉴切屏和可操作课表沿用各自的滚动行为。
    let scrollRevealFrame = 0;
    function revealPreviewTime() {
      if (state.interactive || state.view !== "week" || state.layer) return;
      if (scrollRevealFrame) return;
      scrollRevealFrame = window.requestAnimationFrame(() => {
        scrollRevealFrame = 0;
        if (destroyed) return;
        const marker = frame.querySelector(".dp-time-marker span");
        if (!marker) return;
        const viewport = marker.closest(".dp-week-scroll");
        if (!viewport || !viewport.clientHeight) return;
        // 标记层从滚动内容顶部开始，布局坐标不受宣传页手机倾斜效果影响。
        const top = marker.offsetTop;
        const bottom = top + marker.offsetHeight;
        if (top < viewport.scrollTop) viewport.scrollTop = top;
        else if (bottom > viewport.scrollTop + viewport.clientHeight) viewport.scrollTop = bottom - viewport.clientHeight;
      });
    }

    /**
     * P0 增量更新快路径：仅当 theme / wallpaper / minutes 变化且当前视图结构未变时，
     * 直接原地更新 CSS 变量、类与状态栏文本，绝不销毁重建 frame.innerHTML。
     */
    function applyIncrementalAppearance() {
      root.dataset.dpTheme = state.theme;
      if (state.view === "widget") return false;
      const screen = frame.querySelector(".dp-screen");
      if (!screen) return false;

      // 1. 状态栏时间文本原地替换
      const statusTimeSpan = screen.querySelector(".dp-status > span:first-child");
      if (statusTimeSpan && statusTimeSpan.firstChild && statusTimeSpan.firstChild.nodeType === Node.TEXT_NODE) {
        statusTimeSpan.firstChild.nodeValue = time(state.minutes);
      }

      // 2. 壁纸层增量切换
      const scheduleView = state.view === "week" || state.view === "today";
      const showWallpaper = scheduleView && state.wallpaper !== "none";
      for (const name of wallpapers) {
        screen.classList.remove(wallClassPrefix + name);
      }
      if (showWallpaper) {
        screen.classList.add("dp-painted", wallClassPrefix + state.wallpaper);
        screen.style.setProperty("--dp-wall-cover", wallpaperUrl(state.wallpaper));
        if (!screen.querySelector(".dp-wallpaper")) {
          const wallEl = document.createElement("div");
          wallEl.className = "dp-wallpaper";
          wallEl.setAttribute("aria-hidden", "true");
          screen.prepend(wallEl);
        }
      } else {
        screen.classList.remove("dp-painted");
        screen.style.removeProperty("--dp-wall-cover");
        screen.querySelector(".dp-wallpaper")?.remove();
      }

      // 3. 周课表当前时间线原地移动（今日视图包含进度条与分组，交回整渲染）
      if (state.view === "week") {
        const grid = screen.querySelector(".dp-week-grid");
        if (grid) {
          const metrics = weekTimeMarkerMetrics(state);
          const existing = grid.querySelector(".dp-time-marker");
          if (metrics) {
            if (existing) {
              existing.style.setProperty("--dp-time-offset", metrics.offset);
              const badge = existing.querySelector("span");
              if (badge) badge.textContent = metrics.label;
            } else {
              const markerEl = document.createElement("div");
              markerEl.className = "dp-time-marker";
              markerEl.style.setProperty("--dp-time-offset", metrics.offset);
              markerEl.setAttribute("aria-hidden", "true");
              const badge = document.createElement("span");
              badge.textContent = metrics.label;
              markerEl.append(badge);
              grid.append(markerEl);
            }
          } else {
            existing?.remove();
          }
        }
      }
        if (state.view === "appearance") {
          const previewCard = screen.querySelector(".dp-appearance-preview");
          if (previewCard) {
            for (const name of wallpapers) previewCard.classList.remove(wallClassPrefix + name);
            if (state.wallpaper !== "none") {
              previewCard.classList.add("dp-appearance-wall", wallClassPrefix + state.wallpaper);
              previewCard.style.setProperty("--dp-wall-cover", wallpaperUrl(state.wallpaper));
            } else {
              previewCard.classList.remove("dp-appearance-wall");
              previewCard.style.removeProperty("--dp-wall-cover");
            }
          }
        }
        return true;
    }

    function selectView(view) {
      state.layer = Object.hasOwn(sheetViews, view) ? view : "";
      state.view = state.layer ?
        (["school", "generic", "files"].includes(view) ? "import" : "week") : view;
      state.weekMenu = false;
      state.editing = false;
      if (state.layer === "detail" || state.layer === "adjust") {
        state.week = state.courseWeek = currentWeek;
        state.course = "lab";
      }
      layerReturn = "";
      history.length = 0;
    }

    function syncOptions(patch) {
      if (Object.hasOwn(viewTitles, patch.view)) selectView(patch.view);
      if (patch.theme === "light" || patch.theme === "dark") state.theme = patch.theme;
      if (wallpapers.includes(patch.wallpaper)) state.wallpaper = patch.wallpaper;
      if (Number.isFinite(patch.minutes)) state.minutes = Math.max(0, Math.min(1439, Math.floor(patch.minutes)));
      if (typeof patch.interactive === "boolean") {
        state.interactive = patch.interactive;
        if (!state.interactive) state.weekMenu = false;
      }
    }

    function navigate(view, trigger, editing = false) {
      history.push({
        view: state.view, layer: state.layer, layerReturn, trigger, editing: state.editing,
      });
      state.view = view;
      state.layer = "";
      state.weekMenu = false;
      state.editing = editing;
      return view === "today" ? "weekly" : view === "week" ? "weeks" : "heading";
    }

    function goBack() {
      const destination = history.pop();
      if (!destination) {
        state.view = "week";
        return "weeks";
      }
      state.view = destination.view;
      state.layer = destination.layer;
      state.editing = destination.editing;
      layerReturn = destination.layerReturn;
      return destination.trigger;
    }

    function closeSheet() {
      state.layer = "";
      const target = layerReturn || (state.view === "import" ? "heading" : "weeks");
      layerReturn = "";
      return target;
    }

    function beginLayer(view, trigger) {
      if (!state.layer) layerReturn = trigger;
      state.layer = view;
      state.weekMenu = false;
      return "heading";
    }

    function setLabMove(moved) {
      state.schedule.labMoved = moved;
      state.layer = "";
      state.week = currentWeek;
      if (state.view !== "week" && (moved || state.view !== "today")) {
        // 今日列表已经移除周四课次，回到周表才能定位新的课程位置。
        state.view = "week";
        history.length = 0;
      }
      layerReturn = "";
      changeNotice = moved ? "已调至本周四 14:00。其他周次不变。" : "已撤销调课，恢复本周三 14:00。";
      return "course:lab";
    }

    function onClick(event) {
      if (!state.interactive) return;
      const button = event.target.closest("button[data-dp-action]");
      if (!button) {
        if (event.target.matches("[data-dp-backdrop]")) dismissSheet();
        else if (state.weekMenu && !event.target.closest(".dp-menu")) {
          state.weekMenu = false;
          render();
        }
        return;
      }

      const action = button.dataset.dpAction;
      const [name, value] = action.split(":");
      const previousView = state.view;
      const previousLayer = state.layer;
      const previous = snapshotMotion(name);
      let nextFocus;

      switch (name) {
        case "open":
          nextFocus = navigate(value, action);
          break;
        case "back":
          nextFocus = goBack();
          break;
        case "weeks":
          state.weekMenu = !state.weekMenu;
          nextFocus = state.weekMenu ? "week:" + displayedWeek(state) : action;
          break;
        case "week":
          state.week = Number(value);
          state.weekMenu = false;
          if (state.view === "today") {
            state.view = "week";
            history.length = 0;
          }
          changeNotice = "第 " + state.week + " 周";
          nextFocus = "weeks";
          break;
        case "today":
          nextFocus = navigate("today", action);
          break;
        case "weekly":
          nextFocus = history.at(-1)?.view === "week" ? goBack() : navigate("week", action);
          break;
        case "course":
          state.course = value;
          state.courseWeek = displayedWeek(state);
          nextFocus = beginLayer("detail", action);
          break;
        case "layer":
          if (state.view === "change" && value === "detail") {
            state.course = syncLabProposal.courseId;
            state.courseWeek = syncLabProposal.week;
          }
          nextFocus = beginLayer(value, action);
          break;
        case "close-sheet":
          nextFocus = closeSheet();
          break;
        case "move":
          nextFocus = setLabMove(true);
          break;
        case "undo":
          nextFocus = setLabMove(false);
          break;
        case "edit-course":
          nextFocus = navigate("add", action, true);
          break;
        case "color":
          state.schedule.colors.set(state.course, value);
          changeNotice = "课程颜色已改为" + colors[value];
          nextFocus = action;
          break;
        case "profile":
          state.profile = Number(value);
          state.schedule = schedules[state.profile];
          state.week = currentWeek;
          state.view = "week";
          history.length = 0;
          changeNotice = "已切换至" + profiles[state.profile].name;
          nextFocus = "weeks";
          break;
        case "theme":
          state.theme = value;
          nextFocus = action;
          break;
        case "widget-day":
          state.tomorrow = !state.tomorrow;
          changeNotice = state.tomorrow ? "明日课程" : "今日课程";
          nextFocus = action;
          break;
        default:
          return;
      }
      render(nextFocus, state.view === previousView, state.layer === previousLayer);
      animateAction(name, previous);
    }

    function dismissSheet() {
      const previous = snapshotMotion("close-sheet");
      render(closeSheet(), true);
      animateAction("close-sheet", previous);
    }

    function onKeyDown(event) {
      if (!state.interactive) return;
      const menu = event.target.closest(".dp-menu");
      if (menu && ["ArrowUp", "ArrowDown", "Home", "End"].includes(event.key)) {
        const weeks = Array.from(menu.querySelectorAll("button"));
        const index = weeks.indexOf(event.target);
        const next = event.key === "Home" ? 0 : event.key === "End" ? weeks.length - 1 :
          Math.max(0, Math.min(weeks.length - 1, index + (event.key === "ArrowDown" ? 1 : -1)));
        focusTarget(weeks[next].dataset.dpAction);
        event.preventDefault();
        return;
      }
      if (event.key !== "Escape") return;
      if (state.layer) dismissSheet();
      else if (state.weekMenu) {
        state.weekMenu = false;
        render("weeks");
      } else {
        return;
      }
      event.stopPropagation();
      event.preventDefault();
    }

    root.addEventListener("click", onClick);
    root.addEventListener("keydown", onKeyDown);
    motionPreference?.addEventListener?.("change", cancelMotion);
    syncOptions(options);
    render();
    revealPreviewTime();
    return {
      /** 合并已有选项；仅变更外观/时间时走增量更新快路径，绝不重建 DOM。 */
      update(patch = {}) {
        if (destroyed) return;
        const focus = frame.contains(document.activeElement) ? document.activeElement.dataset.dpAction : "";
        const prevView = state.view;
        const prevLayer = state.layer;
        const prevInteractive = state.interactive;
        const prevMinutes = state.minutes;
        const viewChanged = Object.hasOwn(viewTitles, patch.view);
        syncOptions(patch);
        const structureUnchanged =
          !viewChanged &&
          state.view === prevView &&
          state.layer === prevLayer &&
          state.interactive === prevInteractive;
        if (structureUnchanged && state.view !== "today" && state.view !== "widget" && applyIncrementalAppearance()) {
          if (prevMinutes !== state.minutes) revealPreviewTime();
          return;
        }
        const preserveScroll = !viewChanged;
        render(focus, preserveScroll, preserveScroll);
        if (preserveScroll && prevMinutes !== state.minutes) revealPreviewTime();
      },
      /** 外部互动舞台同步调课状态（如第一章物理拖拽实验）。 */
      setLabMoved(moved) {
        if (destroyed) return;
        const previous = snapshotMotion(moved ? "move" : "undo");
        const nextFocus = setLabMove(Boolean(moved));
        render(nextFocus, true, false);
        animateAction(moved ? "move" : "undo", previous);
      },
      /** 返回当前实例只读状态快照。 */
      getState() {
        return {
          view: state.view,
          layer: state.layer,
          theme: state.theme,
          wallpaper: state.wallpaper,
          minutes: state.minutes,
          week: state.week,
          labMoved: state.schedule.labMoved,
        };
      },
      /** 卸载这一实例并释放事件；重复调用安全。 */
      destroy() {
        if (destroyed) return;
        destroyed = true;
        if (scrollRevealFrame) {
          window.cancelAnimationFrame(scrollRevealFrame);
          scrollRevealFrame = 0;
        }
        root.removeEventListener("click", onClick);
        root.removeEventListener("keydown", onKeyDown);
        motionPreference?.removeEventListener?.("change", cancelMotion);
        cancelMotion();
        root.remove();
      },
    };
  }

  return { mount };
}

export const DawnPhone = buildDawnPhone();
export const mountDawnPhone = DawnPhone.mount;
if (typeof window !== "undefined") {
  window.DawnPhone = DawnPhone;
}
