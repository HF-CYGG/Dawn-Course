/* 跨文档页面无缝转场（index.html ↔ 404.html）：
 * 优先交给现代浏览器的 CSS @view-transition；
 * 若当前浏览器不支持，则使用轻量柔焦幕布完成平滑淡出后再跳转，并兼容 bfcache 后退恢复。
 */

const supportsCrossDocVT = () =>
  typeof CSS !== 'undefined' &&
  typeof CSS.supports === 'function' &&
  CSS.supports('view-transition-name', 'root') &&
  'onpagereveal' in window;

export function initPageTransition(): void {
  const reduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
  const veil = document.createElement('div');
  veil.className = 'dc-page-veil';
  veil.setAttribute('aria-hidden', 'true');
  document.body.append(veil);

  const reveal = () => {
    veil.classList.remove('is-leaving');
    requestAnimationFrame(() => {
      veil.classList.add('is-ready');
    });
  };

  // 处理浏览器后退（bfcache）恢复，防止幕布停留在遮挡态
  window.addEventListener('pageshow', (e) => {
    if (e.persisted) reveal();
  });

  if (reduced) {
    veil.classList.add('is-ready');
    return;
  }

  // 页面初载轻柔淡入（支持原生 VT 时交由浏览器接管，仅做保底就绪）
  if (supportsCrossDocVT()) {
    veil.classList.add('is-ready');
  } else {
    reveal();
  }

  // 对同源跨页跳转链接执行 220ms 柔焦幕布退场（支持原生跨文档 VT 时直接放行）
  document.addEventListener('click', (e) => {
    if (supportsCrossDocVT()) return;
    if (e.defaultPrevented || e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
    const anchor = (e.target as HTMLElement | null)?.closest?.('a[href]') as HTMLAnchorElement | null;
    if (!anchor || anchor.target || anchor.hasAttribute('download')) return;

    const rawHref = anchor.getAttribute('href') || '';
    if (!rawHref || rawHref.startsWith('#') || rawHref.startsWith('mailto:') || rawHref.startsWith('tel:')) return;

    let nextUrl: URL;
    try {
      nextUrl = new URL(rawHref, window.location.href);
    } catch {
      return;
    }

    if (nextUrl.origin !== window.location.origin) return;
    // 仅同文档 hash 变化不触发幕布
    if (nextUrl.pathname === window.location.pathname && nextUrl.search === window.location.search) return;

    e.preventDefault();
    veil.classList.remove('is-ready');
    veil.classList.add('is-leaving');
    window.setTimeout(() => {
      window.location.href = nextUrl.href;
    }, 220);
  });
}
