import gsap from 'gsap';
import { ScrollTrigger } from 'gsap/ScrollTrigger';
import Lenis from 'lenis';

gsap.registerPlugin(ScrollTrigger);

export interface ScrollController {
  scrollTo(target: string | HTMLElement | number): void;
  destroy(): void;
}

const NAV_SECTIONS = ['#timetable', '#import', '#craft', '#gallery', '#faq'] as const;

/**
 * 桌面端启用 Lenis 平滑阻尼滚动并同步 GSAP ScrollTrigger；
 * 编排首屏电影级分层离场 Scrub、各章节双向进出动效与顶栏弹簧追踪指示器。
 */
export function initScrollChoreography(progressBar: HTMLElement | null): ScrollController {
  const reduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
  const coarse = window.matchMedia('(pointer: coarse)').matches;
  let lenis: Lenis | null = null;
  let tickerFn: ((time: number) => void) | null = null;

  if (!reduced && !coarse) {
    lenis = new Lenis({
      duration: 1.04,
      easing: (t) => Math.min(1, 1.001 - Math.pow(2, -10 * t)),
      smoothWheel: true,
      touchMultiplier: 1.2
    });
    lenis.on('scroll', ScrollTrigger.update);
    tickerFn = (time: number) => {
      lenis?.raf(time * 1000);
    };
    gsap.ticker.add(tickerFn);
    gsap.ticker.lagSmoothing(0);
  }

  // 顶部星光阅读进度条（纯 GPU scaleX）
  const updateProgress = () => {
    if (!progressBar) return;
    const max = Math.max(1, document.documentElement.scrollHeight - window.innerHeight);
    const p = Math.max(0, Math.min(1, window.scrollY / max));
    progressBar.style.transform = `scaleX(${p.toFixed(4)})`;
  };
  window.addEventListener('scroll', updateProgress, { passive: true });
  window.addEventListener('resize', updateProgress, { passive: true });
  // 当使用原生 window.scrollTo({ behavior: 'instant' }) 时同步触发 ScrollTrigger 更新
  window.addEventListener('scroll', () => ScrollTrigger.update(), { passive: true });
  updateProgress();

  // ==================== 顶栏当前章节弹簧滑动指示器 ====================
  const navPill = document.getElementById('dc-nav-pill');
  const navLinks = navPill ? Array.from(navPill.querySelectorAll<HTMLAnchorElement>('a[href^="#"]')) : [];
  let indicator = navPill?.querySelector<HTMLElement>('.dc-nav-pill__indicator') ?? null;
  if (navPill && !indicator) {
    indicator = document.createElement('span');
    indicator.className = 'dc-nav-pill__indicator';
    indicator.setAttribute('aria-hidden', 'true');
    navPill.prepend(indicator);
  }

  let activeHash = '';
  const moveNavIndicator = (hash: string) => {
    activeHash = hash;
    if (!navPill || !indicator) return;
    const match = navLinks.find((a) => a.getAttribute('href') === hash);
    navLinks.forEach((a) => a.classList.toggle('is-active', a === match));
    if (!match) {
      indicator.style.opacity = '0';
      return;
    }
    indicator.style.opacity = '1';
    indicator.style.setProperty('--nav-x', `${match.offsetLeft}px`);
    indicator.style.setProperty('--nav-w', `${match.offsetWidth}px`);
  };

  window.addEventListener('resize', () => moveNavIndicator(activeHash), { passive: true });

  // 进入首屏时隐藏章节指示器
  ScrollTrigger.create({
    trigger: '#home',
    start: 'top 20%',
    end: 'bottom 45%',
    onEnter: () => moveNavIndicator(''),
    onEnterBack: () => moveNavIndicator('')
  });

  NAV_SECTIONS.forEach((selector) => {
    ScrollTrigger.create({
      trigger: selector,
      start: 'top 48%',
      end: 'bottom 48%',
      onEnter: () => moveNavIndicator(selector),
      onEnterBack: () => moveNavIndicator(selector)
    });
  });

  let mm: gsap.MatchMedia | null = null;
  if (!reduced) {
    // 桌面与平板横屏保留电影级首屏离场 Scrub；手机/平板竖屏首屏较长，避免下滑操作星轨时间仪时提前淡出
    mm = gsap.matchMedia();
    mm.add('(min-width: 961px)', () => {
      const heroTl = gsap.timeline({
        scrollTrigger: {
          trigger: '#home',
          start: 'top top',
          end: 'bottom top',
          scrub: 0.55
        }
      });

      // 通过 CSS 独立属性 scale / y 组合，避免覆盖鼠标视差 transform 变量
      heroTl
        .to('.dc-hero__near', { yPercent: -10, scale: 1.22, opacity: 0.14, ease: 'none' }, 0)
        .to('.dc-hero__layers', { yPercent: 12, scale: 1.08, ease: 'none' }, 0)
        .to('.dc-hero__copy', { y: -52, opacity: 0.16, ease: 'none' }, 0)
        .to('.dc-hero__device-wrap', { y: -38, scale: 0.93, opacity: 0.25, ease: 'none' }, 0)
        .to('.dc-orbit-dock', { y: 30, opacity: 0, ease: 'none' }, 0);

      // Sticky 课表舞台右侧手机轻柔跟手浮动
      const stagePhone = document.querySelector<HTMLElement>('.dc-stage-phone__frame');
      if (stagePhone) {
        gsap.fromTo(
          stagePhone,
          { y: 26 },
          {
            y: -18,
            ease: 'none',
            scrollTrigger: {
              trigger: '#timetable',
              start: 'top 80%',
              end: 'bottom 20%',
              scrub: 0.8
            }
          }
        );
      }
    });

    mm.add('(max-width: 960px)', () => {
      // 确保从桌面缩回手机/平板时，首屏文字、手机和星轨始终保持完全清晰
      gsap.set('.dc-hero__copy, .dc-hero__device-wrap, .dc-orbit-dock, .dc-stage-phone__frame', {
        clearProps: 'opacity,transform'
      });
    });

    // ==================== 章节内元素双向错峰进出编排 ====================
    gsap.utils.toArray<HTMLElement>('[data-reveal]').forEach((el) => {
      // 同一直接父容器内的多个 reveal 元素自动错峰进入，呈现流水衔接感
      const siblings = el.parentElement
        ? Array.from(el.parentElement.children).filter((c) => c.hasAttribute('data-reveal'))
        : [];
      const order = Math.max(0, siblings.indexOf(el));

      gsap.fromTo(
        el,
        { y: 28, opacity: 0, scale: 0.985 },
        {
          y: 0,
          opacity: 1,
          scale: 1,
          duration: 0.68,
          delay: Math.min(0.24, order * 0.06),
          ease: 'power3.out',
          overwrite: 'auto',
          scrollTrigger: {
            trigger: el,
            start: 'top 90%',
            end: 'bottom 8%',
            toggleActions: 'play none none reverse',
            // 短屏快速滚动保底，避免停留半透明
            onRefresh: (self) => {
              if (self.progress > 0 && self.progress < 1) {
                gsap.set(el, { y: 0, opacity: 1, scale: 1 });
              }
            }
          }
        }
      );
    });
  }

  return {
    scrollTo(target) {
      const isHome = target === '#home' || (target instanceof HTMLElement && target.id === 'home');
      if (lenis) {
        lenis.scrollTo(target, { offset: isHome ? 0 : -68, duration: 0.9 });
      } else if (typeof target === 'number') {
        window.scrollTo({ top: target, behavior: reduced ? 'auto' : 'smooth' });
      } else {
        const el = typeof target === 'string' ? document.querySelector(target) : target;
        el?.scrollIntoView({ behavior: reduced ? 'auto' : 'smooth', block: 'start' });
      }
    },
    destroy() {
      window.removeEventListener('scroll', updateProgress);
      window.removeEventListener('resize', updateProgress);
      if (tickerFn) gsap.ticker.remove(tickerFn);
      mm?.revert();
      lenis?.destroy();
      ScrollTrigger.getAll().forEach((st) => st.kill());
    }
  };
}
