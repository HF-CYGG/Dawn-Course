import gsap from 'gsap';
import { Flip } from 'gsap/Flip';
import { IMPORT_METHODS, SAMPLE_SCHOOLS } from '../data/campus';
import { mountOdometer, swapTextWithBlur, wireSegmentedThumb } from '../effects/microInteractions';
import { soundEngine } from '../effects/soundEngine';

gsap.registerPlugin(Flip);

/** 支持的 4 套右侧真实布局几何形态 */
type LayoutMode = 'grid' | 'stream' | 'inspector' | 'diff';
/** 导入方式标识（与 campus.ts 中 IMPORT_METHODS 对齐） */
type ImportModeId = 'directory' | 'file' | 'wakeup' | 'qiangzhi' | 'generic' | 'review';
/** 同步审阅行状态 */
type ReviewState = 'conflict' | 'added' | 'updated' | 'same';

/** 右侧持久化课块数据结构 */
interface CourseCardData {
  /** 课程名称 */
  name: string;
  /** 节次文案 */
  slot: string;
  /** 教室或副说明 */
  room: string;
  /** 网格列坐标（1–5 周一至周五） */
  col: number;
  /** 网格行坐标（1–2 上午 / 下午） */
  row: number;
  /** 浅色课块主题色 */
  tone: 'blue' | 'peach' | 'green' | 'lilac' | 'yellow' | 'teal';
  /** 原始字段标记或 DOM 节点坐标（stream / inspector 显示） */
  raw?: string;
  /** 右上角辅助徽标（周次 / 置信度 / API 标记） */
  meta?: string;
  /** 审阅态类别（diff 显示） */
  reviewState?: ReviewState;
  /** 审阅冲突唯一键 */
  conflictKey?: string;
  /** 本地版本摘要 */
  localText?: string;
  /** 教务版本摘要 */
  remoteText?: string;
  /** 非冲突行变更说明 */
  diffNote?: string;
}

/** 高校教务标签映射 */
const SCHOOL_TAGS: Record<string, string> = {
  '泰山科技学院': '强智教务',
  '齐齐哈尔工程学院': '新正方',
  '中国地质大学（武汉）': '新正方',
  '中国石油大学（北京）': '树维',
  '闽南科技学院': '青果',
  '南昌航空大学科技学院': '强智教务',
  '宿州学院': '新正方',
  '重庆城市科技学院': '强智教务'
};

/** 布局形态对应的中文 pill 文案 */
const LAYOUT_LABELS: Record<LayoutMode, string> = {
  grid: '周课表网格',
  stream: '字段映射流',
  inspector: 'DOM 探测视图',
  diff: '差异审阅视图'
};

/** 导入方式到布局几何形态的映射 */
const MODE_LAYOUT: Record<ImportModeId, LayoutMode> = {
  directory: 'grid',
  qiangzhi: 'grid',
  file: 'stream',
  wakeup: 'stream',
  generic: 'inspector',
  review: 'diff'
};

/** 顶部来源摘要标签 */
const SOURCE_STRIPS: Record<ImportModeId, readonly string[]> = {
  directory: ['内置高校目录', '学期 2026 秋', '节次坐标对齐'],
  file: ['离线本地解析', 'UTF-8 自动检测', '预览后写入'],
  wakeup: ['WakeUp 分享口令', '单双周映射', '作息时间核对'],
  qiangzhi: ['API JSON 响应', '免网页抓取', '凭据仅存本地'],
  generic: ['DOM 结构探测', '兼容主流教务', '离线预解析'],
  review: ['本地调课版本', '教务最新变更', '逐项自主决策']
};

/** 5 所默认学校各自差异化的坐标课表，点击学校即可触发右侧真实 Flip 换位 */
const SCHOOL_COURSES: Record<string, readonly CourseCardData[]> = {
  '泰山科技学院': [
    { name: '高等数学', slot: '1–2 节', room: '主楼东 204', col: 1, row: 1, tone: 'blue' },
    { name: '工程力学', slot: '3–4 节', room: '实训楼 102', col: 2, row: 1, tone: 'peach' },
    { name: '大学物理实验', slot: '5–6 节', room: '理科楼 301', col: 3, row: 2, tone: 'green' },
    { name: '程序设计', slot: '1–2 节', room: '信息楼 405', col: 4, row: 1, tone: 'lilac' },
    { name: '大学英语', slot: '3–4 节', room: '主楼西 305', col: 5, row: 1, tone: 'yellow' },
    { name: '设计导论', slot: '5–6 节', room: '创意楼 202', col: 5, row: 2, tone: 'teal' }
  ],
  '齐齐哈尔工程学院': [
    { name: '机械制图', slot: '1–2 节', room: '工程楼 108', col: 1, row: 1, tone: 'blue' },
    { name: '高等数学', slot: '5–6 节', room: '一教 302', col: 1, row: 2, tone: 'peach' },
    { name: '电工电子', slot: '3–4 节', room: '实验中心 204', col: 3, row: 1, tone: 'green' },
    { name: 'Python 基础', slot: '5–6 节', room: '信息楼 501', col: 2, row: 2, tone: 'lilac' },
    { name: '大学英语', slot: '1–2 节', room: '二教 205', col: 4, row: 1, tone: 'yellow' },
    { name: '创新实践', slot: '7–8 节', room: '创客工坊', col: 5, row: 2, tone: 'teal' }
  ],
  '中国地质大学（武汉）': [
    { name: '普通地质学', slot: '1–2 节', room: '教一楼 201', col: 2, row: 1, tone: 'blue' },
    { name: '线性代数', slot: '3–4 节', room: '教二楼 105', col: 1, row: 1, tone: 'lilac' },
    { name: 'GIS 原理', slot: '5–6 节', room: '地信楼 404', col: 3, row: 2, tone: 'teal' },
    { name: '大学物理', slot: '1–2 节', room: '教三楼 302', col: 4, row: 1, tone: 'peach' },
    { name: '野外实习导论', slot: '5–6 节', room: '主楼 110', col: 4, row: 2, tone: 'green' },
    { name: '学术写作', slot: '3–4 节', room: '东区教 208', col: 5, row: 1, tone: 'yellow' }
  ],
  '中国石油大学（北京）': [
    { name: '流体力学', slot: '1–2 节', room: '三教 206', col: 1, row: 1, tone: 'blue' },
    { name: '化工热力学', slot: '3–4 节', room: '四教 103', col: 3, row: 1, tone: 'peach' },
    { name: '数值计算', slot: '5–6 节', room: '主楼 B301', col: 2, row: 2, tone: 'lilac' },
    { name: '工程伦理', slot: '1–2 节', room: '一教 108', col: 5, row: 1, tone: 'yellow' },
    { name: '储层物理', slot: '5–6 节', room: '地质楼 204', col: 4, row: 2, tone: 'green' },
    { name: '大学体育', slot: '7–8 节', room: '西操场', col: 5, row: 2, tone: 'teal' }
  ],
  '闽南科技学院': [
    { name: '数据结构', slot: '1–2 节', room: '菲华楼 305', col: 2, row: 1, tone: 'lilac' },
    { name: '离散数学', slot: '3–4 节', room: '康美楼 201', col: 1, row: 1, tone: 'blue' },
    { name: '计算机组成', slot: '5–6 节', room: '明德楼 402', col: 3, row: 2, tone: 'peach' },
    { name: '操作系统', slot: '1–2 节', room: '菲华楼 410', col: 4, row: 1, tone: 'teal' },
    { name: '大学英语', slot: '5–6 节', room: '康美楼 108', col: 5, row: 2, tone: 'yellow' },
    { name: '开源软件实践', slot: '3–4 节', room: '实训楼 302', col: 5, row: 1, tone: 'green' }
  ]
};

/** 文件导入格式定义（左侧 2×2 卡片） */
interface FileFormatSpec {
  id: 'ics' | 'xlsx' | 'csv' | 'html';
  ext: string;
  label: string;
  sampleName: string;
  sampleSize: string;
  courses: readonly CourseCardData[];
}

const FILE_FORMATS: readonly FileFormatSpec[] = [
  {
    id: 'ics',
    ext: '.ics',
    label: '日历标准格式',
    sampleName: '2026-fall-schedule.ics',
    sampleSize: '14.2 KB · 6 个 VEVENT',
    courses: [
      { name: '高等数学', slot: '1–2 节', room: '主楼东 204', col: 1, row: 1, tone: 'blue', raw: 'DTSTART:080000', meta: '1–16 周' },
      { name: '工程力学', slot: '3–4 节', room: '实训楼 102', col: 2, row: 1, tone: 'peach', raw: 'SUMMARY:工程力学', meta: '1–16 周' },
      { name: '大学物理实验', slot: '5–6 节', room: '理科楼 301', col: 3, row: 2, tone: 'green', raw: 'LOCATION:理科楼301', meta: '双周' },
      { name: '程序设计', slot: '1–2 节', room: '信息楼 405', col: 4, row: 1, tone: 'lilac', raw: 'RRULE:FREQ=WEEKLY', meta: '1–16 周' },
      { name: '大学英语', slot: '3–4 节', room: '主楼西 305', col: 5, row: 1, tone: 'yellow', raw: 'DTEND:114000', meta: '1–12 周' },
      { name: '设计导论', slot: '5–6 节', room: '创意楼 202', col: 5, row: 2, tone: 'teal', raw: 'TZID:Asia/Shanghai', meta: '单周' }
    ]
  },
  {
    id: 'xlsx',
    ext: '.xlsx',
    label: 'Excel 课程表',
    sampleName: '本科课表导出_2026秋.xlsx',
    sampleSize: '28.6 KB · Sheet1',
    courses: [
      { name: '线性代数', slot: '1–2 节', room: '理科楼 205', col: 1, row: 1, tone: 'blue', raw: 'Row 2 · Col B', meta: '1–16 周' },
      { name: '现代文学', slot: '5–6 节', room: '文科楼 302', col: 2, row: 2, tone: 'lilac', raw: 'Row 4 · Col C', meta: '1–14 周' },
      { name: '大学物理', slot: '3–4 节', room: '主楼东 105', col: 3, row: 1, tone: 'peach', raw: 'Row 3 · Col D', meta: '1–16 周' },
      { name: '选修 · 摄影', slot: '1–2 节', room: '艺术楼 104', col: 4, row: 1, tone: 'green', raw: 'Row 2 · Col E', meta: '单周' },
      { name: '大学体育', slot: '7–8 节', room: '田径场', col: 5, row: 2, tone: 'yellow', raw: 'Row 5 · Col F', meta: '1–16 周' },
      { name: '电路基础', slot: '3–4 节', room: '实训楼 201', col: 4, row: 2, tone: 'teal', raw: 'Row 3 · Col E', meta: '双周' }
    ]
  },
  {
    id: 'csv',
    ext: '.csv',
    label: 'UTF-8 逗号分隔',
    sampleName: 'courses_export_utf8.csv',
    sampleSize: '4.1 KB · 7 列字段',
    courses: [
      { name: '高等数学', slot: '1–2 节', room: '主楼东 204', col: 1, row: 1, tone: 'blue', raw: 'CSV#01,Mon,1-2', meta: '1–16 周' },
      { name: '信号与系统', slot: '3–4 节', room: '电信楼 303', col: 2, row: 1, tone: 'teal', raw: 'CSV#02,Tue,3-4', meta: '1–16 周' },
      { name: '数字逻辑', slot: '5–6 节', room: '信息楼 208', col: 3, row: 2, tone: 'lilac', raw: 'CSV#03,Wed,5-6', meta: '双周' },
      { name: '大学英语', slot: '1–2 节', room: '主楼西 305', col: 4, row: 1, tone: 'yellow', raw: 'CSV#04,Thu,1-2', meta: '1–16 周' },
      { name: '概率统计', slot: '3–4 节', room: '主楼东 402', col: 5, row: 1, tone: 'peach', raw: 'CSV#05,Fri,3-4', meta: '1–12 周' },
      { name: '体育 · 羽毛球', slot: '7–8 节', room: '体育馆 2F', col: 5, row: 2, tone: 'green', raw: 'CSV#06,Fri,7-8', meta: '1–16 周' }
    ]
  },
  {
    id: 'html',
    ext: '.html',
    label: '教务保存网页',
    sampleName: 'jwxt_timetable_saved.html',
    sampleSize: '63.8 KB · 离线快照',
    courses: [
      { name: '数据结构', slot: '1–2 节', room: '信息楼 405', col: 1, row: 1, tone: 'lilac', raw: '<tr><td>数据结构</td>', meta: '1–16 周' },
      { name: '工程制图', slot: '3–4 节', room: '实训楼 104', col: 2, row: 1, tone: 'blue', raw: '<td rowspan="2">', meta: '1–14 周' },
      { name: '大学物理实验', slot: '5–6 节', room: '理科楼 301', col: 3, row: 2, tone: 'green', raw: '<div class="room">', meta: '双周' },
      { name: '大学英语', slot: '3–4 节', room: '主楼西 305', col: 4, row: 1, tone: 'yellow', raw: 'title="周四3-4节"', meta: '1–16 周' },
      { name: '形势与政策', slot: '5–6 节', room: '报告厅 B', col: 5, row: 2, tone: 'peach', raw: '<span>1-8周</span>', meta: '1–8 周' },
      { name: '设计思维', slot: '1–2 节', room: '创意楼 202', col: 5, row: 1, tone: 'teal', raw: '<p>创意楼 202</p>', meta: '单周' }
    ]
  }
];

/** WakeUp 口令搬家专属课程映射流 */
const WAKEUP_COURSES: readonly CourseCardData[] = [
  { name: '高等数学', slot: '1–2 节', room: '主楼东 204', col: 1, row: 1, tone: 'blue', raw: 'WakeUp#W1-16', meta: '已映射' },
  { name: '线性代数', slot: '3–4 节', room: '理科楼 205', col: 2, row: 1, tone: 'peach', raw: '节次#03-04', meta: '已映射' },
  { name: '大学物理实验', slot: '5–6 节', room: '理科楼 301', col: 3, row: 2, tone: 'green', raw: '单双周#EVEN', meta: '双周' },
  { name: '选修 · 摄影', slot: '1–2 节', room: '艺术楼 104', col: 4, row: 1, tone: 'lilac', raw: '教室#ART104', meta: '已映射' },
  { name: '现代文学', slot: '5–6 节', room: '文科楼 302', col: 4, row: 2, tone: 'teal', raw: '作息#午后场', meta: '已映射' },
  { name: '大学体育', slot: '7–8 节', room: '田径场', col: 5, row: 2, tone: 'yellow', raw: '节次#07-08', meta: '1–16 周' }
];

/** WakeUp 迁移核对项 */
const WAKEUP_CHECKS = [
  { label: '课程名称与教师信息', note: '6 门' },
  { label: '单双周与连续周次', note: '全部校验' },
  { label: '教学楼与教室编号', note: '已规范' },
  { label: '作息时间表映射', note: '第 1–8 节' }
] as const;

/** 强智 API 课表数据（grid 布局 + JSON 标记） */
const QIANGZHI_COURSES: readonly CourseCardData[] = [
  { name: '高等数学', slot: '1–2 节', room: '主楼东 204', col: 1, row: 1, tone: 'blue', meta: 'JSON' },
  { name: '电路分析', slot: '3–4 节', room: '实训楼 202', col: 2, row: 1, tone: 'teal', meta: 'JSON' },
  { name: '大学物理实验', slot: '5–6 节', room: '理科楼 301', col: 3, row: 2, tone: 'green', meta: 'JSON' },
  { name: 'C 语言程序', slot: '1–2 节', room: '信息楼 405', col: 4, row: 1, tone: 'lilac', meta: 'JSON' },
  { name: '大学英语', slot: '3–4 节', room: '主楼西 305', col: 5, row: 1, tone: 'yellow', meta: 'JSON' },
  { name: '工程制图', slot: '5–6 节', room: '实训楼 104', col: 2, row: 2, tone: 'peach', meta: 'JSON' }
];

/** 通用教务 4 引擎配置（驱动左侧签名代码 + 命中率 + 右侧 DOM 面包屑和 3 列矩阵） */
interface GenericEngineSpec {
  id: 'zf' | 'qz' | 'qg' | 'sw';
  name: string;
  tag: string;
  selector: string;
  breadcrumb: readonly string[];
  hitIndex: number;
  meters: ReadonlyArray<{ label: string; pct: number }>;
  courses: readonly CourseCardData[];
}

const GENERIC_ENGINES: readonly GenericEngineSpec[] = [
  {
    id: 'zf',
    name: '新正方',
    tag: '最常见',
    selector: 'table#kbgrid_table_0 > tbody td.timetable_con',
    breadcrumb: ['document', 'table#kbgrid_table_0', 'tbody', 'td.timetable_con'],
    hitIndex: 3,
    meters: [
      { label: '课表网格命中率', pct: 99 },
      { label: '周次正则置信度', pct: 98 },
      { label: '教室字段完整度', pct: 97 }
    ],
    courses: [
      { name: '高等数学', slot: '1–2 节', room: '主楼东 204', col: 1, row: 1, tone: 'blue', raw: 'td[r1,c1]', meta: '99%' },
      { name: '工程力学', slot: '3–4 节', room: '实训楼 102', col: 2, row: 1, tone: 'peach', raw: 'td[r2,c2]', meta: '98%' },
      { name: '大学物理实验', slot: '5–6 节', room: '理科楼 301', col: 3, row: 2, tone: 'green', raw: 'td[r3,c3]', meta: '99%' },
      { name: '程序设计', slot: '1–2 节', room: '信息楼 405', col: 4, row: 1, tone: 'lilac', raw: 'td[r1,c4]', meta: '99%' },
      { name: '大学英语', slot: '3–4 节', room: '主楼西 305', col: 5, row: 1, tone: 'yellow', raw: 'td[r2,c5]', meta: '97%' },
      { name: '设计导论', slot: '5–6 节', room: '创意楼 202', col: 5, row: 2, tone: 'teal', raw: 'td[r3,c5]', meta: '98%' }
    ]
  },
  {
    id: 'qz',
    name: '强智',
    tag: '高校广泛',
    selector: 'table#kbtable tr > td > div.kbcontent',
    breadcrumb: ['document', 'table#kbtable', 'tr > td', 'div.kbcontent'],
    hitIndex: 3,
    meters: [
      { label: '课表网格命中率', pct: 98 },
      { label: '周次正则置信度', pct: 96 },
      { label: '教室字段完整度', pct: 98 }
    ],
    courses: [
      { name: '线性代数', slot: '1–2 节', room: '一教 204', col: 1, row: 1, tone: 'blue', raw: '.kbcontent#0', meta: '98%' },
      { name: '电工电子', slot: '3–4 节', room: '实验楼 108', col: 2, row: 1, tone: 'teal', raw: '.kbcontent#1', meta: '97%' },
      { name: '操作系统', slot: '5–6 节', room: '信息楼 302', col: 3, row: 2, tone: 'lilac', raw: '.kbcontent#2', meta: '99%' },
      { name: '概率论', slot: '1–2 节', room: '一教 305', col: 4, row: 1, tone: 'peach', raw: '.kbcontent#3', meta: '96%' },
      { name: '大学英语', slot: '3–4 节', room: '外语楼 201', col: 5, row: 1, tone: 'yellow', raw: '.kbcontent#4', meta: '98%' },
      { name: '大学体育', slot: '7–8 节', room: '北操场', col: 5, row: 2, tone: 'green', raw: '.kbcontent#5', meta: '99%' }
    ]
  },
  {
    id: 'qg',
    name: '青果',
    tag: '多页兼容',
    selector: 'table.mytable > tbody td[valign="top"]',
    breadcrumb: ['document', 'iframe#main', 'table.mytable', 'td[valign="top"]'],
    hitIndex: 3,
    meters: [
      { label: '课表网格命中率', pct: 95 },
      { label: '周次正则置信度', pct: 94 },
      { label: '教室字段完整度', pct: 96 }
    ],
    courses: [
      { name: '数据结构', slot: '1–2 节', room: '明德楼 305', col: 1, row: 1, tone: 'lilac', raw: 'td.qg[1,1]', meta: '96%' },
      { name: '离散数学', slot: '3–4 节', room: '康美楼 201', col: 2, row: 1, tone: 'blue', raw: 'td.qg[2,2]', meta: '95%' },
      { name: '数据库原理', slot: '5–6 节', room: '实训楼 401', col: 3, row: 2, tone: 'green', raw: 'td.qg[3,3]', meta: '97%' },
      { name: '计算机网络', slot: '1–2 节', room: '明德楼 410', col: 4, row: 1, tone: 'teal', raw: 'td.qg[1,4]', meta: '95%' },
      { name: '大学英语', slot: '3–4 节', room: '教学楼 108', col: 5, row: 1, tone: 'yellow', raw: 'td.qg[2,5]', meta: '94%' },
      { name: '软件工程', slot: '5–6 节', room: '实训楼 302', col: 5, row: 2, tone: 'peach', raw: 'td.qg[3,5]', meta: '96%' }
    ]
  },
  {
    id: 'sw',
    name: '树维',
    tag: '坐标解析',
    selector: 'div#manualArrangeCourseTable td.infoTitle',
    breadcrumb: ['document', 'div#manualArrange', 'tbody', 'td.infoTitle'],
    hitIndex: 3,
    meters: [
      { label: '课表网格命中率', pct: 97 },
      { label: '周次正则置信度', pct: 97 },
      { label: '教室字段完整度', pct: 95 }
    ],
    courses: [
      { name: '流体力学', slot: '1–2 节', room: '三教 206', col: 1, row: 1, tone: 'blue', raw: 'sw[c1,u1]', meta: '97%' },
      { name: '工程热力学', slot: '3–4 节', room: '四教 103', col: 2, row: 1, tone: 'peach', raw: 'sw[c2,u3]', meta: '96%' },
      { name: '数值计算', slot: '5–6 节', room: '主楼 B301', col: 3, row: 2, tone: 'lilac', raw: 'sw[c3,u5]', meta: '98%' },
      { name: '储层物理', slot: '1–2 节', room: '地质楼 204', col: 4, row: 1, tone: 'green', raw: 'sw[c4,u1]', meta: '97%' },
      { name: '工程伦理', slot: '3–4 节', room: '一教 108', col: 5, row: 1, tone: 'yellow', raw: 'sw[c5,u3]', meta: '95%' },
      { name: '大学体育', slot: '7–8 节', room: '西操场', col: 5, row: 2, tone: 'teal', raw: 'sw[c5,u7]', meta: '98%' }
    ]
  }
];

/** 同步审阅 6 条全宽 Diff 行（2 冲突置顶 + 1 新增 + 1 修改 + 2 无变化） */
const REVIEW_COURSES: readonly CourseCardData[] = [
  {
    name: '大学英语',
    slot: '周二 · 3–4 节',
    room: '教室位置发生变更',
    col: 2,
    row: 1,
    tone: 'yellow',
    reviewState: 'conflict',
    conflictKey: 'r-eng',
    localText: '主楼西 305',
    remoteText: '主楼西 309'
  },
  {
    name: '大学物理实验',
    slot: '第 8 周 · 5–6 节',
    room: '与本地临时调课冲突',
    col: 3,
    row: 2,
    tone: 'peach',
    reviewState: 'conflict',
    conflictKey: 'r-lab',
    localText: '本地周四 14:00',
    remoteText: '教务周三 14:00'
  },
  {
    name: '程序设计',
    slot: '周四 · 7–8 节',
    room: '信息楼 405',
    col: 4,
    row: 2,
    tone: 'green',
    reviewState: 'added',
    diffNote: '教务新增课次'
  },
  {
    name: '高等数学',
    slot: '周一 · 1–2 节',
    room: '主楼东 204',
    col: 1,
    row: 1,
    tone: 'blue',
    reviewState: 'updated',
    diffNote: '周次 1–15 → 1–16'
  },
  {
    name: '电路基础',
    slot: '周五 · 3–4 节',
    room: '实训楼 201',
    col: 5,
    row: 1,
    tone: 'teal',
    reviewState: 'same',
    diffNote: '与本地完全一致'
  },
  {
    name: '经典阅读',
    slot: '周一 · 9–10 节',
    room: '文科楼 108',
    col: 1,
    row: 2,
    tone: 'lilac',
    reviewState: 'same',
    diffNote: '与本地完全一致'
  }
];

const REVIEW_STATE_LABEL: Record<ReviewState, string> = {
  conflict: '冲突',
  added: '新增',
  updated: '更新',
  same: '无变化'
};

/** 6 张持久化课块 DOM 节点池（绝不跨模式销毁重建，保证 GSAP Flip 连续形变） */
interface PersistentTileRefs {
  root: HTMLElement;
  rawRow: HTMLElement;
  raw: HTMLElement;
  meta: HTMLElement;
  name: HTMLElement;
  status: HTMLElement;
  slot: HTMLElement;
  room: HTMLElement;
  diff: HTMLElement;
}

/**
 * 第二章（#import）：六面板联动左侧控制台 + 四形态持久化 GSAP Flip 解析舞台
 *
 * - 左侧：为 6 种导入方式各自提供真实可交互面板，支持高度插值、方向滑入与顶部光晕联动。
 * - 右侧：保持 6 个共享 `data-flip-id` 课块节点，在 `grid` / `stream` / `inspector` / `diff`
 *   四种截然不同的布局几何之间执行连续 FLIP 变形（`scale: false` 避免文字拉伸）。
 */
export function mountImportSection(): void {
  const segHost = document.getElementById('dc-import-seg') as HTMLElement;
  const leftCard = document.getElementById('dc-import-left-card') as HTMLElement;
  const methodTitle = document.getElementById('dc-import-title') as HTMLElement;
  const methodBadge = document.getElementById('dc-import-badge') as HTMLElement;
  const methodCopy = document.getElementById('dc-import-copy') as HTMLElement;
  const deck = document.getElementById('dc-import-deck') as HTMLElement;
  const searchInput = document.getElementById('dc-school-search') as HTMLInputElement;
  const schoolList = document.getElementById('dc-school-list') as HTMLElement;

  const stage = document.getElementById('dc-flip-stage') as HTMLElement;
  const stageSource = document.getElementById('dc-flip-source') as HTMLElement;
  const layoutPill = document.getElementById('dc-layout-pill') as HTMLElement;
  const phaseBadge = document.getElementById('dc-import-phase') as HTMLElement | null;
  const countHost = document.getElementById('dc-import-count') as HTMLElement | null;
  const conflictHost = document.getElementById('dc-import-conflicts') as HTMLElement | null;
  const sourceStrip = document.getElementById('dc-source-strip') as HTMLElement;
  const coordBar = document.getElementById('dc-coord-bar') as HTMLElement;
  const domBarWrap = document.getElementById('dc-dom-bar-wrap') as HTMLElement;
  const domBar = document.getElementById('dc-dom-bar') as HTMLElement;
  const boardWrap = document.getElementById('dc-flip-board-wrap') as HTMLElement;
  const board = document.getElementById('dc-flip-board') as HTMLElement;
  const scanBtn = document.getElementById('dc-flip-toggle') as HTMLButtonElement;

  const reduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
  const countOdo = countHost ? mountOdometer(countHost, '6') : null;

  // 顶部 6 档导入方式切换条
  segHost.innerHTML = IMPORT_METHODS.map(
    (m, i) => `<button type="button" class="dc-seg__btn" data-import-id="${m.id}" aria-pressed="${i === 0}">${m.label}</button>`
  ).join('');
  const segBtns = Array.from(segHost.querySelectorAll<HTMLButtonElement>('[data-import-id]'));
  const syncThumb = wireSegmentedThumb(segHost);

  const panels = new Map<ImportModeId, HTMLElement>();
  deck.querySelectorAll<HTMLElement>('.dc-imp-panel[data-panel-id]').forEach((el) => {
    panels.set(el.dataset.panelId as ImportModeId, el);
  });

  // 交互状态集中管理
  let activeId: ImportModeId = 'directory';
  let activeSchool = SAMPLE_SCHOOLS[0][0];
  let activeFormatId: FileFormatSpec['id'] = 'ics';
  let activeEngineId: GenericEngineSpec['id'] = 'zf';
  const resolveMap = new Map<string, 'local' | 'remote'>();
  const touchedConflicts = new Set<string>();
  let scanningTimer = 0;
  let wakeupTimers: number[] = [];
  let apiTimers: number[] = [];

  // 初始化右侧 6 个持久化卡片节点（生命周期内复用同一批 DOM 引用）
  const tilePool: PersistentTileRefs[] = Array.from({ length: 6 }, (_, idx) => {
    const root = document.createElement('div');
    root.className = 'dc-flip-tile';
    root.dataset.flipId = `imp-slot-${idx}`;
    root.dataset.tone = 'blue';
    root.innerHTML = `
      <span class="dc-ft-accent" aria-hidden="true"></span>
      <div class="dc-ft-raw-row">
        <code class="dc-ft-raw"></code>
        <span class="dc-ft-meta"></span>
      </div>
      <div class="dc-ft-main">
        <div class="dc-flip-tile__top">
          <strong class="dc-ft-name"></strong>
          <span class="dc-ft-status"></span>
        </div>
        <span class="dc-ft-slot"></span>
        <small class="dc-ft-room"></small>
      </div>
      <div class="dc-ft-diff"></div>
    `;
    board.appendChild(root);
    return {
      root,
      rawRow: root.querySelector('.dc-ft-raw-row') as HTMLElement,
      raw: root.querySelector('.dc-ft-raw') as HTMLElement,
      meta: root.querySelector('.dc-ft-meta') as HTMLElement,
      name: root.querySelector('.dc-ft-name') as HTMLElement,
      status: root.querySelector('.dc-ft-status') as HTMLElement,
      slot: root.querySelector('.dc-ft-slot') as HTMLElement,
      room: root.querySelector('.dc-ft-room') as HTMLElement,
      diff: root.querySelector('.dc-ft-diff') as HTMLElement
    };
  });
  const tileNodes = tilePool.map((t) => t.root);

  /** 设置右上解析状态标签 */
  function setPhaseText(text: string, isDone = false): void {
    if (!phaseBadge) return;
    phaseBadge.textContent = text;
    phaseBadge.classList.toggle('is-done', isDone);
  }

  /** 渲染顶部特征胶囊条 */
  function renderSourceStrip(id: ImportModeId): void {
    sourceStrip.innerHTML = SOURCE_STRIPS[id].map((label) => `<span class="dc-src-chip">${label}</span>`).join('');
  }

  /** 更新 generic 模式下的 DOM 面包屑 */
  function renderDomBreadcrumb(engine: GenericEngineSpec): void {
    domBar.innerHTML = engine.breadcrumb
      .map((node, idx) => {
        const sep = idx > 0 ? '<span class="dc-dom-sep">›</span>' : '';
        const cls = idx === engine.hitIndex ? 'dc-dom-node is-hit' : 'dc-dom-node';
        return `${sep}<span class="${cls}">${node}</span>`;
      })
      .join('');
  }

  /** 按当前模式与子选项返回对应的 6 门课数据 */
  function getCurrentCourses(): readonly CourseCardData[] {
    if (activeId === 'directory') {
      return SCHOOL_COURSES[activeSchool] ?? SCHOOL_COURSES['泰山科技学院'];
    }
    if (activeId === 'file') {
      return (FILE_FORMATS.find((f) => f.id === activeFormatId) ?? FILE_FORMATS[0]).courses;
    }
    if (activeId === 'wakeup') return WAKEUP_COURSES;
    if (activeId === 'qiangzhi') return QIANGZHI_COURSES;
    if (activeId === 'generic') {
      return (GENERIC_ENGINES.find((e) => e.id === activeEngineId) ?? GENERIC_ENGINES[0]).courses;
    }
    return REVIEW_COURSES;
  }

  /** 刷新审阅面板的统计数字、进度条与批量按钮选中态 */
  function updateReviewSummary(): void {
    const panel = panels.get('review');
    if (!panel) return;
    const conflictItems = REVIEW_COURSES.filter((c) => c.reviewState === 'conflict');
    const confirmed = conflictItems.filter((c) => c.conflictKey && touchedConflicts.has(c.conflictKey)).length;
    const progressText = panel.querySelector('#dc-rev-progress-text');
    const progressBar = panel.querySelector('#dc-rev-progress-bar') as HTMLElement | null;
    if (progressText) progressText.textContent = `已确认 ${confirmed} / ${conflictItems.length} 项冲突`;
    if (progressBar) progressBar.style.width = `${Math.round((confirmed / conflictItems.length) * 100)}%`;

    const allLocal = conflictItems.every((c) => (resolveMap.get(c.conflictKey || '') ?? 'local') === 'local');
    const allRemote = conflictItems.every((c) => resolveMap.get(c.conflictKey || '') === 'remote');
    panel.querySelector('[data-bulk="local"]')?.classList.toggle('is-active', allLocal && confirmed > 0);
    panel.querySelector('[data-bulk="remote"]')?.classList.toggle('is-active', allRemote && confirmed > 0);

    // 同步顶部冲突计数显示
    if (conflictHost && activeId === 'review') {
      const pending = conflictItems.length - confirmed;
      conflictHost.textContent = pending > 0 ? `待审冲突 ${pending}` : '冲突已全部确认';
    }
  }

  /** 原地更新 6 个持久化卡片节点的文本、坐标和 Diff 操作槽 */
  function populateTiles(items: readonly CourseCardData[], mode: ImportModeId, layout: LayoutMode): void {
    countOdo?.setValue(String(items.length));
    if (conflictHost) {
      if (mode === 'review') {
        const pending = items.filter((it) => it.conflictKey && !touchedConflicts.has(it.conflictKey)).length;
        conflictHost.textContent = pending > 0 ? `待审冲突 ${pending}` : '冲突已全部确认';
      } else {
        conflictHost.textContent = '冲突 0';
      }
    }

    items.slice(0, tilePool.length).forEach((it, idx) => {
      const ref = tilePool[idx];
      ref.root.dataset.tone = it.tone;
      ref.root.style.setProperty('--c-col', String(it.col));
      ref.root.style.setProperty('--c-row', String(it.row));

      if (mode === 'review' && it.reviewState) {
        ref.root.dataset.state = it.reviewState;
      } else {
        delete ref.root.dataset.state;
      }

      // 原始字段 / DOM 坐标 / API 徽标行
      const showApiBadge = mode === 'qiangzhi';
      ref.rawRow.classList.toggle('is-api-badge', showApiBadge);
      ref.raw.textContent = it.raw ?? '';
      ref.meta.textContent = it.meta ?? '';

      // 课程主信息
      ref.name.textContent = it.name;
      const weekLabel = `周${['一', '二', '三', '四', '五'][it.col - 1] ?? '一'}`;
      ref.slot.textContent = layout === 'diff' ? it.slot : `${weekLabel} · ${it.slot}`;
      ref.room.textContent = it.room;

      // 审阅状态与右侧对比槽
      if (mode === 'review' && it.reviewState) {
        ref.status.textContent = REVIEW_STATE_LABEL[it.reviewState];
        if (it.reviewState === 'conflict' && it.conflictKey) {
          const decision = resolveMap.get(it.conflictKey) ?? 'local';
          ref.diff.innerHTML = `
            <span class="dc-diff-pair">
              <span class="dc-diff-chip ${decision === 'local' ? 'is-chosen' : ''}">${it.localText ?? '本地'}</span>
              <span aria-hidden="true">vs</span>
              <span class="dc-diff-chip ${decision === 'remote' ? 'is-chosen' : ''}">${it.remoteText ?? '教务'}</span>
            </span>
            <button type="button" class="dc-resolve-btn ${decision === 'remote' ? 'is-remote' : ''}" data-resolve-key="${it.conflictKey}">
              ${decision === 'local' ? '保留本地' : '采纳教务'}
            </button>
          `;
          const btn = ref.diff.querySelector<HTMLButtonElement>('[data-resolve-key]');
          btn?.addEventListener('click', () => {
            const key = it.conflictKey!;
            const next = (resolveMap.get(key) ?? 'local') === 'local' ? 'remote' : 'local';
            resolveMap.set(key, next);
            touchedConflicts.add(key);
            soundEngine.playFlip();
            // 仅刷新当前行并叠加轻弹反馈，无需整板闪烁
            populateTiles(getCurrentCourses(), activeId, MODE_LAYOUT[activeId]);
            updateReviewSummary();
            if (!reduced) {
              gsap.fromTo(ref.root, { scale: 0.985 }, { scale: 1, duration: 0.28, ease: 'back.out(1.6)', clearProps: 'transform' });
            }
          });
        } else {
          ref.diff.innerHTML = `<span class="dc-diff-chip">${it.diffNote ?? '无变化'}</span>`;
        }
      } else {
        ref.status.textContent = '';
        ref.diff.innerHTML = '';
      }
    });
  }

  /** 清理所有进行中的定时器和卡片补间，防止快速连点竞态 */
  function resetPendingAnimations(): void {
    window.clearTimeout(scanningTimer);
    wakeupTimers.forEach((t) => window.clearTimeout(t));
    wakeupTimers = [];
    apiTimers.forEach((t) => window.clearTimeout(t));
    apiTimers = [];
    gsap.killTweensOf(boardWrap);
    gsap.killTweensOf(tileNodes);
    boardWrap.style.height = '';
    stage.classList.remove('is-scattered', 'is-scanning');
  }

  /** 触发一束轻盈的蓝金扫描光幕 */
  function triggerBeam(): void {
    if (reduced) return;
    stage.classList.remove('is-scanning');
    void stage.offsetWidth;
    stage.classList.add('is-scanning');
    window.clearTimeout(scanningTimer);
    scanningTimer = window.setTimeout(() => {
      stage.classList.remove('is-scanning');
    }, 540);
  }

  /**
   * 核心：在当前 6 个持久化 DOM 节点上执行跨布局 GSAP Flip 连续形变
   * 使用 `scale: false` 以插值真实宽高，避免竖卡拉成横条时文字被压扁变形。
   */
  function morphRightStage(sourceLabel?: string, withBeam = true): void {
    const nextLayout = MODE_LAYOUT[activeId];
    const items = getCurrentCourses();
    if (sourceLabel) swapTextWithBlur(stageSource, sourceLabel, 60);
    swapTextWithBlur(layoutPill, LAYOUT_LABELS[nextLayout], 40);
    renderSourceStrip(activeId);

    // 辅助头部条：grid 展开星期表头，inspector 展开 DOM 面包屑
    const showCoord = nextLayout === 'grid';
    const showDom = nextLayout === 'inspector';
    coordBar.classList.toggle('is-open', showCoord);
    coordBar.setAttribute('aria-hidden', String(!showCoord));
    domBarWrap.classList.toggle('is-open', showDom);
    domBarWrap.setAttribute('aria-hidden', String(!showDom));
    if (showDom) {
      const eng = GENERIC_ENGINES.find((e) => e.id === activeEngineId) ?? GENERIC_ENGINES[0];
      renderDomBreadcrumb(eng);
    }

    if (reduced) {
      stage.dataset.mode = activeId;
      stage.dataset.layout = nextLayout;
      board.dataset.layout = nextLayout;
      populateTiles(items, activeId, nextLayout);
      setPhaseText('已归位', true);
      return;
    }

    resetPendingAnimations();
    const oldWrapH = boardWrap.offsetHeight;
    const flipState = Flip.getState(tileNodes);

    stage.dataset.mode = activeId;
    stage.dataset.layout = nextLayout;
    board.dataset.layout = nextLayout;
    populateTiles(items, activeId, nextLayout);

    // 锁定新旧容器高度差并平滑过渡
    const newWrapH = boardWrap.scrollHeight;
    if (Math.abs(newWrapH - oldWrapH) > 2) {
      gsap.fromTo(
        boardWrap,
        { height: oldWrapH },
        {
          height: newWrapH,
          duration: 0.6,
          ease: 'power3.inOut',
          onComplete: () => {
            boardWrap.style.height = '';
          }
        }
      );
    }

    Flip.from(flipState, {
      duration: 0.62,
      ease: 'power3.inOut',
      stagger: 0.03,
      scale: false,
      absolute: false,
      onComplete: () => {
        gsap.set(tileNodes, { clearProps: 'transform,width,height' });
      }
    });

    // 为新布局才显现的细节槽位叠加柔和淡入
    const revealTargets = board.querySelectorAll('.dc-ft-raw-row, .dc-ft-diff, .dc-ft-status');
    gsap.fromTo(
      revealTargets,
      { opacity: 0 },
      { opacity: 1, duration: 0.28, delay: 0.14, ease: 'power2.out', clearProps: 'opacity' }
    );

    if (withBeam) {
      triggerBeam();
      soundEngine.playScan();
    }
    setPhaseText(activeId === 'review' ? '待审阅差异' : '已磁吸归位', true);
  }

  /** 「重新激光解析」：保持当前布局，打散 → 扫描光幕 → 弹簧磁吸回原格 */
  function replayLaserScan(): void {
    if (reduced) {
      setPhaseText('已归位', true);
      return;
    }
    resetPendingAnimations();
    stage.classList.add('is-scattered');
    setPhaseText('原始解析中…', false);
    countOdo?.setValue('0');
    triggerBeam();
    soundEngine.playScan();

    scanningTimer = window.setTimeout(() => {
      const flipState = Flip.getState(tileNodes);
      stage.classList.remove('is-scattered');
      countOdo?.setValue(String(getCurrentCourses().length));
      setPhaseText(activeId === 'review' ? '待审阅差异' : '已磁吸归位', true);
      Flip.from(flipState, {
        duration: 0.64,
        ease: 'back.out(1.25)',
        stagger: 0.038,
        scale: false,
        absolute: false,
        onComplete: () => {
          gsap.set(tileNodes, { clearProps: 'transform,width,height' });
        }
      });
    }, 460);
  }

  /** 左侧 6 面板切换动画：方向滑入 + 高度插值 + 子元素错峰 */
  function switchLeftPanel(prevId: ImportModeId, nextId: ImportModeId): void {
    const prevIdx = IMPORT_METHODS.findIndex((m) => m.id === prevId);
    const nextIdx = IMPORT_METHODS.findIndex((m) => m.id === nextId);
    const dir = nextIdx >= prevIdx ? 1 : -1;
    const nextPanel = panels.get(nextId);
    if (!nextPanel) return;

    gsap.killTweensOf(deck);
    gsap.killTweensOf(nextPanel);
    const oldH = deck.offsetHeight;

    panels.forEach((panel, id) => {
      const active = id === nextId;
      panel.classList.toggle('is-active', active);
      panel.setAttribute('aria-hidden', String(!active));
    });

    const newH = deck.scrollHeight;
    if (!reduced) {
      if (Math.abs(newH - oldH) > 2) {
        gsap.fromTo(
          deck,
          { height: oldH },
          {
            height: newH,
            duration: 0.42,
            ease: 'power3.inOut',
            onComplete: () => {
              deck.style.height = '';
            }
          }
        );
      }
      gsap.fromTo(
        nextPanel,
        { opacity: 0, x: dir * 24, filter: 'blur(5px)' },
        { opacity: 1, x: 0, filter: 'blur(0px)', duration: 0.36, ease: 'power3.out', clearProps: 'transform,filter' }
      );
      const staggers = nextPanel.querySelectorAll('.dc-imp-stagger');
      if (staggers.length) {
        gsap.fromTo(
          staggers,
          { opacity: 0, y: 8 },
          { opacity: 1, y: 0, duration: 0.28, stagger: 0.032, ease: 'power2.out', clearProps: 'transform,opacity' }
        );
      }
    } else {
      deck.style.height = '';
    }
  }

  /** 渲染学校目录面板列表 */
  function renderSchools(query: string): void {
    const q = query.trim().toLowerCase();
    const list = SAMPLE_SCHOOLS.filter(
      ([name, alias]) => !q || name.toLowerCase().includes(q) || alias.toLowerCase().includes(q)
    );
    if (!list.length) {
      schoolList.innerHTML = `<li class="dc-sm" style="padding:10px 14px;">未匹配到示例学校，可试试「通用教务」识别。</li>`;
      return;
    }
    schoolList.innerHTML = list
      .slice(0, 5)
      .map(
        ([name, alias]) => `
        <li>
          <button type="button" class="dc-school-btn dc-press-ink ${name === activeSchool ? 'is-active' : ''}" data-school="${name}">
            <span class="dc-school-avatar" aria-hidden="true">${name.slice(0, 1)}</span>
            <span class="dc-school-meta"><strong>${name}</strong><small>${alias}</small></span>
            <span class="dc-school-tag">${SCHOOL_TAGS[name] ?? '教务适配'}</span>
          </button>
        </li>`
      )
      .join('');

    schoolList.querySelectorAll<HTMLButtonElement>('[data-school]').forEach((btn) => {
      btn.addEventListener('click', () => {
        activeSchool = btn.dataset.school || SAMPLE_SCHOOLS[0][0];
        schoolList.querySelectorAll('.dc-school-btn').forEach((el) => el.classList.toggle('is-active', el === btn));
        soundEngine.playSwitch();
        morphRightStage(`${activeSchool} · 合成示例`, true);
      });
    });
  }

  /** 构建并绑定左侧 5 个新面板的静态结构与交互事件 */
  function mountSecondaryPanels(): void {
    // 面板 2：教务文件（2×2 格式卡 + 模拟拖拽区）
    const filePanel = panels.get('file');
    if (filePanel) {
      const activeFmt = FILE_FORMATS[0];
      filePanel.innerHTML = `
        <div class="dc-format-grid dc-imp-stagger">
          ${FILE_FORMATS.map(
            (f, i) => `
            <button type="button" class="dc-format-card ${i === 0 ? 'is-active' : ''}" data-fmt-id="${f.id}">
              <span class="dc-format-card__ext">${f.ext}</span>
              <small>${f.label}</small>
            </button>`
          ).join('')}
        </div>
        <button type="button" class="dc-dropzone-mock dc-imp-stagger" id="dc-file-drop">
          <strong id="dc-file-sample-name">${activeFmt.sampleName}</strong>
          <span id="dc-file-sample-meta">${activeFmt.sampleSize} · 点击模拟解析</span>
          <span class="dc-sm" style="font-size:0.72rem;">UTF-8 本地离线解析 · 零上传</span>
        </button>
      `;
      const nameEl = filePanel.querySelector('#dc-file-sample-name') as HTMLElement;
      const metaEl = filePanel.querySelector('#dc-file-sample-meta') as HTMLElement;
      const dropBtn = filePanel.querySelector('#dc-file-drop') as HTMLButtonElement;

      const triggerFormat = (fmt: FileFormatSpec) => {
        activeFormatId = fmt.id;
        filePanel.querySelectorAll('.dc-format-card').forEach((el) => {
          el.classList.toggle('is-active', (el as HTMLElement).dataset.fmtId === fmt.id);
        });
        nameEl.textContent = fmt.sampleName;
        metaEl.textContent = `${fmt.sampleSize} · 点击重新解析`;
        dropBtn.classList.remove('is-pulse');
        void dropBtn.offsetWidth;
        dropBtn.classList.add('is-pulse');
        soundEngine.playSwitch();
        morphRightStage(`${fmt.ext.toUpperCase()} 文件 · 字段映射`, true);
      };

      filePanel.querySelectorAll<HTMLButtonElement>('[data-fmt-id]').forEach((btn) => {
        btn.addEventListener('click', () => {
          const found = FILE_FORMATS.find((f) => f.id === btn.dataset.fmtId);
          if (found) triggerFormat(found);
        });
      });
      dropBtn.addEventListener('click', () => {
        const found = FILE_FORMATS.find((f) => f.id === activeFormatId) ?? FILE_FORMATS[0];
        triggerFormat(found);
      });
    }

    // 面板 3：WakeUp（示例口令卡 + 一键解析 + 4 项迁移核对清单）
    const wakeupPanel = panels.get('wakeup');
    if (wakeupPanel) {
      wakeupPanel.innerHTML = `
        <div class="dc-wakeup-box dc-imp-stagger">
          <div class="dc-wakeup-code">#WakeUp课程表# 2026秋_工科班_8A4F · 共 6 门课次 · 含单双周规则</div>
          <button type="button" class="dc-wakeup-action dc-press-elastic" id="dc-wakeup-run">粘贴示例口令并解析</button>
        </div>
        <ul class="dc-check-list dc-imp-stagger" id="dc-wakeup-checks">
          ${WAKEUP_CHECKS.map(
            (c) => `
            <li class="dc-check-item is-done">
              <span class="dc-check-lead dc-check-item__lead"><span class="dc-check-dot" aria-hidden="true">✓</span>${c.label}</span>
              <span class="dc-sm" style="font-size:0.74rem;">${c.note}</span>
            </li>`
          ).join('')}
        </ul>
      `;
      const runBtn = wakeupPanel.querySelector('#dc-wakeup-run') as HTMLButtonElement;
      const checkItems = Array.from(wakeupPanel.querySelectorAll<HTMLLIElement>('.dc-check-item'));
      runBtn.addEventListener('click', () => {
        wakeupTimers.forEach((t) => window.clearTimeout(t));
        wakeupTimers = [];
        checkItems.forEach((li) => li.classList.remove('is-done'));
        soundEngine.playSwitch();
        morphRightStage('WakeUp 口令 · 正在逐项迁移', true);
        checkItems.forEach((li, idx) => {
          const t = window.setTimeout(() => {
            li.classList.add('is-done');
            soundEngine.playTick();
          }, 90 * (idx + 1));
          wakeupTimers.push(t);
        });
      });
    }

    // 面板 4：强智 API（3 步直连管线 + 延迟徽标 + 本地安全承诺）
    const apiPanel = panels.get('qiangzhi');
    if (apiPanel) {
      const steps = [
        { title: '识别高校强智网关', desc: '匹配教务接口与当前学期编号', ms: '18 ms' },
        { title: '本地会话签名校验', desc: '密钥仅留存本机沙箱，不经中转', ms: '24 ms' },
        { title: '拉取 JSON 课表包', desc: '结构化直入周课表坐标网格', ms: '42 ms' }
      ];
      apiPanel.innerHTML = `
        <ol class="dc-api-pipeline dc-imp-stagger">
          ${steps
            .map(
              (s, i) => `
              <li class="dc-api-step is-done" data-step-idx="${i}">
                <span class="dc-api-node" aria-hidden="true">${i + 1}</span>
                <span><strong>${s.title}</strong><small>${s.desc}</small></span>
                <span class="dc-api-ms dc-tnum">${s.ms}</span>
              </li>`
            )
            .join('')}
        </ol>
        <button type="button" class="dc-api-btn dc-press-elastic dc-imp-stagger" id="dc-api-test">模拟直连测试</button>
        <p class="dc-imp-note dc-imp-stagger">网页演示不发送真实网络请求；在 Android 应用内，教务账号仅用于本机直连学校接口。</p>
      `;
      const stepNodes = Array.from(apiPanel.querySelectorAll<HTMLLIElement>('.dc-api-step'));
      const testBtn = apiPanel.querySelector('#dc-api-test') as HTMLButtonElement;
      testBtn.addEventListener('click', () => {
        apiTimers.forEach((t) => window.clearTimeout(t));
        apiTimers = [];
        stepNodes.forEach((n) => n.classList.remove('is-done', 'is-running'));
        setPhaseText('模拟直连测试中…', false);
        soundEngine.playSwitch();

        stepNodes.forEach((node, idx) => {
          const startT = window.setTimeout(() => {
            node.classList.add('is-running');
            const msEl = node.querySelector('.dc-api-ms');
            if (msEl) msEl.textContent = `${14 + idx * 9 + Math.floor(Math.random() * 8)} ms`;
          }, idx * 220);
          const doneT = window.setTimeout(() => {
            node.classList.remove('is-running');
            node.classList.add('is-done');
            soundEngine.playTick();
            if (idx === stepNodes.length - 1) {
              morphRightStage('强智 API · JSON 直连就绪', true);
            }
          }, idx * 220 + 210);
          apiTimers.push(startT, doneT);
        });
      });
    }

    // 面板 5：通用教务（4 引擎芯片 + 选择器签名 + 3 条解析命中率）
    const genericPanel = panels.get('generic');
    if (genericPanel) {
      const initEng = GENERIC_ENGINES[0];
      genericPanel.innerHTML = `
        <div class="dc-engine-grid dc-imp-stagger">
          ${GENERIC_ENGINES.map(
            (e, i) => `
            <button type="button" class="dc-engine-chip ${i === 0 ? 'is-active' : ''}" data-engine-id="${e.id}">
              <span>${e.name}</span><small>${e.tag}</small>
            </button>`
          ).join('')}
        </div>
        <div class="dc-code-sig dc-imp-stagger">
          <span class="dc-sig-label">DOM 选择器规则签名</span>
          <code id="dc-gen-selector">${initEng.selector}</code>
        </div>
        <div class="dc-meter-list dc-imp-stagger" id="dc-gen-meters">
          ${initEng.meters
            .map(
              (m) => `
              <div class="dc-meter-row">
                <div class="dc-meter-row__head"><span>${m.label}</span><span class="dc-tnum">${m.pct}%</span></div>
                <div class="dc-meter-track"><div class="dc-meter-fill" style="width:${m.pct}%"></div></div>
              </div>`
            )
            .join('')}
        </div>
      `;
      const selCode = genericPanel.querySelector('#dc-gen-selector') as HTMLElement;
      const metersHost = genericPanel.querySelector('#dc-gen-meters') as HTMLElement;

      genericPanel.querySelectorAll<HTMLButtonElement>('[data-engine-id]').forEach((btn) => {
        btn.addEventListener('click', () => {
          const eng = GENERIC_ENGINES.find((e) => e.id === btn.dataset.engineId);
          if (!eng) return;
          activeEngineId = eng.id;
          genericPanel.querySelectorAll('.dc-engine-chip').forEach((el) => el.classList.toggle('is-active', el === btn));
          selCode.textContent = eng.selector;
          metersHost.innerHTML = eng.meters
            .map(
              (m) => `
              <div class="dc-meter-row">
                <div class="dc-meter-row__head"><span>${m.label}</span><span class="dc-tnum">${m.pct}%</span></div>
                <div class="dc-meter-track"><div class="dc-meter-fill" style="width:0%" data-target="${m.pct}"></div></div>
              </div>`
            )
            .join('');
          requestAnimationFrame(() => {
            metersHost.querySelectorAll<HTMLElement>('.dc-meter-fill').forEach((bar) => {
              bar.style.width = `${bar.dataset.target ?? '0'}%`;
            });
          });
          soundEngine.playSwitch();
          morphRightStage(`${eng.name} · DOM 结构探测`, true);
        });
      });
    }

    // 面板 6：同步审阅（4 格统计 + 已确认进度条 + 批量决策按钮）
    const reviewPanel = panels.get('review');
    if (reviewPanel) {
      reviewPanel.innerHTML = `
        <div class="dc-review-stats dc-imp-stagger">
          <div class="dc-rstat is-conflict"><strong class="dc-tnum">2</strong><span>冲突</span></div>
          <div class="dc-rstat is-added"><strong class="dc-tnum">1</strong><span>新增</span></div>
          <div class="dc-rstat is-updated"><strong class="dc-tnum">1</strong><span>更新</span></div>
          <div class="dc-rstat is-same"><strong class="dc-tnum">2</strong><span>无变化</span></div>
        </div>
        <div class="dc-review-progress dc-imp-stagger">
          <div class="dc-review-progress__head">
            <span id="dc-rev-progress-text">已确认 0 / 2 项冲突</span>
            <span class="dc-sm" style="font-size:0.72rem;">点右侧行按钮单改</span>
          </div>
          <div class="dc-review-bar"><span id="dc-rev-progress-bar" style="width:0%"></span></div>
        </div>
        <div class="dc-review-bulk dc-imp-stagger">
          <button type="button" class="dc-bulk-btn dc-press-ink" data-bulk="local">全部保留本地</button>
          <button type="button" class="dc-bulk-btn dc-press-ink" data-bulk="remote">全部采纳教务</button>
        </div>
        <p class="dc-imp-note dc-imp-stagger">与本地临时调课冲突的课程默认保留用户修改，确认后再写入整周课表。</p>
      `;
      reviewPanel.querySelectorAll<HTMLButtonElement>('[data-bulk]').forEach((btn) => {
        btn.addEventListener('click', () => {
          const choice = btn.dataset.bulk === 'remote' ? 'remote' : 'local';
          REVIEW_COURSES.forEach((c) => {
            if (c.conflictKey) {
              resolveMap.set(c.conflictKey, choice);
              touchedConflicts.add(c.conflictKey);
            }
          });
          soundEngine.playFlip();
          populateTiles(getCurrentCourses(), activeId, MODE_LAYOUT[activeId]);
          updateReviewSummary();
          if (!reduced) {
            gsap.fromTo(tileNodes, { x: choice === 'remote' ? 6 : -6 }, { x: 0, duration: 0.3, stagger: 0.025, ease: 'back.out(1.5)', clearProps: 'transform' });
          }
        });
      });
    }
  }

  /** 切换导入模式（同时联动顶部 Tab、左卡 6 面板与右卡 4 形态舞台） */
  function selectMethod(rawId: string, isInitial = false): void {
    const info = IMPORT_METHODS.find((m) => m.id === rawId) ?? IMPORT_METHODS[0];
    const nextId = info.id as ImportModeId;
    if (!isInitial && nextId === activeId) return;

    const prevId = activeId;
    activeId = nextId;
    leftCard.dataset.mode = nextId;

    segBtns.forEach((b) => b.setAttribute('aria-pressed', String(b.dataset.importId === nextId)));
    syncThumb();

    if (isInitial) {
      methodTitle.textContent = info.title;
      methodBadge.textContent = info.badge;
      methodCopy.textContent = info.copy;
      stage.dataset.mode = nextId;
      stage.dataset.layout = MODE_LAYOUT[nextId];
      board.dataset.layout = MODE_LAYOUT[nextId];
      layoutPill.textContent = LAYOUT_LABELS[MODE_LAYOUT[nextId]];
      renderSourceStrip(nextId);
      populateTiles(getCurrentCourses(), nextId, MODE_LAYOUT[nextId]);
      setPhaseText('已磁吸归位', true);
      return;
    }

    swapTextWithBlur(methodTitle, info.title);
    swapTextWithBlur(methodBadge, info.badge);
    swapTextWithBlur(methodCopy, info.copy);
    switchLeftPanel(prevId, nextId);
    if (nextId === 'review') updateReviewSummary();
    soundEngine.playSwitch();

    const labelMap: Record<ImportModeId, string> = {
      directory: `${activeSchool} · 合成示例`,
      file: `${activeFormatId.toUpperCase()} 文件 · 字段映射`,
      wakeup: 'WakeUp 口令 · 字段映射',
      qiangzhi: '强智 API · JSON 直连就绪',
      generic: `${(GENERIC_ENGINES.find((e) => e.id === activeEngineId) ?? GENERIC_ENGINES[0]).name} · DOM 结构探测`,
      review: '差异审阅 · 左右双向同步'
    };
    morphRightStage(labelMap[nextId], true);
  }

  // 事件绑定与首屏初始化
  segBtns.forEach((btn) => btn.addEventListener('click', () => selectMethod(btn.dataset.importId || 'directory')));
  searchInput.addEventListener('input', () => renderSchools(searchInput.value));
  scanBtn.addEventListener('click', () => replayLaserScan());

  mountSecondaryPanels();
  renderSchools('');
  selectMethod('directory', true);
}
