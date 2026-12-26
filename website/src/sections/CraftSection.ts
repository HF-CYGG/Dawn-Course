import gsap from 'gsap';
import { TRANSFER_CHANNELS, WALLPAPERS, type WallpaperItem } from '../data/campus';
import { mountAtmosphere } from '../effects/atmosphereCanvas';
import { mountOdometer, swapTextWithBlur, wireSegmentedThumb } from '../effects/microInteractions';
import { getSiteTheme, onSiteThemeChange } from '../effects/siteTheme';
import { soundEngine } from '../effects/soundEngine';
import { mountTransferCanvas, type TransferMode } from '../effects/transferCanvas';
import { mountDawnPhone } from '../phone/phone';

const MEMBERS = [
  { id: 'me', name: '我', color: '#2563eb', busy: [false, false, false, false] },
  { id: 'roommate', name: '室友', color: '#d97706', busy: [true, false, false, false] },
  { id: 'buddy', name: '搭子', color: '#059669', busy: [false, false, false, true] },
  { id: 'club', name: '社团', color: '#be185d', busy: [true, true, false, false] }
] as const;

const SLOTS = ['18:00', '18:30', '19:00', '19:30'] as const;

/**
 * 第三章重塑（图 3 + 图 4）：
 * - 图 4：四季明信片 3D 叠牌 × 光影弧线飞入换装 × 双缓冲 A/B 背景交叉溶变 × 仅壁纸无闪烁虹膜揭示
 * - 图 3：高精玻璃双机 + 专属 Canvas 2D 五通道特效舞台 + 隐私脱敏打码开关 + 磁吸叠层忙闲标尺
 */
export function mountCraftSection(): { destroy(): void } {
  const reduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches;

  // ==================== 图 4：3D 四季明信片叠牌 & 光影换装舞台 ====================
  const themeBox = document.getElementById('dc-theme-box') as HTMLElement;
  const themeCanvas = document.getElementById('dc-theme-canvas') as HTMLCanvasElement;
  const slotA = document.getElementById('dc-bg-slot-a') as HTMLElement;
  const slotB = document.getElementById('dc-bg-slot-b') as HTMLElement;
  const prevBtn = document.getElementById('dc-theme-prev') as HTMLButtonElement;
  const nextBtn = document.getElementById('dc-theme-next') as HTMLButtonElement;
  const deckHost = document.getElementById('dc-theme-deck') as HTMLElement;
  const postcardTitle = document.getElementById('dc-postcard-title') as HTMLElement;
  const postcardCap = document.getElementById('dc-postcard-cap') as HTMLElement;
  const thumbsHost = document.getElementById('dc-theme-thumbs') as HTMLElement;
  const blurRange = document.getElementById('dc-theme-blur-range') as HTMLInputElement;
  const blurFill = document.getElementById('dc-theme-blur-fill') as HTMLElement | null;
  const blurVal = document.getElementById('dc-theme-blur-val') as HTMLElement | null;
  const themeModeSeg = document.getElementById('dc-theme-mode-seg') as HTMLElement | null;
  const portalRing = document.getElementById('dc-theme-portal-ring') as HTMLElement;
  const themePhoneHost = document.getElementById('dc-theme-phone') as HTMLElement;

  const themePhone = mountDawnPhone(themePhoneHost, {
    view: 'week',
    theme: 'light',
    wallpaper: 'sakura',
    minutes: 560,
    interactive: false
  });

  const themeAtmosphere = mountAtmosphere(themeCanvas, 'sakura');
  let activeIdx = Math.max(0, WALLPAPERS.findIndex((w) => w.id === 'sakura'));
  let currentWallId: WallpaperItem['id'] = WALLPAPERS[activeIdx].id;
  let themeOverride: 'auto' | 'light' | 'dark' = 'auto';
  let activeBgSlot: 'a' | 'b' = 'a';
  let bgSwapToken = 0;
  let portalGhost: HTMLElement | null = null;
  let portalRingTimer = 0;
  let portalApplyTimer = 0;
  let irisCleanupTimer = 0;
  let isDraggingDeck = false;

  // 静默预加载全部壁纸缩略图、预模糊层与主图，避免首次切图解码卡顿
  const preloaded = new Set<string>();
  function preloadAllWallpapers(): void {
    const urls = WALLPAPERS.flatMap((w) => [
      `./art/thumbs/${w.id}.webp`,
      `./art/blur/${w.id}.webp`,
      `./art/${w.id}.webp`
    ]);
    urls.forEach((src) => {
      if (preloaded.has(src)) return;
      preloaded.add(src);
      const img = new Image();
      img.decoding = 'async';
      img.src = src;
    });
  }
  const idleReq = (window as Window & { requestIdleCallback?: (cb: () => void) => void }).requestIdleCallback;
  if (typeof idleReq === 'function') idleReq(preloadAllWallpapers);
  else window.setTimeout(preloadAllWallpapers, 800);

  // 初始化 6 张持久化 3D 明信片叠牌节点
  deckHost.innerHTML = WALLPAPERS.map(
    (w, i) => `
    <button type="button" class="dc-deck-card" data-deck-idx="${i}" data-wall-id="${w.id}" aria-label="切换到${w.label}壁纸">
      <img src="./art/${w.id}.webp" alt="${w.label}校园壁纸" style="object-position:${w.position}" draggable="false" loading="eager">
      <span class="dc-deck-card__sheen" aria-hidden="true"></span>
      <span class="dc-deck-card__badge">
        <i style="background:${w.accent}"></i>${w.label}
      </span>
    </button>`
  ).join('');
  const deckCards = Array.from(deckHost.querySelectorAll<HTMLButtonElement>('[data-deck-idx]'));

  // 初始化底部 6 季迷你胶片条
  thumbsHost.innerHTML = WALLPAPERS.map(
    (w) => `
    <button type="button" class="dc-strip-btn dc-press-elastic" data-wall-id="${w.id}" aria-pressed="${w.id === currentWallId}">
      <span class="dc-strip-btn__thumb">
        <img src="./art/thumbs/${w.id}.webp" alt="" width="220" height="124" loading="lazy">
      </span>
      <span class="dc-strip-btn__meta">
        <i style="background:${w.accent}"></i>${w.label}
      </span>
    </button>`
  ).join('');
  const stripBtns = Array.from(thumbsHost.querySelectorAll<HTMLButtonElement>('[data-wall-id]'));
  const syncThemeModeThumb = themeModeSeg ? wireSegmentedThumb(themeModeSeg) : () => {};

  /** 同步当前壁纸标识与强调色 */
  function renderMeta(item: WallpaperItem): void {
    themeBox.dataset.wall = item.id;
    themeBox.style.setProperty('--theme-accent', item.accent);
  }

  /** 双缓冲 A/B 槽位交叉溶变背景，消除 src 硬切闪跳 */
  function crossfadeBackdrop(wallId: string): void {
    const token = ++bgSwapToken;
    const nextSlotKey = activeBgSlot === 'a' ? 'b' : 'a';
    const nextSlot = nextSlotKey === 'a' ? slotA : slotB;
    const prevSlot = activeBgSlot === 'a' ? slotA : slotB;
    const nextSharp = nextSlot.querySelector<HTMLImageElement>('.dc-bg-sharp');
    const nextBlur = nextSlot.querySelector<HTMLImageElement>('.dc-bg-blur');
    if (!nextSharp || !nextBlur) return;

    const sharpSrc = `./art/thumbs/${wallId}.webp`;
    const blurSrc = `./art/blur/${wallId}.webp`;
    nextSharp.src = sharpSrc;
    nextBlur.src = blurSrc;

    let committed = false;
    const commit = () => {
      if (committed || token !== bgSwapToken) return;
      committed = true;
      prevSlot.classList.remove('is-active');
      nextSlot.classList.add('is-active');
      activeBgSlot = nextSlotKey;
    };

    const waitSharp = typeof nextSharp.decode === 'function' ? nextSharp.decode().catch(() => {}) : Promise.resolve();
    waitSharp.then(commit);
    window.setTimeout(commit, 48);
  }

  /** 计算环形最短偏移量（-2..3） */
  function shortestOffset(idx: number, center: number, total: number): number {
    let diff = (idx - center + total) % total;
    if (diff > Math.floor(total / 2)) diff -= total;
    return diff;
  }

  /** 依据当前激活索引更新 6 张 3D 明信片的扇形景深坐标 */
  function layoutDeck(immediate = false): void {
    const total = WALLPAPERS.length;
    deckCards.forEach((card, i) => {
      const rel = shortestOffset(i, activeIdx, total);
      card.classList.toggle('is-front', rel === 0);
      card.setAttribute('aria-pressed', String(rel === 0));

      let x = 0;
      let y = 24;
      let scale = 0.72;
      let rotZ = 0;
      let rotY = 0;
      let zIndex = 4;
      let opacity = 0.22;
      let brightness = 0.7;

      if (rel === 0) {
        x = 0; y = 0; scale = 1; rotZ = 0; rotY = 0; zIndex = 10; opacity = 1; brightness = 1;
      } else if (rel === -1) {
        x = -68; y = 10; scale = 0.88; rotZ = -6; rotY = 12; zIndex = 8; opacity = 0.92; brightness = 0.88;
      } else if (rel === 1) {
        x = 68; y = 10; scale = 0.88; rotZ = 6; rotY = -12; zIndex = 8; opacity = 0.92; brightness = 0.88;
      } else if (rel === -2) {
        x = -118; y = 20; scale = 0.77; rotZ = -11; rotY = 18; zIndex = 6; opacity = 0.62; brightness = 0.76;
      } else if (rel === 2) {
        x = 118; y = 20; scale = 0.77; rotZ = 11; rotY = -18; zIndex = 6; opacity = 0.62; brightness = 0.76;
      }

      card.style.zIndex = String(zIndex);
      if (immediate || reduced) {
        gsap.set(card, { x, y, scale, rotation: rotZ, rotationY: rotY, opacity, filter: `brightness(${brightness})` });
      } else {
        gsap.to(card, {
          x,
          y,
          scale,
          rotation: rotZ,
          rotationY: rotY,
          opacity,
          filter: `brightness(${brightness})`,
          duration: 0.56,
          ease: 'power3.out',
          overwrite: 'auto'
        });
      }
    });
  }

  /** 清理未完成的飞入残影与手机壁纸过渡层，防快速连点泄漏 DOM */
  function clearPortalArtifacts(): void {
    window.clearTimeout(portalApplyTimer);
    window.clearTimeout(irisCleanupTimer);
    if (portalGhost) {
      gsap.killTweensOf(portalGhost);
      portalGhost.remove();
      portalGhost = null;
    }
    const screen = themePhoneHost.querySelector<HTMLElement>('.dp-screen');
    screen?.querySelectorAll('.dp-wall-underlay').forEach((n) => n.remove());
    const wall = themePhoneHost.querySelector<HTMLElement>('.dp-wallpaper');
    wall?.getAnimations?.().forEach((a) => a.cancel());
  }

  /** 仅对 .dp-wallpaper 执行双层无闪烁虹膜揭示，课表文字方块全程保持清晰 */
  function applyPhoneWallpaperWithIris(prevWallId: string, item: WallpaperItem, withIris: boolean): void {
    const nextTheme = themeOverride === 'auto' ? item.theme : themeOverride;
    themeBox.dataset.surface = nextTheme;
    themeAtmosphere.setMode(item.particle);

    if (reduced || !withIris || !prevWallId || prevWallId === item.id) {
      themePhone.update({ wallpaper: item.id, theme: nextTheme });
      return;
    }

    const oldWall = themePhoneHost.querySelector<HTMLElement>('.dp-wallpaper');
    const screen = themePhoneHost.querySelector<HTMLElement>('.dp-screen');
    screen?.querySelectorAll('.dp-wall-underlay').forEach((n) => n.remove());

    let underlay: HTMLElement | null = null;
    if (oldWall && oldWall.parentElement) {
      underlay = oldWall.cloneNode(false) as HTMLElement;
      underlay.classList.add('dp-wall-underlay');
      underlay.setAttribute('aria-hidden', 'true');
      underlay.style.zIndex = '-2';
      underlay.style.pointerEvents = 'none';
      const oldUrl = new URL(`./art/${prevWallId}.webp`, document.baseURI).href;
      underlay.style.backgroundImage = `url("${oldUrl}")`;
      oldWall.parentElement.insertBefore(underlay, oldWall);
    }

    // P0 增量更新：绝不重建 .dp-screen DOM
    themePhone.update({ wallpaper: item.id, theme: nextTheme });

    const newWall = themePhoneHost.querySelector<HTMLElement>('.dp-wallpaper');
    if (newWall && typeof newWall.animate === 'function') {
      newWall.getAnimations().forEach((a) => a.cancel());
      const anim = newWall.animate(
        [
          { clipPath: 'circle(0% at 12% 48%)' },
          { clipPath: 'circle(155% at 12% 48%)' }
        ],
        { duration: 640, easing: 'cubic-bezier(0.22, 1, 0.36, 1)' }
      );
      const cleanup = () => {
        underlay?.remove();
      };
      anim.onfinish = cleanup;
      anim.oncancel = cleanup;
      window.clearTimeout(irisCleanupTimer);
      irisCleanupTimer = window.setTimeout(cleanup, 760);
    } else {
      underlay?.remove();
    }
  }

  /** 光影明信片弧线飞入手机左缘，触达瞬间绽放光环并触发仅壁纸虹膜揭示 */
  function launchPortalTransfer(prevWallId: string, item: WallpaperItem): void {
    clearPortalArtifacts();
    if (reduced) {
      applyPhoneWallpaperWithIris(prevWallId, item, false);
      return;
    }

    const frontCard = deckCards[activeIdx];
    const boxRect = themeBox.getBoundingClientRect();
    const cardRect = frontCard.getBoundingClientRect();
    const phoneRect = themePhoneHost.getBoundingClientRect();

    const startX = cardRect.left - boxRect.left + cardRect.width * 0.5;
    const startY = cardRect.top - boxRect.top + cardRect.height * 0.5;
    const endX = phoneRect.left - boxRect.left + Math.min(28, phoneRect.width * 0.14);
    const endY = phoneRect.top - boxRect.top + phoneRect.height * 0.48;
    const midX = startX + (endX - startX) * 0.52;
    const midY = Math.min(startY, endY) - 44;

    const ghost = document.createElement('div');
    ghost.className = 'dc-portal-ghost';
    ghost.setAttribute('aria-hidden', 'true');
    ghost.style.borderColor = `${item.accent}88`;
    ghost.innerHTML = `<img src="./art/thumbs/${item.id}.webp" alt="">`;
    themeBox.appendChild(ghost);
    portalGhost = ghost;

    const gw = 112;
    const gh = 70;
    gsap.set(ghost, { left: startX - gw / 2, top: startY - gh / 2, width: gw, height: gh, scale: 1.04, rotation: -6, opacity: 0.96 });

    const tl = gsap.timeline({
      onComplete: () => {
        ghost.remove();
        if (portalGhost === ghost) portalGhost = null;
      }
    });
    tl.to(ghost, {
      x: midX - startX,
      y: midY - startY,
      scale: 0.78,
      rotation: 8,
      opacity: 0.94,
      duration: 0.17,
      ease: 'power2.out'
    }).to(ghost, {
      x: endX - startX,
      y: endY - startY,
      scale: 0.24,
      rotation: 18,
      opacity: 0,
      duration: 0.19,
      ease: 'power2.in'
    });

    // 残影触达手机左缘瞬间：涟漪绽放 + 轻柔接住回弹 + 仅壁纸虹膜扩散
    portalApplyTimer = window.setTimeout(() => {
      portalRing.classList.remove('is-burst');
      void portalRing.offsetWidth;
      portalRing.classList.add('is-burst');
      window.clearTimeout(portalRingTimer);
      portalRingTimer = window.setTimeout(() => portalRing.classList.remove('is-burst'), 620);

      gsap.fromTo(
        themePhoneHost,
        { scale: 1.022 },
        { scale: 1, duration: 0.44, ease: 'back.out(2)', clearProps: 'transform' }
      );
      applyPhoneWallpaperWithIris(prevWallId, item, true);
    }, 185);
  }

  /** 切换壁纸主入口 */
  function selectWallpaper(id: string, opts: { withSound?: boolean; forcePortal?: boolean } = {}): void {
    const nextIdx = WALLPAPERS.findIndex((w) => w.id === id);
    if (nextIdx < 0) return;

    const item = WALLPAPERS[nextIdx];
    const changed = item.id !== currentWallId;
    const prevWallId = currentWallId;
    activeIdx = nextIdx;
    currentWallId = item.id;

    stripBtns.forEach((b) => b.setAttribute('aria-pressed', String(b.dataset.wallId === item.id)));
    renderMeta(item);
    layoutDeck(!changed && !opts.forcePortal);
    swapTextWithBlur(postcardTitle, item.label, 60);
    swapTextWithBlur(postcardCap, item.poem, 80);

    if (changed) {
      crossfadeBackdrop(item.id);
      if (opts.withSound) soundEngine.playSwitch();
      launchPortalTransfer(prevWallId, item);
    } else if (opts.forcePortal) {
      if (opts.withSound) soundEngine.playSwitch();
      launchPortalTransfer(prevWallId, item);
    } else {
      applyPhoneWallpaperWithIris(prevWallId, item, false);
    }
  }

  /** 步进切换（±1） */
  function stepWallpaper(delta: number): void {
    const total = WALLPAPERS.length;
    const targetIdx = (activeIdx + delta + total) % total;
    selectWallpaper(WALLPAPERS[targetIdx].id, { withSound: true });
  }

  /** 柔焦滑轨实时联动外框双层背景与手机内壁纸模糊度 */
  function applyBlurBlend(withSound = false): void {
    const val = Number(blurRange.value);
    const ratio = val / 100;
    themeBox.style.setProperty('--bg-sharp-op', String(((1 - ratio) * 0.42).toFixed(3)));
    themeBox.style.setProperty('--bg-blur-op', String((ratio * 0.56).toFixed(3)));
    const phoneBlurCqw = (0.12 + ratio * 1.23).toFixed(2);
    themePhoneHost.style.setProperty('--dp-wall-blur', `${phoneBlurCqw}cqw`);
    if (blurFill) blurFill.style.width = `${val}%`;
    if (blurVal) blurVal.textContent = `${val}%`;
    if (withSound) soundEngine.playTick();
  }

  // 绑定叠牌点击与主牌弹性拖拽（向右拖向手机触发投递换装）
  let dragStartX = 0;
  let dragStartY = 0;
  let dragMoved = false;
  let dragPointerId = -1;
  let draggedCard: HTMLButtonElement | null = null;

  deckCards.forEach((card, idx) => {
    card.addEventListener('click', (e) => {
      if (dragMoved) {
        e.preventDefault();
        dragMoved = false;
        return;
      }
      if (idx !== activeIdx) {
        selectWallpaper(WALLPAPERS[idx].id, { withSound: true });
      } else {
        // 点击当前主牌直接再飞递一次光影换装反馈
        selectWallpaper(WALLPAPERS[idx].id, { withSound: true, forcePortal: true });
      }
    });

    card.addEventListener('pointerdown', (e) => {
      if (idx !== activeIdx || e.button > 0) return;
      isDraggingDeck = true;
      dragMoved = false;
      dragPointerId = e.pointerId;
      dragStartX = e.clientX;
      dragStartY = e.clientY;
      draggedCard = card;
      card.setPointerCapture?.(e.pointerId);
      card.classList.add('is-dragging');
      gsap.killTweensOf(card);
    });

    card.addEventListener('pointermove', (e) => {
      if (!isDraggingDeck || draggedCard !== card || e.pointerId !== dragPointerId) return;
      const dx = e.clientX - dragStartX;
      const dy = e.clientY - dragStartY;
      if (Math.abs(dx) > 6 || Math.abs(dy) > 6) dragMoved = true;
      gsap.set(card, {
        x: dx * 0.85,
        y: Math.max(-28, Math.min(28, dy * 0.28)),
        rotation: Math.max(-14, Math.min(14, dx * 0.045))
      });
      themeBox.classList.toggle('is-portal-ready', dx > 88);
    });

    const endDrag = (e: PointerEvent) => {
      if (!isDraggingDeck || draggedCard !== card || e.pointerId !== dragPointerId) return;
      const dx = e.clientX - dragStartX;
      isDraggingDeck = false;
      draggedCard = null;
      card.classList.remove('is-dragging');
      themeBox.classList.remove('is-portal-ready');
      card.releasePointerCapture?.(e.pointerId);

      if (dx > 88) {
        selectWallpaper(WALLPAPERS[activeIdx].id, { withSound: true, forcePortal: true });
      } else if (dx < -54) {
        stepWallpaper(1);
      } else if (dx > 54) {
        stepWallpaper(-1);
      } else {
        layoutDeck(false);
      }
      window.setTimeout(() => { dragMoved = false; }, 0);
    };

    card.addEventListener('pointerup', endDrag);
    card.addEventListener('pointercancel', endDrag);
  });

  // 胶片条与左右按钮
  stripBtns.forEach((b) => b.addEventListener('click', () => selectWallpaper(b.dataset.wallId || 'sakura', { withSound: true })));
  prevBtn.addEventListener('click', () => stepWallpaper(-1));
  nextBtn.addEventListener('click', () => stepWallpaper(1));
  blurRange.addEventListener('input', () => applyBlurBlend(true));

  // 主题明暗覆盖模式（联动全站主题，用户仍可局部切回「跟随风景」）
  const modeBtns = themeModeSeg
    ? Array.from(themeModeSeg.querySelectorAll<HTMLButtonElement>('[data-tmode]'))
    : [];
  const syncThemeModeUI = (mode: 'auto' | 'light' | 'dark') => {
    themeOverride = mode;
    modeBtns.forEach((b) => b.setAttribute('aria-pressed', String(b.dataset.tmode === mode)));
    syncThemeModeThumb();
  };
  modeBtns.forEach((btn) => {
    btn.addEventListener('click', () => {
      const nextMode = (btn.dataset.tmode as 'auto' | 'light' | 'dark') || 'auto';
      syncThemeModeUI(nextMode);
      soundEngine.playSwitch();
      applyPhoneWallpaperWithIris(currentWallId, WALLPAPERS[activeIdx], false);
    });
  });

  if (getSiteTheme() === 'dark') {
    syncThemeModeUI('dark');
  }
  const offSiteTheme = onSiteThemeChange((theme) => {
    syncThemeModeUI(theme === 'dark' ? 'dark' : 'auto');
    applyPhoneWallpaperWithIris(currentWallId, WALLPAPERS[activeIdx], false);
  });

  // 三层 3D 景深视差
  if (!reduced && window.matchMedia('(pointer: fine)').matches) {
    themeBox.addEventListener('pointermove', (e) => {
      if (isDraggingDeck) return;
      const r = themeBox.getBoundingClientRect();
      const x = (e.clientX - r.left) / r.width - 0.5;
      const y = (e.clientY - r.top) / r.height - 0.5;
      themeBox.style.setProperty('--tx', x.toFixed(3));
      themeBox.style.setProperty('--ty', y.toFixed(3));
    }, { passive: true });
    themeBox.addEventListener('pointerleave', () => {
      themeBox.style.setProperty('--tx', '0');
      themeBox.style.setProperty('--ty', '0');
    });
  }

  // 初始化首帧状态
  renderMeta(WALLPAPERS[activeIdx]);
  layoutDeck(true);
  applyBlurBlend(false);
  applyPhoneWallpaperWithIris(currentWallId, WALLPAPERS[activeIdx], false);

  // ==================== 图 3：高精玻璃双机 × 五通道 Canvas 特效舞台 ====================
  const txSeg = document.getElementById('dc-tx-seg') as HTMLElement;
  const txStage = document.getElementById('dc-tx-stage') as HTMLElement;
  const txCanvas = document.getElementById('dc-tx-canvas') as HTMLCanvasElement;
  const txTitle = document.getElementById('dc-tx-title') as HTMLElement;
  const txDesc = document.getElementById('dc-tx-desc') as HTMLElement;
  const txBtn = document.getElementById('dc-tx-btn') as HTMLButtonElement;
  const privacyToggle = document.getElementById('dc-tx-privacy') as HTMLInputElement | null;
  const qrProgress = document.getElementById('dc-tx-qr-step') as HTMLElement | null;

  const txFx = mountTransferCanvas(txCanvas, 'nfc');

  txSeg.innerHTML = TRANSFER_CHANNELS.map(
    (c, i) => `<button type="button" class="dc-seg__btn" data-tx-id="${c.id}" aria-pressed="${i === 0}">${c.label}</button>`
  ).join('');
  const txBtns = Array.from(txSeg.querySelectorAll<HTMLButtonElement>('[data-tx-id]'));
  const syncTxThumb = wireSegmentedThumb(txSeg);

  let activeChannel = TRANSFER_CHANNELS[0];
  let txTimer = 0;
  let qrTimer = 0;

  function triggerTransferAnim(withSound = false) {
    window.clearTimeout(txTimer);
    window.clearInterval(qrTimer);
    txStage.classList.remove('is-active', 'is-done');
    txStage.dataset.channel = activeChannel.id;
    void txStage.offsetWidth;
    txStage.classList.add('is-active');
    txFx.trigger(activeChannel.id as TransferMode);
    if (withSound) soundEngine.playRipple();

    if (activeChannel.id === 'qr' && qrProgress) {
      let step = 1;
      qrProgress.textContent = '1 / 3';
      qrTimer = window.setInterval(() => {
        step++;
        if (step <= 3) {
          qrProgress.textContent = `${step} / 3`;
        } else {
          window.clearInterval(qrTimer);
          qrProgress.textContent = '完成';
        }
      }, 280);
    }

    txTimer = window.setTimeout(() => {
      txStage.classList.add('is-done');
    }, 680);
  }

  function selectChannel(id: string, withSound = false) {
    activeChannel = TRANSFER_CHANNELS.find((c) => c.id === id) ?? TRANSFER_CHANNELS[0];
    txBtns.forEach((b) => b.setAttribute('aria-pressed', String(b.dataset.txId === activeChannel.id)));
    syncTxThumb();
    swapTextWithBlur(txTitle, activeChannel.title, 70);
    swapTextWithBlur(txDesc, activeChannel.desc, 70);
    txBtn.textContent = activeChannel.actionLabel;
    triggerTransferAnim(withSound);
  }

  txBtns.forEach((b) => b.addEventListener('click', () => selectChannel(b.dataset.txId || 'nfc', true)));
  txBtn.addEventListener('click', () => triggerTransferAnim(true));
  privacyToggle?.addEventListener('change', () => {
    txStage.classList.toggle('is-redacted', privacyToggle.checked);
    soundEngine.playTick();
  });
  selectChannel('nfc', false);

  // ==================== 多人忙闲磁吸叠层标尺 ====================
  const peopleHost = document.getElementById('dc-people-row') as HTMLElement;
  const availGrid = document.getElementById('dc-avail-grid') as HTMLElement;
  const availStacks = document.getElementById('dc-avail-stacks') as HTMLElement | null;
  const availCountHost = document.getElementById('dc-avail-count') as HTMLElement;
  const availTip = document.getElementById('dc-avail-tip') as HTMLElement;

  const selectedMembers = new Set<string>(['me', 'roommate', 'buddy']);
  const availOdo = mountOdometer(availCountHost, '90');

  function renderAvailability() {
    peopleHost.innerHTML = MEMBERS.map(
      (m) => `
      <button type="button" class="dc-person-chip" data-member="${m.id}" aria-pressed="${selectedMembers.has(m.id)}">
        <i style="background:${m.color}">${m.name.slice(0, 1)}</i>${m.name}
      </button>`
    ).join('');

    peopleHost.querySelectorAll<HTMLButtonElement>('[data-member]').forEach((btn) => {
      btn.addEventListener('click', () => {
        const id = btn.dataset.member || '';
        if (id === 'me') return;
        if (selectedMembers.has(id)) selectedMembers.delete(id);
        else selectedMembers.add(id);
        soundEngine.playFlip();
        renderAvailability();
      });
    });

    const active = MEMBERS.filter((m) => selectedMembers.has(m.id));
    let freeSlots = 0;

    // 叠层成员忙碌色带可视化
    if (availStacks) {
      availStacks.innerHTML = active
        .map(
          (m) => `
        <div class="dc-busy-track">
          <span class="dc-busy-label" style="--mc:${m.color}">${m.name}</span>
          <div class="dc-busy-bars">
            ${m.busy.map((isBusy) => `<i class="${isBusy ? 'is-busy' : 'is-empty'}" style="--mc:${m.color}"></i>`).join('')}
          </div>
        </div>`
        )
        .join('');
    }

    availGrid.innerHTML = SLOTS.map((slot, idx) => {
      const busyCount = active.filter((m) => m.busy[idx]).length;
      const isFree = busyCount === 0;
      if (isFree) freeSlots++;
      return `
      <div class="dc-avail-cell ${isFree ? 'is-free' : ''}" style="--cell-i:${idx}">
        <strong>${slot}</strong>
        <span>${isFree ? '全员有空' : `${busyCount} 人上课`}</span>
      </div>`;
    }).join('');

    const mins = freeSlots * 30;
    availOdo.setValue(String(mins));
    availTip.textContent =
      freeSlots >= 2
        ? `共同空闲 ${mins} 分钟 · 刚好约晚饭或排练`
        : freeSlots === 1
          ? `共同空闲 ${mins} 分钟 · 适合碰个头喝杯饮品`
          : '这段时间都有课，试试切换其他成员或日期';
  }

  renderAvailability();

  return {
    destroy() {
      offSiteTheme();
      clearPortalArtifacts();
      window.clearTimeout(portalRingTimer);
      window.clearTimeout(txTimer);
      window.clearInterval(qrTimer);
      txFx.destroy();
      themeAtmosphere.destroy();
      themePhone.destroy();
    }
  };
}
