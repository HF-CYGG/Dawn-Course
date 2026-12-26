import { DOWNLOAD_PACKAGES, FAQ_ITEMS, MIRROR_APK_URL, RELEASE_VERSION, REPO_LINKS } from '../data/campus';

/**
 * 第五章：平滑展开手风琴 FAQ 与星夜全出血下载终幕（按需懒加载夜景大图）
 */
export function mountDownloadSection(onOpenPixel: () => void, onOpenGravity: () => void): void {
  const faqHost = document.getElementById('dc-accordion') as HTMLElement;
  const pkgHost = document.getElementById('dc-pkg-list') as HTMLElement;
  const dlSection = document.getElementById('download') as HTMLElement;
  const footerPixelBtn = document.getElementById('dc-footer-pixel') as HTMLButtonElement | null;
  const footerGravityBtn = document.getElementById('dc-footer-gravity') as HTMLButtonElement | null;

  // 渲染平滑手风琴 FAQ
  faqHost.innerHTML = FAQ_ITEMS.map(
    ([q, a], i) => `
    <div class="dc-acc-item">
      <button type="button" class="dc-acc-trigger" aria-expanded="${i === 0}" aria-controls="dc-acc-p-${i}">
        <span>${q}</span>
        <span class="dc-acc-icon" aria-hidden="true">
          <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><path d="M12 5v14M5 12h14"/></svg>
        </span>
      </button>
      <div class="dc-acc-panel" id="dc-acc-p-${i}" data-open="${i === 0}">
        <div class="dc-acc-inner"><p>${a}</p></div>
      </div>
    </div>`
  ).join('');

  faqHost.querySelectorAll<HTMLButtonElement>('.dc-acc-trigger').forEach((btn) => {
    btn.addEventListener('click', () => {
      const open = btn.getAttribute('aria-expanded') === 'true';
      const panelId = btn.getAttribute('aria-controls') || '';
      const panel = document.getElementById(panelId);
      btn.setAttribute('aria-expanded', String(!open));
      if (panel) panel.dataset.open = String(!open);
    });
  });

  // 渲染安装包列表（保留完整 v2.0.0.0 官方下载地址）
  pkgHost.innerHTML = DOWNLOAD_PACKAGES.map(
    (p) => `
    <a class="dc-pkg ${p.recommended ? 'is-rec' : ''}" href="${p.url}">
      <span class="dc-pkg__name">
        ${p.name}
        <small class="dc-pkg__meta">${p.arch}</small>
        ${p.recommended ? '<span class="dc-pkg__rec-dot">推荐</span>' : ''}
      </span>
      <span class="dc-pkg__meta dc-pkg__desc">${p.desc}</span>
      <span class="dc-pkg__meta dc-tnum dc-pkg__size" title="${p.bytes}">${p.size}</span>
      <svg width="22" height="22" aria-hidden="true"><use href="#dc-icon-download"></use></svg>
    </a>`
  ).join('');

  // 渲染源码仓库卡片（主仓求 Star，国内镜像并列）
  const repoHost = document.getElementById('dc-repo-grid');
  if (repoHost) {
    repoHost.innerHTML = REPO_LINKS.map(
      (r) => `
    <a class="dc-repo-card ${r.primary ? 'is-primary' : ''}" href="${r.url}" target="_blank" rel="noopener noreferrer">
      <span class="dc-repo-ico" aria-hidden="true">${
        r.id === 'github'
          ? '<svg width="26" height="26"><use href="#dc-icon-github"></use></svg>'
          : `<span class="dc-repo-mono">${r.id === 'cnb' ? 'CNB' : 'GC'}</span>`
      }</span>
      <span class="dc-repo-body">
        <strong>${r.name}</strong>
        <small class="dc-tnum">${r.host}</small>
        <em>${r.desc}</em>
      </span>
      ${r.primary ? '<span class="dc-repo-star">★ Star</span>' : '<span class="dc-repo-out" aria-hidden="true">↗</span>'}
    </a>`
    ).join('');
  }
  const directBtn = document.getElementById('dc-dl-direct') as HTMLAnchorElement | null;
  if (directBtn) directBtn.href = MIRROR_APK_URL;

  const versionMeta = document.getElementById('dc-version-meta');
  if (versionMeta) versionMeta.textContent = `破晓课程表 ${RELEASE_VERSION} · Android 8.0+`;

  // 懒加载下载区星夜原画（接近视口时才请求，使用 baseURI 避免 CSS 变量路径偏移）
  const io = new IntersectionObserver(
    (entries) => {
      if (entries[0]?.isIntersecting) {
        const nightUrl = new URL('./art/night.webp', document.baseURI).href;
        dlSection.style.setProperty('--dl-night-art', `url("${nightUrl}")`);
        dlSection.classList.add('is-art-ready');
        io.disconnect();
      }
    },
    { rootMargin: '260px' }
  );
  io.observe(dlSection);

  footerPixelBtn?.addEventListener('click', onOpenPixel);
  footerGravityBtn?.addEventListener('click', onOpenGravity);
}
