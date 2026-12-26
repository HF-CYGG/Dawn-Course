import type { DawnPhoneView, DawnTheme, DawnWallpaper } from '../phone/phone';

/** 一天五个光线时段定义，与首屏原画、手机壁纸、星轨位置同步 */
export interface TimePhase {
  from: number;
  phase: 'dawn' | 'morning' | 'noon' | 'sunset' | 'night';
  label: string;
  minutes: number;
  wallpaper: Exclude<DawnWallpaper, 'none'>;
  theme: DawnTheme;
  moodNote: string;
}

export const TIME_PHASES: readonly TimePhase[] = [
  { from: 330, phase: 'dawn', label: '破晓', minutes: 360, wallpaper: 'morning', theme: 'light', moodNote: '第一缕晨光刚漫过钟楼' },
  { from: 415, phase: 'morning', label: '清晨', minutes: 470, wallpaper: 'morning', theme: 'light', moodNote: '早八之前，再给早餐十分钟' },
  { from: 685, phase: 'noon', label: '午后', minutes: 750, wallpaper: 'noon', theme: 'light', moodNote: '树荫光斑里，慢慢走向教室' },
  { from: 955, phase: 'sunset', label: '日落', minutes: 1070, wallpaper: 'sunset', theme: 'light', moodNote: '操场金光正好，约朋友碰个面' },
  { from: 1155, phase: 'night', label: '星夜', minutes: 1260, wallpaper: 'night', theme: 'dark', moodNote: '点一下夜空，放一颗流星' }
];

/** 依据当天分钟数定位对应时段 */
export function resolvePhase(minutes: number): TimePhase {
  return TIME_PHASES.reduce((current, item) => (minutes >= item.from ? item : current), TIME_PHASES[0]);
}

/** 格式化当天分钟数为 HH:mm */
export function formatMinutes(minutes: number): string {
  const safe = Math.max(0, Math.min(1439, Math.round(minutes)));
  const hh = String(Math.floor(safe / 60)).padStart(2, '0');
  const mm = String(safe % 60).padStart(2, '0');
  return `${hh}:${mm}`;
}

/** 6 套原创校园壁纸定义（同时用于 3D 明信片叠牌、色卡与时光刻度） */
export interface WallpaperItem {
  id: Exclude<DawnWallpaper, 'none'>;
  label: string;
  poem: string;
  accent: string;
  position: string;
  theme: DawnTheme;
  particle: 'dawn' | 'noon' | 'sunset' | 'night' | 'sakura' | 'forest';
  palette: readonly [string, string, string];
  clock: string;
}

export const WALLPAPERS: readonly WallpaperItem[] = [
  { id: 'morning', label: '破晓', poem: '澄澈天光里，早八也不再匆忙', accent: '#2563eb', position: '58% center', theme: 'light', particle: 'dawn', palette: ['#56a4f5', '#f7d89c', '#214e9e'], clock: '06:15' },
  { id: 'noon', label: '盛夏', poem: '穿过树荫与日光，去往下一堂课', accent: '#0f766e', position: '54% center', theme: 'light', particle: 'noon', palette: ['#2ca686', '#9ed47a', '#0f766e'], clock: '12:30' },
  { id: 'sunset', label: '晚霞', poem: '橘红余晖铺满操场，下课正当时', accent: '#c95e2d', position: '62% center', theme: 'light', particle: 'sunset', palette: ['#f59150', '#c95e2d', '#4c346b'], clock: '17:50' },
  { id: 'night', label: '星夜', poem: '图书馆窗灯渐亮，给眼睛留点柔和', accent: '#5a7ee6', position: '46% center', theme: 'dark', particle: 'night', palette: ['#2c488a', '#6388e8', '#f2cf7e'], clock: '21:10' },
  { id: 'sakura', label: '樱时', poem: '春风掠过红砖路，落花停在节次旁', accent: '#c2517d', position: 'center 35%', theme: 'light', particle: 'sakura', palette: ['#f3a6c0', '#8ab8f2', '#c2517d'], clock: '09:20' },
  { id: 'forest', label: '林深', poem: '翠绿雾霭与微光，把节奏放慢半拍', accent: '#2d7a5e', position: 'center 48%', theme: 'dark', particle: 'forest', palette: ['#4fa98b', '#93d6b0', '#1d5444'], clock: '15:10' }
];

/** 取自内置高校目录的示例学校（保留原校名与别名） */
export const SAMPLE_SCHOOLS: ReadonlyArray<readonly [string, string]> = [
  ['泰山科技学院', '泰科、泰科院、TSKJXY、TSUST'],
  ['齐齐哈尔工程学院', '齐工程、齐齐哈尔工程、QQHRIT'],
  ['中国地质大学（武汉）', '武汉地大、CUG'],
  ['中国石油大学（北京）', '中石大北京、CUP、CUPK'],
  ['闽南科技学院', '闽科、MKU'],
  ['南昌航空大学科技学院', '南航科院、昌航科院、STCNCHU'],
  ['宿州学院', '宿院、AHSZU'],
  ['重庆城市科技学院', '重庆城科、城科、CQCST']
];

/** 6 种教务/文件导入入口 */
export interface ImportMethodInfo {
  id: string;
  label: string;
  title: string;
  copy: string;
  badge: string;
  phoneView: DawnPhoneView;
}

export const IMPORT_METHODS: readonly ImportMethodInfo[] = [
  { id: 'directory', label: '学校目录', title: '从学校目录出发', copy: '用校名或别名直接搜索适配入口，选中后立刻组装预览课表。', badge: '内置目录', phoneView: 'school' },
  { id: 'file', label: '教务文件', title: '导入手头的课表文件', copy: '支持 HTML、XLSX、UTF-8 CSV、ICS 与 WakeUp 导出文件，先预览再写入。', badge: '离线解析', phoneView: 'files' },
  { id: 'wakeup', label: 'WakeUp', title: '从 WakeUp 平滑搬家', copy: '兼容 WakeUp 导出文件与分享口令，自动核对周次与教室信息。', badge: '一键迁移', phoneView: 'import' },
  { id: 'qiangzhi', label: '强智 API', title: '用强智 API 导入', copy: '学校开放兼容的强智接口时，可在应用内直连获取当学期课程。', badge: '高速接口', phoneView: 'import' },
  { id: 'generic', label: '通用教务', title: '通用教务网页识别', copy: '自动识别新正方、强智、青果、树维等常见教务系统页面结构。', badge: '智能识别', phoneView: 'generic' },
  { id: 'review', label: '同步审阅', title: '先看清变化，再更新', copy: '与本地调课冲突的课程会单独高亮，保留自己的或采纳教务更新由你决定。', badge: '差异高亮', phoneView: 'change' }
];

/** 5 种离线互传通道 */
export interface TransferChannel {
  id: 'nfc' | 'lan' | 'bluetooth' | 'qr' | 'file';
  label: string;
  title: string;
  desc: string;
  actionLabel: string;
}

export const TRANSFER_CHANNELS: readonly TransferChannel[] = [
  { id: 'nfc', label: 'NFC 碰一碰', title: '两台手机轻轻一碰', desc: '亮屏解锁打开对应页面，轻触背面即炸开连接涟漪并传递课表。', actionLabel: '模拟碰一碰' },
  { id: 'lan', label: '局域网', title: '同一 Wi-Fi 高速直连', desc: '不经云端服务器，扫码或输入配对串完成加密点对点传输。', actionLabel: '发送雷达脉冲' },
  { id: 'bluetooth', label: '蓝牙', title: '没有网络也能附近传', desc: '基于低功耗蓝牙发现身边设备，适合教室或户外临时交换。', actionLabel: '蓝牙发现配对' },
  { id: 'qr', label: '二维码', title: '面对面分帧扫码', desc: '小包一扫即得，大包自动分帧循环播放，超出 12 KiB 可切换其他通道。', actionLabel: '扫描动态码' },
  { id: 'file', label: '分享文件', title: '.dawnshare 便携包裹', desc: '打包成离线分享文件发到任意聊天软件，接收方先预览再决定导入位置。', actionLabel: '飞递课程票据' }
];

/** 画廊 5 大类共 22 个真实 Android 界面 */
export interface GalleryScreen {
  view: DawnPhoneView;
  title: string;
  caption: string;
  tone: 'blue' | 'sand' | 'lilac' | 'peach' | 'green' | 'indigo';
  wallpaper?: Exclude<DawnWallpaper, 'none'>;
  theme?: DawnTheme;
  minutes?: number;
}

export interface GalleryCategory {
  id: string;
  title: string;
  screens: readonly GalleryScreen[];
}

export const GALLERY_CATEGORIES: readonly GalleryCategory[] = [
  {
    id: 'timetable',
    title: '课表',
    screens: [
      { view: 'week', title: '周课表', caption: '一眼看清整周的课程和教室。', tone: 'blue', wallpaper: 'morning' },
      { view: 'today', title: '今日课表', caption: '把注意力放在今天的几节课。', tone: 'sand', wallpaper: 'morning' },
      { view: 'detail', title: '课程详情', caption: '地点、时间和课程安排都在这里。', tone: 'lilac', wallpaper: 'sakura' },
      { view: 'adjust', title: '临时调课', caption: '临时变动可以只应用到本周这一次。', tone: 'peach', wallpaper: 'sunset' },
      { view: 'add', title: '添加课程', caption: '补上一门课，设置自己的节次和周次。', tone: 'green' }
    ]
  },
  {
    id: 'import',
    title: '导入',
    screens: [
      { view: 'import', title: '导入方式', caption: '从教务网站、分享口令或已有文件开始。', tone: 'peach' },
      { view: 'school', title: '高校教务目录', caption: '用校名或别名搜索适配入口。', tone: 'green' },
      { view: 'generic', title: '通用教务识别', caption: '打开教务页面后识别支持的导入方式。', tone: 'blue' },
      { view: 'files', title: '课表文件', caption: '把已有的课表文件带进新学期。', tone: 'sand' }
    ]
  },
  {
    id: 'share',
    title: '分享与协作',
    screens: [
      { view: 'transfer', title: '离线互传', caption: '按场景选择分享文件、二维码或局域网等方式。', tone: 'sand' },
      { view: 'receive', title: '接收课表', caption: '把收到的课表加入自己的安排。', tone: 'blue' },
      { view: 'availability', title: '多人忙闲比对', caption: '一眼找到大家都空着的时间。', tone: 'green' }
    ]
  },
  {
    id: 'widget',
    title: '桌面与提醒',
    screens: [
      { view: 'widget', title: '桌面课程小组件', caption: '在桌面查看今天或明天的课程。', tone: 'indigo', wallpaper: 'night', theme: 'dark', minutes: 540 },
      { view: 'appearance', title: '外观和壁纸', caption: '选一张壁纸，把课表布置成自己的样子。', tone: 'lilac', wallpaper: 'sakura' },
      { view: 'alarm', title: '智能课程闹钟', caption: '按当天第一节课设置起床时间。', tone: 'peach', wallpaper: 'sunset' },
      { view: 'notify', title: '上课提醒', caption: '给换教室和出发的时间留一点余量。', tone: 'sand' },
      { view: 'profiles', title: '多课表', caption: '切换学期和不同的作息安排。', tone: 'blue' },
      { view: 'settings', title: '设置', caption: '外观、提醒、同步与备份入口。', tone: 'green' }
    ]
  },
  {
    id: 'sync',
    title: '同步与备份',
    screens: [
      { view: 'sync', title: '教务同步中心', caption: '查看同步状态和最近的变动。', tone: 'indigo' },
      { view: 'change', title: '审核课表更新', caption: '确认差异后再应用更新。', tone: 'peach' },
      { view: 'records', title: '同步记录', caption: '回看先前的同步和变更记录。', tone: 'green' },
      { view: 'backup', title: '备份与恢复', caption: '换手机之前先留一份可还原的备份。', tone: 'blue' }
    ]
  }
];

/** 发行版本与安装包元数据（同步原官网 v2.0.0.0 真实下载链接） */
export const RELEASE_VERSION = 'v2.0.0.0';
/** 国内直链（GitCode 发行页，arm64 安装包） */
export const MIRROR_APK_URL =
  'https://gitcode.com/yyh163/Dawn-Course/releases/download/v2.0.0.0/DawnCourse-v2.0.0.0-arm64-v8a.apk';

/** 源码仓库：GitHub 主仓与国内镜像 */
export const REPO_LINKS = [
  { id: 'github', name: 'GitHub 主仓', host: 'github.com/HF-CYGG/Dawn-Course', desc: '源码与 Issue 主阵地，求个 Star', url: 'https://github.com/HF-CYGG/Dawn-Course', primary: true },
  { id: 'gitcode', name: 'GitCode 镜像', host: 'gitcode.com/yyh163/Dawn-Course', desc: '国内镜像，访问更快', url: 'https://gitcode.com/yyh163/Dawn-Course', primary: false },
  { id: 'cnb', name: 'CNB 镜像', host: 'cnb.cool/HF-CYGG/Dawn-Course', desc: '国内镜像，同步主仓', url: 'https://cnb.cool/HF-CYGG/Dawn-Course', primary: false }
] as const;

export const DOWNLOAD_PACKAGES = [
  {
    id: 'arm64',
    name: 'ARM64',
    arch: 'arm64-v8a',
    desc: '适合绝大多数近年的手机 · 国内直链',
    size: '约 10.55 MiB',
    bytes: '11,063,823 字节',
    url: MIRROR_APK_URL,
    recommended: true
  },
  {
    id: 'armv7',
    name: 'ARM 32 位',
    arch: 'armeabi-v7a',
    desc: '适合旧款 32 位 ARM 设备',
    size: '约 9.16 MiB',
    bytes: '9,604,223 字节',
    url: 'https://github.com/HF-CYGG/Dawn-Course/releases/download/v2.0.0.0/DawnCourse-v2.0.0.0-armeabi-v7a.apk',
    recommended: false
  },
  {
    id: 'universal',
    name: '通用包',
    arch: 'universal',
    desc: '不确定手机架构时选它',
    size: '约 19.66 MiB',
    bytes: '20,617,214 字节',
    url: 'https://github.com/HF-CYGG/Dawn-Course/releases/download/v2.0.0.0/DawnCourse-v2.0.0.0-universal.apk',
    recommended: false
  }
] as const;

export const FAQ_ITEMS: ReadonlyArray<readonly [string, string]> = [
  ['破晓课程表收费吗？', '免费使用，源码以 GPL-3.0 协议开放。应用没有广告，也不要求注册云账号来使用课表。'],
  ['我的学校可以导入吗？', '可以先在高校教务目录里搜索学校。目录里找不到时，可试试通用教务识别，或从已有课表文件导入。校方教务系统的登录与课表格式可能变动。'],
  ['没有网络还能看课表和比对空闲吗？', '已导入的课表、课程闹钟和忙闲比对可以离线使用。从教务网站导入，或通过 WebDAV 上传、恢复备份时，需要连接相应服务。'],
  ['换手机或覆盖安装前要做什么？', '先在旧手机的应用里导出本地备份，并把文件保存到应用目录以外。换机后可从备份还原，覆盖升级前也建议保留一份。'],
  ['我的手机适合下载哪个版本？', '最低支持 Android 8.0。多数近年的手机选择 ARM64。确定是 32 位 ARM 系统时选择 ARM 32 位。不确定时可以下载通用包。']
];
