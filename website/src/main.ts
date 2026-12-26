import './styles/tokens.css';
import './styles/base.css';
import './styles/glass.css';
import './styles/sections.css';
import './styles/studio-upgrade.css';
import './styles/dark-theme.css';

import { bindGlassSheen } from './effects/microInteractions';
import { initPageTransition } from './effects/pageTransition';
import { initPointerChoreography } from './effects/pointerChoreography';
import { initScrollChoreography } from './effects/scrollChoreography';
import { initSiteTheme } from './effects/siteTheme';
import { soundEngine } from './effects/soundEngine';
import { openGravityEasterEgg } from './easterEggs/GravityEasterEgg';
import { mountPixelCampusModal } from './easterEggs/PixelCampusModal';
import { mountCraftSection } from './sections/CraftSection';
import { mountDownloadSection } from './sections/DownloadSection';
import { mountGallerySection } from './sections/GallerySection';
import { mountHeroSection } from './sections/HeroSection';
import { mountImportSection } from './sections/ImportSection';
import { mountTimetableStage } from './sections/TimetableStage';

/** 破晓课程表官网总入口 */
function bootstrap(): void {
  initPageTransition();
  // 在各章节挂载前初始化全站主题，确保内嵌演示机首帧即读取到持久化主题
  initSiteTheme();

  // 顶栏微触感音效开关（默认静音，纯 Web Audio API 代码合成）
  const soundBtn = document.getElementById('dc-sound-toggle') as HTMLButtonElement | null;
  const soundIcon = document.getElementById('dc-sound-icon') as unknown as SVGUseElement | null;
  soundBtn?.addEventListener('click', () => {
    const on = soundEngine.toggle();
    soundBtn.setAttribute('aria-pressed', String(on));
    soundBtn.setAttribute('aria-label', on ? '关闭交互音效' : '开启交互音效');
    soundBtn.title = on ? '关闭交互音效' : '开启交互音效';
    soundIcon?.setAttribute('href', on ? '#dc-icon-sound-on' : '#dc-icon-sound-off');
  });

  const pixelCampus = mountPixelCampusModal();
  const openGravity = () => {
    void openGravityEasterEgg();
  };

  const pointerFx = initPointerChoreography();
  mountHeroSection(() => pixelCampus.open(), (phase) => pointerFx.setHeroPhase(phase));
  mountTimetableStage(openGravity);
  mountImportSection();
  mountCraftSection();
  mountGallerySection();
  mountDownloadSection(() => pixelCampus.open(), openGravity);

  const progressBar = document.getElementById('dc-scroll-progress');
  const scrollCtrl = initScrollChoreography(progressBar);

  // 接管页内锚点平滑跳转（交由 Lenis 或原生平滑滚动）
  document.addEventListener('click', (e) => {
    const anchor = (e.target as HTMLElement | null)?.closest?.('a[href^="#"]') as HTMLAnchorElement | null;
    if (!anchor) return;
    const hash = anchor.getAttribute('href');
    if (!hash || hash === '#') return;
    const target = document.querySelector(hash) as HTMLElement | null;
    if (!target) return;
    e.preventDefault();
    scrollCtrl.scrollTo(target);
    history.replaceState(null, '', hash);
  });

  bindGlassSheen(document);
}

if (document.readyState === 'loading') {
  document.addEventListener('DOMContentLoaded', bootstrap, { once: true });
} else {
  bootstrap();
}
