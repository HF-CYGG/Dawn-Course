/* 全站鼠标指针悬停交互引擎（保留系统原生指针，不渲染自定义跟随圆环）：
 * 1. 阻尼磁吸按钮与表面镜面扫光（统一接管 [data-magnetic]）
 * 2. 全页卡片表面柔光聚光灯追踪（--spot-x / --spot-y / --spot-o）
 * 3. 收敛后自动停止 rAF，零空闲 CPU 消耗
 */

export interface PointerChoreographyHandle {
  setHeroPhase(phase: string): void;
  destroy(): void;
}

const SPOTLIGHT_SELECTOR =
  '.dc-studio-card, .dc-hero__note-strip, .dc-flip-tile, .dc-gallery-card, .dc-faq-item';

const MAGNET_STATE = new WeakMap<
  HTMLElement,
  { tx: number; ty: number; x: number; y: number }
>();

export function initPointerChoreography(): PointerChoreographyHandle {
  const fine = window.matchMedia('(pointer: fine)').matches;
  const reduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches;

  if (!fine || reduced) {
    return {
      setHeroPhase() {},
      destroy() {}
    };
  }

  let rafId = 0;
  let lastTs = 0;
  let activeMagnet: HTMLElement | null = null;
  let activeSpotCard: HTMLElement | null = null;

  const startLoop = () => {
    if (!rafId) {
      lastTs = 0;
      rafId = requestAnimationFrame(tick);
    }
  };

  /** 依据悬停目标同步追踪磁吸按钮与表面聚光灯卡片 */
  const updateContext = (target: EventTarget | null) => {
    const el = target instanceof Element ? target : null;

    const magEl = el?.closest<HTMLElement>('[data-magnetic]') ?? null;
    if (magEl !== activeMagnet) {
      if (activeMagnet) {
        const st = MAGNET_STATE.get(activeMagnet);
        if (st) {
          st.tx = 0;
          st.ty = 0;
        }
        activeMagnet.classList.remove('is-mag-hover');
      }
      activeMagnet = magEl;
      if (activeMagnet) {
        if (!MAGNET_STATE.has(activeMagnet)) {
          MAGNET_STATE.set(activeMagnet, { tx: 0, ty: 0, x: 0, y: 0 });
        }
        activeMagnet.classList.add('is-mag-hover');
      }
    }

    const spotEl = el?.closest<HTMLElement>(SPOTLIGHT_SELECTOR) ?? null;
    if (spotEl !== activeSpotCard) {
      if (activeSpotCard) {
        activeSpotCard.style.setProperty('--spot-o', '0');
      }
      activeSpotCard = spotEl;
    }
  };

  /** 60fps 阻尼弹簧渲染循环，仅在磁吸按钮回弹或位移时运行 */
  const tick = (ts: number) => {
    const dt = lastTs ? Math.min(0.05, (ts - lastTs) / 1000) : 1 / 60;
    lastTs = ts;
    const kMag = 1 - Math.exp(-14 * dt);
    let keepRunning = false;

    document.querySelectorAll<HTMLElement>('[data-magnetic]').forEach((btn) => {
      const st = MAGNET_STATE.get(btn);
      if (!st) return;
      st.x += (st.tx - st.x) * kMag;
      st.y += (st.ty - st.y) * kMag;
      const dist = Math.hypot(st.tx - st.x, st.ty - st.y);
      if (dist > 0.06) {
        btn.style.transform = `translate3d(${st.x.toFixed(2)}px, ${st.y.toFixed(2)}px, 0)`;
        keepRunning = true;
      } else if (st.tx === 0 && st.ty === 0 && (st.x !== 0 || st.y !== 0)) {
        st.x = 0;
        st.y = 0;
        btn.style.transform = '';
      }
    });

    if (keepRunning) {
      rafId = requestAnimationFrame(tick);
    } else {
      rafId = 0;
      lastTs = 0;
    }
  };

  const onPointerMove = (e: PointerEvent) => {
    if (e.pointerType !== 'mouse') return;
    updateContext(e.target);

    if (activeMagnet) {
      const r = activeMagnet.getBoundingClientRect();
      const nx = (e.clientX - r.left) / Math.max(1, r.width) - 0.5;
      const ny = (e.clientY - r.top) / Math.max(1, r.height) - 0.5;
      const st = MAGNET_STATE.get(activeMagnet);
      if (st) {
        st.tx = nx * 10;
        st.ty = ny * 7;
      }
      activeMagnet.style.setProperty('--mx', `${(e.clientX - r.left).toFixed(0)}px`);
      activeMagnet.style.setProperty('--my', `${(e.clientY - r.top).toFixed(0)}px`);
      startLoop();
    }

    if (activeSpotCard) {
      const r = activeSpotCard.getBoundingClientRect();
      activeSpotCard.style.setProperty('--spot-x', `${(e.clientX - r.left).toFixed(0)}px`);
      activeSpotCard.style.setProperty('--spot-y', `${(e.clientY - r.top).toFixed(0)}px`);
      activeSpotCard.style.setProperty('--spot-o', '1');
    }
  };

  const onDocLeave = () => {
    if (activeSpotCard) {
      activeSpotCard.style.setProperty('--spot-o', '0');
      activeSpotCard = null;
    }
    if (activeMagnet) {
      const st = MAGNET_STATE.get(activeMagnet);
      if (st) {
        st.tx = 0;
        st.ty = 0;
      }
      activeMagnet.classList.remove('is-mag-hover');
      activeMagnet = null;
      startLoop();
    }
  };

  document.addEventListener('pointermove', onPointerMove, { passive: true });
  document.addEventListener('pointerleave', onDocLeave, { passive: true });
  window.addEventListener('blur', onDocLeave, { passive: true });

  return {
    setHeroPhase() {},
    destroy() {
      if (rafId) cancelAnimationFrame(rafId);
      document.removeEventListener('pointermove', onPointerMove);
      document.removeEventListener('pointerleave', onDocLeave);
      window.removeEventListener('blur', onDocLeave);
    }
  };
}
