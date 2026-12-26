import gsap from 'gsap';
import { Flip } from 'gsap/Flip';
import { GALLERY_CATEGORIES, type GalleryScreen } from '../data/campus';
import { swapTextWithBlur, wireSegmentedThumb } from '../effects/microInteractions';
import { getSiteTheme, onSiteThemeChange } from '../effects/siteTheme';
import { soundEngine } from '../effects/soundEngine';
import { mountDawnPhone, type DawnPhoneController, type DawnTheme } from '../phone/phone';

gsap.registerPlugin(Flip);

type GalleryLayout = 'fan' | 'rail' | 'grid';

/**
 * 第四章重塑（图 5 · 借鉴 plusxbt/status/2128582124601331864）：
 * 三形态变形工作室画廊 + 空间共享元素升空放大检视器（双栏玻璃检视台）
 * - 点击任意卡片时，真机从该卡片的精确坐标、尺寸与扇面倾角升空飞入左栏聚光舞台。
 * - 关闭弹窗时同步画廊焦点并沿反向轨迹丝滑缩小归位，交还给原卡片。
 * - 检视台内支持 3D 方向切页、浅/深色双表面主题切换、快捷索引胶囊及键盘左右键切换。
 */
export function mountGallerySection(): { destroy(): void } {
  const galleryRoot = document.getElementById('dc-gallery-stage') as HTMLElement;
  const filtersHost = document.getElementById('dc-gallery-filters') as HTMLElement;
  const layoutHost = document.getElementById('dc-gallery-layouts') as HTMLElement;
  const track = document.getElementById('dc-gallery-track') as HTMLElement;
  const prevBtn = document.getElementById('dc-gallery-prev') as HTMLButtonElement;
  const nextBtn = document.getElementById('dc-gallery-next') as HTMLButtonElement;
  const stagePrevBtn = document.getElementById('dc-gallery-stage-prev') as HTMLButtonElement | null;
  const stageNextBtn = document.getElementById('dc-gallery-stage-next') as HTMLButtonElement | null;
  const progressBar = document.getElementById('dc-gallery-progress-fill') as HTMLElement | null;

  /** 统一同步顶栏与舞台两侧切换按钮的禁用状态 */
  function setArrowDisabled(prevDisabled: boolean, nextDisabled: boolean) {
    prevBtn.setAttribute('aria-disabled', String(prevDisabled));
    nextBtn.setAttribute('aria-disabled', String(nextDisabled));
    stagePrevBtn?.setAttribute('aria-disabled', String(prevDisabled));
    stageNextBtn?.setAttribute('aria-disabled', String(nextDisabled));
  }

  // 右侧 Liquid Glass 动态详情浮卡（扇面模式展示当前焦点）
  const detailCard = document.getElementById('dc-fan-detail') as HTMLElement;
  const detailIndex = document.getElementById('dc-fan-idx') as HTMLElement;
  const detailTitle = document.getElementById('dc-fan-title') as HTMLElement;
  const detailCap = document.getElementById('dc-fan-cap') as HTMLElement;
  const detailOpenBtn = document.getElementById('dc-fan-open') as HTMLButtonElement;

  // 双栏工作室放大检视器元素
  const dialog = document.getElementById('dc-preview-dialog') as HTMLDialogElement;
  const previewShell = document.getElementById('dc-preview-shell') as HTMLElement;
  const previewStage = document.getElementById('dc-preview-stage') as HTMLElement;
  const previewHost = document.getElementById('dc-preview-host') as HTMLElement;
  const previewSidebar = dialog.querySelector('.dc-preview-sidebar') as HTMLElement;
  const previewCat = document.getElementById('dc-preview-cat') as HTMLElement;
  const previewCount = document.getElementById('dc-preview-count') as HTMLElement;
  const previewClose = document.getElementById('dc-preview-close') as HTMLButtonElement;
  const previewTitle = document.getElementById('dc-preview-title') as HTMLElement;
  const previewCaption = document.getElementById('dc-preview-caption') as HTMLElement;
  const previewPrev = document.getElementById('dc-preview-prev') as HTMLButtonElement;
  const previewNext = document.getElementById('dc-preview-next') as HTMLButtonElement;
  const previewThemeSeg = document.getElementById('dc-preview-theme-seg') as HTMLElement;
  const previewPills = document.getElementById('dc-preview-pills') as HTMLElement;

  const mounted = new Map<HTMLElement, DawnPhoneController>();
  const screenMap = new Map<HTMLElement, GalleryScreen>();
  let activeCat = 0;
  let activeLayout: GalleryLayout = 'fan';
  let fanFocus = 1;
  let previewIndex = 0;
  let previewTheme: DawnTheme = 'light';
  let previewCtrl: DawnPhoneController | null = null;
  let liftedCardEl: HTMLElement | null = null;
  let isClosingPreview = false;
  let swapToken = 0;

  const reduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches;

  const io = new IntersectionObserver(
    (entries) => {
      entries.forEach(({ target, isIntersecting }) => {
        const el = target as HTMLElement;
        if (!isIntersecting || !screenMap.has(el)) return;
        const sc = screenMap.get(el)!;
        mounted.set(
          el,
          mountDawnPhone(el, {
            view: sc.view,
            theme: getSiteTheme() === 'dark' ? 'dark' : (sc.theme ?? 'light'),
            wallpaper: sc.wallpaper ?? 'none',
            minutes: sc.minutes ?? 470,
            interactive: false
          })
        );
        io.unobserve(el);
      });
    },
    { rootMargin: '180px' }
  );

  // 渲染分类弹簧分段栏
  filtersHost.innerHTML = GALLERY_CATEGORIES.map(
    (cat, i) => `<button type="button" class="dc-seg__btn" data-cat-idx="${i}" aria-pressed="${i === 0}">${cat.title}</button>`
  ).join('');
  const catBtns = Array.from(filtersHost.querySelectorAll<HTMLButtonElement>('[data-cat-idx]'));
  const syncCatThumb = wireSegmentedThumb(filtersHost);

  const layoutBtns = Array.from(layoutHost.querySelectorAll<HTMLButtonElement>('[data-layout]'));
  const syncLayoutThumb = wireSegmentedThumb(layoutHost);

  const previewThemeBtns = Array.from(previewThemeSeg.querySelectorAll<HTMLButtonElement>('[data-pv-theme]'));
  const syncPreviewThemeThumb = wireSegmentedThumb(previewThemeSeg);

  function clearMounted() {
    io.disconnect();
    mounted.forEach((ctrl) => ctrl.destroy());
    mounted.clear();
    screenMap.clear();
  }

  function currentList() {
    return GALLERY_CATEGORIES[activeCat].screens;
  }

  /** 更新右侧悬浮 Liquid Glass 详情卡 */
  function updateDetailCard() {
    const list = currentList();
    const safeIdx = Math.max(0, Math.min(list.length - 1, fanFocus));
    const sc = list[safeIdx];
    detailIndex.textContent = `${String(safeIdx + 1).padStart(2, '0')} / ${String(list.length).padStart(2, '0')}`;
    swapTextWithBlur(detailTitle, sc.title, 70);
    swapTextWithBlur(detailCap, sc.caption, 70);
  }

  /** 应用 3 种展示形态（fan 弧形扇面 / rail 透视长廊 / grid 工作室陈列墙） */
  function applyFanPositions() {
    const cards = Array.from(track.querySelectorAll<HTMLElement>('.dc-gallery-card'));
    const count = cards.length;
    if (!count) return;
    fanFocus = Math.max(0, Math.min(count - 1, fanFocus));

    if (activeLayout === 'fan') {
      const vw = window.innerWidth;
      const isPhone = vw <= 480;
      const isTablet = vw > 480 && vw <= 960;
      const spreadX = isPhone ? 112 : isTablet ? 166 : vw < 1140 ? 174 : 206;
      const yFactor = isPhone ? 10 : isTablet ? 14 : 18;
      const rFactor = isPhone ? 3.5 : isTablet ? 4.5 : 5.5;
      cards.forEach((card, i) => {
        const delta = i - fanFocus;
        const abs = Math.abs(delta);
        const tx = delta * spreadX;
        const ty = abs * abs * yFactor + (delta > 0 ? delta * (isPhone ? 8 : 14) : 0);
        const rz = delta * rFactor;
        const ry = -delta * 9;
        const sc = Math.max(0.76, 1.05 - abs * 0.11);
        const op = abs > 3 ? 0.15 : Math.max(0.36, 1 - abs * 0.22);
        card.style.setProperty('--fan-x', `${tx}px`);
        card.style.setProperty('--fan-y', `${ty}px`);
        card.style.setProperty('--fan-rz', `${rz}deg`);
        card.style.setProperty('--fan-ry', `${ry}deg`);
        card.style.setProperty('--fan-sc', sc.toFixed(3));
        card.style.setProperty('--fan-op', op.toFixed(3));
        card.style.zIndex = String(20 - abs);
        card.classList.toggle('is-focused', i === fanFocus);
      });
      setArrowDisabled(fanFocus <= 0, fanFocus >= count - 1);
      if (progressBar) {
        progressBar.style.width = `${((fanFocus + 1) / count) * 100}%`;
      }
      updateDetailCard();
    } else if (activeLayout === 'rail') {
      cards.forEach((card, i) => {
        card.classList.toggle('is-focused', i === fanFocus);
        card.style.zIndex = '';
      });
      updateRailDepth();
    } else {
      cards.forEach((card) => {
        card.style.removeProperty('--fan-x');
        card.style.removeProperty('--fan-y');
        card.style.removeProperty('--fan-rz');
        card.style.removeProperty('--fan-ry');
        card.style.removeProperty('--fan-sc');
        card.style.removeProperty('--fan-op');
        card.style.zIndex = '';
        card.classList.remove('is-focused');
      });
      if (progressBar) progressBar.style.width = '100%';
      setArrowDisabled(true, true);
    }
  }

  let depthRaf = 0;
  function updateRailDepth() {
    depthRaf = 0;
    if (activeLayout !== 'rail' || reduced) return;
    const rect = track.getBoundingClientRect();
    const center = rect.left + rect.width / 2;
    track.querySelectorAll<HTMLElement>('.dc-gallery-card').forEach((card) => {
      const cr = card.getBoundingClientRect();
      const offset = (cr.left + cr.width / 2 - center) / Math.max(240, rect.width * 0.52);
      const clamped = Math.max(-1.2, Math.min(1.2, offset));
      const abs = Math.min(1, Math.abs(clamped));
      card.style.setProperty('--card-ry', `${(-clamped * 7).toFixed(2)}deg`);
      card.style.setProperty('--card-sc', (1.03 - abs * 0.08).toFixed(3));
      card.style.setProperty('--card-op', (1 - abs * 0.22).toFixed(3));
    });
    const maxScroll = Math.max(1, track.scrollWidth - track.clientWidth);
    const ratio = Math.max(0.15, Math.min(1, (track.scrollLeft + track.clientWidth) / (maxScroll + track.clientWidth)));
    if (progressBar) progressBar.style.width = `${(ratio * 100).toFixed(1)}%`;
    setArrowDisabled(track.scrollLeft <= 4, track.scrollLeft + track.clientWidth >= track.scrollWidth - 4);
  }

  /** 设置当前被“抬起”隐藏的源卡片 */
  function setLiftedCard(index: number | null) {
    if (liftedCardEl) {
      liftedCardEl.classList.remove('is-lifted');
      liftedCardEl = null;
    }
    if (index === null) return;
    const targetCard = track.querySelectorAll<HTMLElement>('.dc-gallery-card')[index];
    if (targetCard) {
      targetCard.classList.add('is-lifted');
      liftedCardEl = targetCard;
    }
  }

  /** 渲染检视台右侧当前分类画面快捷胶囊 */
  function renderPreviewPills() {
    const list = currentList();
    previewPills.innerHTML = list
      .map(
        (sc, idx) =>
          `<button type="button" class="dc-pv-pill dc-press-ink" data-pv-idx="${idx}" aria-pressed="${idx === previewIndex}">${sc.title}</button>`
      )
      .join('');
    previewPills.querySelectorAll<HTMLButtonElement>('[data-pv-idx]').forEach((btn) => {
      btn.addEventListener('click', () => {
        const idx = Number(btn.dataset.pvIdx);
        if (idx === previewIndex) return;
        const dir: -1 | 1 = idx > previewIndex ? 1 : -1;
        switchPreviewScreen(idx, dir);
      });
    });
  }

  /** 同步更新检视台浅/深色表面材质与真机主题 */
  function applyPreviewTheme(next: DawnTheme, withSound = false) {
    previewTheme = next;
    dialog.dataset.surface = next;
    previewThemeBtns.forEach((b) => b.setAttribute('aria-pressed', String(b.dataset.pvTheme === next)));
    syncPreviewThemeThumb();
    previewCtrl?.update({ theme: next });
    if (withSound) soundEngine.playSwitch();
  }

  /** 挂载指定索引的检视器内容与真机实例 */
  function mountPreviewScreen(index: number, forcedTheme?: DawnTheme) {
    const list = currentList();
    previewIndex = (index + list.length) % list.length;
    const sc = list[previewIndex];
    const targetTheme = forcedTheme ?? (getSiteTheme() === 'dark' ? 'dark' : (sc.theme ?? 'light'));

    dialog.dataset.tone = sc.tone;
    previewStage.dataset.tone = sc.tone;
    previewCat.textContent = GALLERY_CATEGORIES[activeCat].title;
    previewCount.textContent = `${String(previewIndex + 1).padStart(2, '0')} / ${String(list.length).padStart(2, '0')}`;
    swapTextWithBlur(previewTitle, sc.title, 45);
    swapTextWithBlur(previewCaption, sc.caption, 45);

    if (sc.view === 'widget') previewHost.setAttribute('data-widget', '');
    else previewHost.removeAttribute('data-widget');

    if (previewCtrl) previewCtrl.destroy();
    previewCtrl = mountDawnPhone(previewHost, {
      view: sc.view,
      theme: targetTheme,
      wallpaper: sc.wallpaper ?? 'none',
      minutes: sc.minutes ?? 470,
      interactive: true
    });

    previewTheme = targetTheme;
    dialog.dataset.surface = targetTheme;
    previewThemeBtns.forEach((b) => b.setAttribute('aria-pressed', String(b.dataset.pvTheme === targetTheme)));
    renderPreviewPills();
  }

  /** 空间共享元素升空放大打开检视器 */
  function openPreviewFrom(index: number, sourceSceneEl?: HTMLElement | null) {
    if (isClosingPreview) return;
    const list = currentList();
    const safeIdx = (index + list.length) % list.length;
    const sceneEl = sourceSceneEl ?? track.querySelectorAll<HTMLElement>('.dc-gallery-scene')[safeIdx] ?? null;
    const srcCard = sceneEl?.closest<HTMLElement>('.dc-gallery-card') ?? null;
    const srcRect = sceneEl ? sceneEl.getBoundingClientRect() : null;
    const rawRot = srcCard?.style.getPropertyValue('--fan-rz') || '0deg';
    const srcRot = activeLayout === 'fan' ? parseFloat(rawRot) || 0 : 0;

    // 清理可能残留的动画态，保证重复打开 100% 干净
    const staggerItems = Array.from(dialog.querySelectorAll<HTMLElement>('.dc-pv-stagger'));
    gsap.killTweensOf([previewShell, previewSidebar, previewHost, ...staggerItems]);
    gsap.set([previewShell, previewSidebar, previewHost, ...staggerItems], { clearProps: 'transform,opacity' });

    setLiftedCard(safeIdx);
    mountPreviewScreen(safeIdx);
    if (!dialog.open) dialog.showModal();
    dialog.dataset.state = 'open';

    requestAnimationFrame(() => {
      syncPreviewThemeThumb();
      if (reduced) return;

      const dstRect = previewHost.getBoundingClientRect();
      if (srcRect && srcRect.width > 0 && dstRect.height > 0) {
        const dx = srcRect.left + srcRect.width / 2 - (dstRect.left + dstRect.width / 2);
        const dy = srcRect.top + srcRect.height / 2 - (dstRect.top + dstRect.height / 2);
        const sc = Math.max(0.42, Math.min(1.08, srcRect.height / Math.max(1, dstRect.height)));
        gsap.fromTo(
          previewHost,
          { x: dx, y: dy, scale: sc, rotation: srcRot, rotationY: srcRot ? -srcRot * 1.4 : -8, opacity: 0.88 },
          { x: 0, y: 0, scale: 1, rotation: 0, rotationY: 0, opacity: 1, duration: 0.56, ease: 'power3.out', clearProps: 'transform,opacity' }
        );
      }

      gsap.fromTo(
        previewShell,
        { scale: 0.95, opacity: 0 },
        { scale: 1, opacity: 1, duration: 0.36, ease: 'power3.out', clearProps: 'transform,opacity' }
      );
      gsap.fromTo(
        staggerItems,
        { y: 12, opacity: 0 },
        { y: 0, opacity: 1, duration: 0.32, stagger: 0.035, delay: 0.08, ease: 'power2.out', clearProps: 'transform,opacity' }
      );
    });

    soundEngine.playFlip();
  }

  /** 弹窗内方向感知 3D 滑切上/下一张，并同步后台画廊焦点 */
  function switchPreviewScreen(index: number, direction: -1 | 1) {
    if (isClosingPreview) return;
    const list = currentList();
    const safeIdx = (index + list.length) % list.length;

    // 同步后台画廊焦点与“抬起”源卡片，保证关闭时精准飞回当前画面
    fanFocus = safeIdx;
    if (activeLayout === 'fan') applyFanPositions();
    setLiftedCard(safeIdx);

    mountPreviewScreen(safeIdx);
    syncPreviewThemeThumb();
    soundEngine.playSwitch();

    if (!reduced) {
      gsap.killTweensOf(previewHost);
      gsap.fromTo(
        previewHost,
        { x: direction * 54, rotationY: -direction * 11, scale: 0.94, opacity: 0 },
        { x: 0, rotationY: 0, scale: 1, opacity: 1, duration: 0.38, ease: 'power3.out', clearProps: 'transform,opacity' }
      );
    }
  }

  /** 反向归位飞回原卡片后关闭检视器 */
  function closeHeroPreview() {
    if (!dialog.open || isClosingPreview) return;
    if (reduced) {
      setLiftedCard(null);
      dialog.close();
      delete dialog.dataset.state;
      previewCtrl?.destroy();
      previewCtrl = null;
      return;
    }

    isClosingPreview = true;
    dialog.dataset.state = 'closing';

    const targetScene = track.querySelectorAll<HTMLElement>('.dc-gallery-scene')[previewIndex];
    const targetCard = targetScene?.closest<HTMLElement>('.dc-gallery-card') ?? null;
    const targetRect = targetScene ? targetScene.getBoundingClientRect() : null;
    const hostRect = previewHost.getBoundingClientRect();
    const rawRot = targetCard?.style.getPropertyValue('--fan-rz') || '0deg';
    const targetRot = activeLayout === 'fan' ? parseFloat(rawRot) || 0 : 0;

    const tl = gsap.timeline({
      onComplete: () => {
        isClosingPreview = false;
        gsap.set([previewShell, previewSidebar, previewHost], { clearProps: 'transform,opacity' });
        if (dialog.open) dialog.close();
        delete dialog.dataset.state;
        setLiftedCard(null);
        if (targetCard) {
          gsap.fromTo(targetCard, { scale: 0.96 }, { scale: 1, duration: 0.28, ease: 'back.out(2)', clearProps: 'scale' });
        }
        previewCtrl?.destroy();
        previewCtrl = null;
      }
    });

    tl.to(previewSidebar, { opacity: 0, x: 14, duration: 0.18, ease: 'power2.in' }, 0);

    const visibleTarget =
      targetRect &&
      targetRect.width > 0 &&
      targetRect.bottom > 0 &&
      targetRect.top < window.innerHeight;

    if (visibleTarget && targetRect && hostRect.height > 0) {
      const dx = targetRect.left + targetRect.width / 2 - (hostRect.left + hostRect.width / 2);
      const dy = targetRect.top + targetRect.height / 2 - (hostRect.top + hostRect.height / 2);
      const sc = Math.max(0.42, Math.min(1.08, targetRect.height / Math.max(1, hostRect.height)));
      tl.to(
        previewHost,
        { x: dx, y: dy, scale: sc, rotation: targetRot, opacity: 0.2, duration: 0.32, ease: 'power3.inOut' },
        0
      );
    } else {
      tl.to(previewHost, { scale: 0.9, opacity: 0, duration: 0.24, ease: 'power2.in' }, 0);
    }

    tl.to(previewShell, { opacity: 0, scale: 0.96, duration: 0.22, ease: 'power2.in' }, 0.12);
    soundEngine.playTick();
  }

  function renderCategoryCards(idx: number) {
    clearMounted();
    setLiftedCard(null);
    track.scrollLeft = 0;
    const list = GALLERY_CATEGORIES[idx].screens;
    fanFocus = Math.min(1, list.length - 1);
    track.innerHTML = '';

    list.forEach((sc, screenIdx) => {
      const li = document.createElement('li');
      li.className = reduced ? 'dc-gallery-card' : 'dc-gallery-card is-entering';
      li.style.setProperty('--enter-i', String(screenIdx));
      const scene = document.createElement('div');
      scene.className = 'dc-gallery-scene';
      scene.dataset.tone = sc.tone;
      const mini = document.createElement('div');
      mini.className = 'dc-gallery-mini';
      if (sc.view === 'widget') mini.setAttribute('data-widget', '');
      scene.append(mini);

      const openBtn = document.createElement('button');
      openBtn.type = 'button';
      openBtn.className = 'dc-gallery-open dc-press-ink';
      openBtn.innerHTML = `<span>${sc.title}</span><svg width="18" height="18" aria-hidden="true"><use href="#dc-icon-expand"></use></svg>`;
      openBtn.addEventListener('click', () => {
        if (activeLayout === 'fan' && screenIdx !== fanFocus) {
          fanFocus = screenIdx;
          soundEngine.playSwitch();
          applyFanPositions();
          return;
        }
        openPreviewFrom(screenIdx, scene);
      });

      // 扇面模式下直接点卡片即可居中聚焦或打开
      scene.addEventListener('click', () => {
        if (activeLayout === 'fan' && screenIdx !== fanFocus) {
          fanFocus = screenIdx;
          soundEngine.playSwitch();
          applyFanPositions();
        } else {
          openPreviewFrom(screenIdx, scene);
        }
      });

      li.append(scene, openBtn);
      track.append(li);
      screenMap.set(mini, sc);
      if (activeLayout !== 'rail') {
        mounted.set(
          mini,
          mountDawnPhone(mini, {
            view: sc.view,
            theme: getSiteTheme() === 'dark' ? 'dark' : (sc.theme ?? 'light'),
            wallpaper: sc.wallpaper ?? 'none',
            minutes: sc.minutes ?? 470,
            interactive: false
          })
        );
      } else {
        io.observe(mini);
      }
    });

    requestAnimationFrame(() => {
      track.querySelectorAll('.dc-gallery-card.is-entering').forEach((card) => {
        card.classList.remove('is-entering');
      });
      applyFanPositions();
    });
  }

  function selectCategory(idx: number, immediate = false) {
    const token = ++swapToken;
    activeCat = idx;
    catBtns.forEach((b, i) => b.setAttribute('aria-pressed', String(i === idx)));
    syncCatThumb();

    const existing = track.querySelectorAll('.dc-gallery-card');
    if (immediate || reduced || existing.length === 0) {
      renderCategoryCards(idx);
      return;
    }

    soundEngine.playSwitch();
    existing.forEach((card) => card.classList.add('is-leaving'));
    window.setTimeout(() => {
      if (token === swapToken) renderCategoryCards(idx);
    }, 135);
  }

  function setLayout(next: GalleryLayout) {
    if (activeLayout === next) return;
    const cards = track.querySelectorAll('.dc-gallery-card');
    const state = !reduced ? Flip.getState(cards) : null;
    activeLayout = next;
    galleryRoot.dataset.layout = next;
    detailCard.hidden = next !== 'fan';
    layoutBtns.forEach((b) => b.setAttribute('aria-pressed', String(b.dataset.layout === next)));
    syncLayoutThumb();
    soundEngine.playSwitch();

    screenMap.forEach((sc, mini) => {
      if (!mounted.has(mini)) {
        mounted.set(
          mini,
          mountDawnPhone(mini, {
            view: sc.view,
            theme: getSiteTheme() === 'dark' ? 'dark' : (sc.theme ?? 'light'),
            wallpaper: sc.wallpaper ?? 'none',
            minutes: sc.minutes ?? 470,
            interactive: false
          })
        );
        io.unobserve(mini);
      }
    });

    applyFanPositions();
    if (state) {
      Flip.from(state, {
        duration: 0.56,
        ease: 'power3.out',
        absolute: false
      });
    }
  }

  catBtns.forEach((btn) => btn.addEventListener('click', () => selectCategory(Number(btn.dataset.catIdx))));
  layoutBtns.forEach((btn) => btn.addEventListener('click', () => setLayout((btn.dataset.layout as GalleryLayout) || 'fan')));

  const goPrev = () => {
    if (activeLayout === 'fan') {
      if (fanFocus > 0) {
        fanFocus--;
        soundEngine.playSwitch();
        applyFanPositions();
      }
    } else {
      track.scrollBy({ left: -340, behavior: 'smooth' });
    }
  };

  const goNext = () => {
    if (activeLayout === 'fan') {
      if (fanFocus < currentList().length - 1) {
        fanFocus++;
        soundEngine.playSwitch();
        applyFanPositions();
      }
    } else {
      track.scrollBy({ left: 340, behavior: 'smooth' });
    }
  };

  prevBtn.addEventListener('click', goPrev);
  nextBtn.addEventListener('click', goNext);
  stagePrevBtn?.addEventListener('click', goPrev);
  stageNextBtn?.addEventListener('click', goNext);

  // 画廊扇面模式触屏左右轻滑切页（忽略短按点击，滑动后屏蔽一次 click 防止误打开弹窗）
  let fanSwipeX = 0;
  let fanSwipeY = 0;
  let fanSwiping = false;
  let suppressFanClick = false;
  const onFanPointerDown = (e: PointerEvent) => {
    if (activeLayout !== 'fan' || e.pointerType === 'mouse') return;
    fanSwiping = true;
    fanSwipeX = e.clientX;
    fanSwipeY = e.clientY;
  };
  const onFanPointerUp = (e: PointerEvent) => {
    if (!fanSwiping) return;
    fanSwiping = false;
    const dx = e.clientX - fanSwipeX;
    const dy = e.clientY - fanSwipeY;
    if (Math.abs(dx) > 44 && Math.abs(dx) > Math.abs(dy) * 1.2) {
      suppressFanClick = true;
      window.setTimeout(() => {
        suppressFanClick = false;
      }, 280);
      if (dx < 0) goNext();
      else goPrev();
    }
  };
  const onFanClickCapture = (e: MouseEvent) => {
    if (suppressFanClick) {
      e.preventDefault();
      e.stopPropagation();
      suppressFanClick = false;
    }
  };
  track.addEventListener('pointerdown', onFanPointerDown, { passive: true });
  track.addEventListener('pointerup', onFanPointerUp, { passive: true });
  track.addEventListener('pointercancel', () => { fanSwiping = false; }, { passive: true });
  track.addEventListener('click', onFanClickCapture, true);

  detailOpenBtn.addEventListener('click', () => openPreviewFrom(fanFocus));

  track.addEventListener(
    'scroll',
    () => {
      if (!depthRaf) depthRaf = requestAnimationFrame(updateRailDepth);
    },
    { passive: true }
  );

  // 检视器交互绑定
  previewPrev.addEventListener('click', () => switchPreviewScreen(previewIndex - 1, -1));
  previewNext.addEventListener('click', () => switchPreviewScreen(previewIndex + 1, 1));
  previewClose.addEventListener('click', () => closeHeroPreview());

  // 检视器舞台触屏左右轻滑切页（不影响屏幕内按钮短按体验）
  let pvSwipeX = 0;
  let pvSwipeY = 0;
  let pvSwiping = false;
  const onPvPointerDown = (e: PointerEvent) => {
    if (e.pointerType === 'mouse' || (e.target as HTMLElement)?.closest('button')) return;
    pvSwiping = true;
    pvSwipeX = e.clientX;
    pvSwipeY = e.clientY;
  };
  const onPvPointerUp = (e: PointerEvent) => {
    if (!pvSwiping) return;
    pvSwiping = false;
    const dx = e.clientX - pvSwipeX;
    const dy = e.clientY - pvSwipeY;
    if (Math.abs(dx) > 48 && Math.abs(dx) > Math.abs(dy) * 1.2) {
      const dir: -1 | 1 = dx < 0 ? 1 : -1;
      switchPreviewScreen(previewIndex + dir, dir);
    }
  };
  previewStage.addEventListener('pointerdown', onPvPointerDown, { passive: true });
  previewStage.addEventListener('pointerup', onPvPointerUp, { passive: true });
  previewStage.addEventListener('pointercancel', () => { pvSwiping = false; }, { passive: true });
  previewThemeBtns.forEach((btn) => {
    btn.addEventListener('click', () => {
      const next: DawnTheme = btn.dataset.pvTheme === 'dark' ? 'dark' : 'light';
      if (next !== previewTheme) applyPreviewTheme(next, true);
    });
  });

  dialog.addEventListener('cancel', (e) => {
    e.preventDefault();
    closeHeroPreview();
  });
  dialog.addEventListener('click', (e) => {
    if (e.target === dialog) closeHeroPreview();
  });

  const onKeyDown = (e: KeyboardEvent) => {
    if (!dialog.open || isClosingPreview) return;
    if (e.key === 'ArrowLeft') {
      e.preventDefault();
      switchPreviewScreen(previewIndex - 1, -1);
    } else if (e.key === 'ArrowRight') {
      e.preventDefault();
      switchPreviewScreen(previewIndex + 1, 1);
    }
  };
  window.addEventListener('keydown', onKeyDown);
  window.addEventListener('resize', applyFanPositions, { passive: true });

  // 订阅全站亮暗主题，实时同步画廊中所有已挂载真机与打开中的检视台
  const offSiteTheme = onSiteThemeChange((theme) => {
    mounted.forEach((ctrl) => ctrl.update({ theme }));
    if (dialog.open) applyPreviewTheme(theme, false);
  });

  galleryRoot.dataset.layout = 'fan';
  selectCategory(0, true);

  return {
    destroy() {
      offSiteTheme();
      if (depthRaf) cancelAnimationFrame(depthRaf);
      window.removeEventListener('keydown', onKeyDown);
      window.removeEventListener('resize', applyFanPositions);
      gsap.killTweensOf([previewShell, previewSidebar, previewHost]);
      clearMounted();
      previewCtrl?.destroy();
    }
  };
}
