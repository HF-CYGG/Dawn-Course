import { soundEngine } from './soundEngine';

/** 全站配色主题模式 */
export type SiteTheme = 'light' | 'dark';

type ThemeListener = (theme: SiteTheme) => void;

const STORAGE_KEY = 'dc-site-theme';
const listeners = new Set<ThemeListener>();
let currentTheme: SiteTheme = 'light';
let initialized = false;

/** 安全读取本地持久化的主题偏好 */
function readStoredTheme(): SiteTheme {
  try {
    const saved = window.localStorage.getItem(STORAGE_KEY);
    return saved === 'dark' ? 'dark' : 'light';
  } catch {
    return 'light';
  }
}

/** 安全写入本地主题偏好 */
function writeStoredTheme(theme: SiteTheme): void {
  try {
    window.localStorage.setItem(STORAGE_KEY, theme);
  } catch {
    // 隐私模式或存储受限时静默降级
  }
}

/** 同步顶栏亮暗切换按钮的图标与无障碍标签 */
function syncToggleButton(theme: SiteTheme): void {
  const btn = document.getElementById('dc-theme-toggle') as HTMLButtonElement | null;
  const icon = document.getElementById('dc-theme-icon') as unknown as SVGUseElement | null;
  const isDark = theme === 'dark';
  if (icon) {
    icon.setAttribute('href', isDark ? '#dc-icon-sun' : '#dc-icon-moon');
  }
  if (btn) {
    btn.setAttribute('aria-pressed', String(isDark));
    btn.setAttribute('aria-label', isDark ? '切换浅色主题' : '切换深色主题');
    btn.title = isDark ? '切换浅色主题' : '切换深色主题';
  }
}

/** 立即将主题提交到根元素并广播给所有订阅模块 */
function commitTheme(theme: SiteTheme): void {
  currentTheme = theme;
  const root = document.documentElement;
  root.dataset.siteTheme = theme;
  root.style.colorScheme = theme;
  writeStoredTheme(theme);
  syncToggleButton(theme);
  listeners.forEach((cb) => cb(theme));
}

/** 读取当前全站主题 */
export function getSiteTheme(): SiteTheme {
  return currentTheme;
}

/** 订阅全站主题变更，返回取消订阅函数 */
export function onSiteThemeChange(listener: ThemeListener): () => void {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}

/** 切换全站主题，支持从指定坐标扩散圆形 View Transition 波纹 */
export function setSiteTheme(next: SiteTheme, origin?: { x: number; y: number }): void {
  if (next === currentTheme) return;

  const reduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
  const doc = document as Document & {
    startViewTransition?: (cb: () => void) => { finished: Promise<void> };
  };

  if (!reduced && typeof doc.startViewTransition === 'function') {
    const x = origin?.x ?? window.innerWidth - 64;
    const y = origin?.y ?? 32;
    const r = Math.hypot(Math.max(x, window.innerWidth - x), Math.max(y, window.innerHeight - y));
    const root = document.documentElement;
    root.style.setProperty('--vt-x', `${Math.round(x)}px`);
    root.style.setProperty('--vt-y', `${Math.round(y)}px`);
    root.style.setProperty('--vt-r', `${Math.ceil(r)}px`);
    root.classList.add('is-theme-vt');

    const vt = doc.startViewTransition(() => {
      commitTheme(next);
    });
    vt.finished.finally(() => {
      root.classList.remove('is-theme-vt');
    });
    return;
  }

  commitTheme(next);
}

/** 初始化全站主题状态并绑定右上角切换按钮（幂等，重复调用安全） */
export function initSiteTheme(): SiteTheme {
  const initial = readStoredTheme();
  currentTheme = initial;
  const root = document.documentElement;
  root.dataset.siteTheme = initial;
  root.style.colorScheme = initial;
  syncToggleButton(initial);

  if (initialized) return initial;
  initialized = true;

  const toggleBtn = document.getElementById('dc-theme-toggle') as HTMLButtonElement | null;
  toggleBtn?.addEventListener('click', () => {
    const rect = toggleBtn.getBoundingClientRect();
    const next: SiteTheme = currentTheme === 'dark' ? 'light' : 'dark';
    soundEngine.playSwitch();
    setSiteTheme(next, {
      x: rect.left + rect.width / 2,
      y: rect.top + rect.height / 2
    });
  });

  return initial;
}
