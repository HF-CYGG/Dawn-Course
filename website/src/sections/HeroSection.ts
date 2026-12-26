import { TIME_PHASES, formatMinutes, resolvePhase } from '../data/campus';
import { mountAtmosphere } from '../effects/atmosphereCanvas';
import { mountOdometer } from '../effects/microInteractions';
import { getSiteTheme, onSiteThemeChange } from '../effects/siteTheme';
import { soundEngine } from '../effects/soundEngine';
import { mountDawnPhone } from '../phone/phone';

export interface HeroHandle {
  openPixelCampus: () => void;
  destroy(): void;
}

/** 模拟一天 05:30–22:00 的课程密度（用于星轨柱状条可视化） */
const DENSITY_BARS = [
  14, 18, 22, 66, 78, 52, 82, 74, 34, 24, 20, 48, 72, 68, 58, 42, 26, 20, 38, 30, 16, 12
];

interface PhaseArtMeta {
  chip: string;
  marginNote: string;
  accent: string;
  time: string;
  course: string;
  badge: string;
  lifeTitle: string;
  lifeDesc: string;
}

const PHASE_ART_META: Record<string, PhaseArtMeta> = {
  dawn: {
    chip: '破晓微光',
    marginNote: '先睡十分钟',
    accent: '#d97706',
    time: '06:00 · 闹钟准备',
    course: '早八闹钟已按首课自动计算',
    badge: '早起余量',
    lifeTitle: '空白一格 · 慢慢醒来',
    lifeDesc: '窗外刚泛蓝，再给被窝和发呆留十分钟'
  },
  morning: {
    chip: '清晨微风',
    marginNote: '这一格不排课',
    accent: '#2563eb',
    time: '08:00 · 1-2 节',
    course: '高等数学 · 主楼东 204',
    badge: '10 分钟后',
    lifeTitle: '空白一格 · 留给自己',
    lifeDesc: '去买一杯热豆浆，慢慢走进教室'
  },
  noon: {
    chip: '午后暖阳',
    marginNote: '这一格去散步',
    accent: '#0d9488',
    time: '14:00 · 5-6 节',
    course: '大学物理实验 · 理科楼 301',
    badge: '下午首课',
    lifeTitle: '空白一格 · 晒晒太阳',
    lifeDesc: '沿林荫道绕操场半圈，醒醒午后的神'
  },
  sunset: {
    chip: '橘色晚霞',
    marginNote: '这一格看晚霞',
    accent: '#c94c4c',
    time: '18:00 · 共同空闲',
    course: '和室友、搭子约晚饭刚好',
    badge: '90 分钟空',
    lifeTitle: '空白一格 · 追一场日落',
    lifeDesc: '把课本合上，去操场看天空变橘红'
  },
  night: {
    chip: '星夜宁静',
    marginNote: '这一格数星星',
    accent: '#60a5fa',
    time: '21:00 · 明日预告',
    course: '明天早八无课 · 闹钟自动后延',
    badge: '安心休息',
    lifeTitle: '空白一格 · 点天空看流星',
    lifeDesc: '在深蓝夜幕轻点一下，召唤一颗流星'
  }
};

export function mountHeroSection(
  onOpenPixelCampus: () => void,
  onPhaseChange?: (phase: string) => void
): HeroHandle {
  const hero = document.getElementById('home') as HTMLElement;
  const topbar = document.getElementById('dc-topbar') as HTMLElement;
  const navPill = document.getElementById('dc-nav-pill') as HTMLElement;
  const canvas = document.getElementById('dc-hero-canvas') as HTMLCanvasElement;
  const phoneWrap = hero.querySelector<HTMLElement>('.dc-hero__device-wrap');
  const phoneHost = document.getElementById('dc-hero-phone') as HTMLElement;
  const heroTitle = document.getElementById('dc-hero-title') as HTMLElement;
  const glyphs = Array.from(heroTitle.querySelectorAll<HTMLElement>('.dc-hero-glyph'));
  const phaseChip = document.getElementById('dc-hero-phase-chip') as HTMLButtonElement | null;
  const phaseChipText = document.getElementById('dc-hero-phase-chip-text') as HTMLElement | null;
  const celestialBtn = document.getElementById('dc-hero-celestial-doodle') as HTMLButtonElement | null;
  const marginText = document.getElementById('dc-hero-margin-text') as HTMLElement | null;
  const noteCard = document.getElementById('dc-hero-note-card') as HTMLButtonElement | null;
  const noteTime = document.getElementById('dc-note-time') as HTMLElement | null;
  const noteCourse = document.getElementById('dc-note-course') as HTMLElement | null;
  const noteBadge = document.getElementById('dc-note-badge') as HTMLElement | null;
  const noteLifeTitle = document.getElementById('dc-note-life-title') as HTMLElement | null;
  const noteLifeDesc = document.getElementById('dc-note-life-desc') as HTMLElement | null;

  const slider = document.getElementById('dc-orbit-range') as HTMLInputElement;
  const orbitDock = document.getElementById('dc-orbit-dock') as HTMLElement;
  const odoHost = document.getElementById('dc-orbit-time') as HTMLElement;
  const phaseLabel = document.getElementById('dc-orbit-label') as HTMLElement;
  const orbitIcon = document.getElementById('dc-orbit-icon') as unknown as SVGUseElement;
  const stops = Array.from(document.querySelectorAll<HTMLButtonElement>('[data-orbit-minute]'));
  const barsHost = document.getElementById('dc-orbit-bars') as HTMLElement;
  const pixelBtn = document.getElementById('dc-open-pixel') as HTMLButtonElement;
  const skies = Array.from(hero.querySelectorAll<HTMLElement>('[data-sky]'));

  // 生成星轨课表密度柱
  barsHost.innerHTML = DENSITY_BARS.map((h) => `<i style="height:${h}%"></i>`).join('');
  const barEls = Array.from(barsHost.querySelectorAll('i'));

  // 挂载首屏演示机（后续滑块改动全部走 P0 增量更新，绝不重建 DOM）
  const phoneCtrl = mountDawnPhone(phoneHost, {
    view: 'week',
    theme: 'light',
    wallpaper: 'morning',
    minutes: 470,
    interactive: false
  });

  const odo = mountOdometer(odoHost, '07:50');
  const atmosphere = mountAtmosphere(canvas, 'morning');
  const reduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches;

  let currentPhase = '';
  let rafTime = 0;

  function syncArtMeta(phase: string) {
    const meta = PHASE_ART_META[phase] ?? PHASE_ART_META.morning;
    if (phaseChipText) phaseChipText.textContent = meta.chip;
    if (marginText) marginText.textContent = meta.marginNote;
    if (celestialBtn) {
      celestialBtn.dataset.celestial = phase === 'night' ? 'moon' : 'sun';
    }
    if (noteCard) {
      noteCard.style.setProperty('--note-accent', meta.accent);
    }
    if (noteTime) noteTime.textContent = meta.time;
    if (noteCourse) noteCourse.textContent = meta.course;
    if (noteBadge) {
      noteBadge.textContent = noteCard?.classList.contains('is-life-side') ? '留给生活' : meta.badge;
    }
    if (noteLifeTitle) noteLifeTitle.textContent = meta.lifeTitle;
    if (noteLifeDesc) noteLifeDesc.textContent = meta.lifeDesc;
  }

  function applyTime(minutes: number) {
    const info = resolvePhase(minutes);
    const formatted = formatMinutes(minutes);
    const isNight = info.phase === 'night';

    odo.setValue(formatted);
    slider.setAttribute('aria-valuetext', `${formatted}，${info.label}`);

    // 点亮已经经过的星轨密度柱
    const ratio = Math.max(0, Math.min(1, (minutes - 330) / (1320 - 330)));
    const passedCount = Math.round(ratio * barEls.length);
    barEls.forEach((bar, i) => bar.classList.toggle('is-passed', i <= passedCount));

    if (currentPhase !== info.phase) {
      currentPhase = info.phase;
      hero.dataset.phase = info.phase;
      phaseLabel.textContent = `${info.label} · ${info.moodNote}`;
      orbitIcon.setAttribute('href', isNight ? '#dc-icon-moon' : '#dc-icon-sun');
      syncArtMeta(info.phase);
      onPhaseChange?.(info.phase);

      // 按需加载对应时段原画（基于文档 baseURI 生成准确地址，兼容 Vite 子路径构建）
      const targetSky = skies.find((s) => s.dataset.sky === info.wallpaper);
      if (targetSky && !targetSky.style.backgroundImage) {
        targetSky.style.backgroundImage = `url("${new URL(`./art/${info.wallpaper}.webp`, document.baseURI).href}")`;
        targetSky.dataset.ready = '';
      }

      // 切换液态玻璃深浅适应
      orbitDock.classList.toggle('dc-glass--dark', isNight);
      topbar.classList.toggle('is-dark', isNight && !topbar.classList.contains('is-scrolled'));

      stops.forEach((btn) => {
        btn.setAttribute('aria-pressed', String(Number(btn.dataset.orbitMinute) === info.minutes));
      });

      atmosphere.setMode(info.phase);
    }

    // 合并同帧的手机增量更新（不重建 frame.innerHTML）
    if (!rafTime) {
      rafTime = requestAnimationFrame(() => {
        rafTime = 0;
        const val = slider.valueAsNumber;
        const p = resolvePhase(val);
        phoneCtrl.update({
          minutes: val,
          wallpaper: p.wallpaper,
          theme: p.theme
        });
      });
    }
  }

  function setMinutes(val: number) {
    slider.value = String(val);
    applyTime(val);
  }

  slider.addEventListener('input', () => applyTime(slider.valueAsNumber));
  stops.forEach((btn) => btn.addEventListener('click', () => setMinutes(Number(btn.dataset.orbitMinute))));
  pixelBtn.addEventListener('click', onOpenPixelCampus);

  // 新组件 1：顶部时空胶囊点击循环切换 5 时段
  phaseChip?.addEventListener('click', () => {
    const idx = TIME_PHASES.findIndex((p) => p.phase === currentPhase);
    const next = TIME_PHASES[(idx + 1) % TIME_PHASES.length];
    soundEngine.playSwitch();
    setMinutes(next.minutes);
  });

  // 手绘日月星芒涂鸦点击在清晨与星夜之间切换
  celestialBtn?.addEventListener('click', () => {
    soundEngine.playSwitch();
    const goNight = currentPhase !== 'night';
    setMinutes(goNight ? 1260 : 470);
    if (!reduced) {
      celestialBtn.classList.remove('is-spinning');
      void celestialBtn.offsetWidth;
      celestialBtn.classList.add('is-spinning');
    }
  });

  // 新组件 2：互动「此刻日程便签」点击翻面看留白一格（同步切换右侧徽标文案）
  noteCard?.addEventListener('click', () => {
    const next = noteCard.classList.toggle('is-life-side');
    noteCard.setAttribute('aria-pressed', String(next));
    noteCard.dataset.pointerLabel = next ? '翻回日程' : '翻面看留白';
    if (noteBadge) {
      const meta = PHASE_ART_META[currentPhase] ?? PHASE_ART_META.morning;
      noteBadge.textContent = next ? '留给生活' : meta.badge;
    }
    soundEngine.playFlip();
  });

  // 订阅全站亮暗主题，自动同步首屏昼夜光线（仍可自由拖动下方星轨）
  const offSiteTheme = onSiteThemeChange((theme) => {
    setMinutes(theme === 'dark' ? 1260 : 470);
  });

  // 点击首屏空白天空：星夜召唤流星 + 星光绽放，白天绽放光尘/花瓣微爆
  hero.addEventListener('click', (e) => {
    const target = e.target as HTMLElement;
    if (
      target.closest(
        'a, button, input, .dc-orbit-dock, .dc-hero__device-wrap, .dc-hero__eyebrow, .dc-hero__note-strip, .dc-hero__celestial, .dc-hero__slot-word'
      )
    ) {
      return;
    }
    if (currentPhase === 'night') {
      atmosphere.spawnMeteor(e.clientX, e.clientY);
    }
    atmosphere.spawnBurst(e.clientX, e.clientY);
  });

  // ==================== 60fps 阻尼 2.5D 景深视差 & 掌心 3D 连续倾角 & 光学流光 ====================
  let targetHx = 0;
  let targetHy = 0;
  let curHx = 0;
  let curHy = 0;

  let phoneHoverTarget = 0;
  let hoverBlend = 0;
  let phoneLx = 0;
  let phoneLy = 0;
  let curRy = -5;
  let curRx = 2;
  let curTx = 0;
  let curTy = 0;
  let curSc = 1;

  let pRaf = 0;
  let pLastTs = 0;

  const ensureParallaxLoop = () => {
    if (!pRaf && !reduced) {
      pLastTs = 0;
      pRaf = requestAnimationFrame(stepParallax);
    }
  };

  const stepParallax = (ts: number) => {
    const dt = pLastTs ? Math.min(0.05, (ts - pLastTs) / 1000) : 1 / 60;
    pLastTs = ts;
    const kScene = 1 - Math.exp(-9 * dt);
    const kBlend = 1 - Math.exp(-8.5 * dt);
    const kPhone = 1 - Math.exp(-11 * dt);

    curHx += (targetHx - curHx) * kScene;
    curHy += (targetHy - curHy) * kScene;
    hero.style.setProperty('--hx', curHx.toFixed(4));
    hero.style.setProperty('--hy', curHy.toFixed(4));

    hoverBlend += (phoneHoverTarget - hoverBlend) * kBlend;
    const invBlend = 1 - hoverBlend;

    // 环境微倾姿态 vs 掌心局部跟随姿态（连续权重融合，跨入边缘零跳变）
    const ambRy = curHx * 11 - 5;
    const ambRx = curHy * -8 + 2;
    const ambTx = curHx * 10;
    const ambTy = curHy * 8;
    const ambSc = 1;

    const palmRy = phoneLx * 22;
    const palmRx = -phoneLy * 18;
    const palmTx = phoneLx * 14;
    const palmTy = phoneLy * 10 - 5;
    const palmSc = 1.028;

    const tRy = ambRy * invBlend + palmRy * hoverBlend;
    const tRx = ambRx * invBlend + palmRx * hoverBlend;
    const tTx = ambTx * invBlend + palmTx * hoverBlend;
    const tTy = ambTy * invBlend + palmTy * hoverBlend;
    const tSc = ambSc * invBlend + palmSc * hoverBlend;

    curRy += (tRy - curRy) * kPhone;
    curRx += (tRx - curRx) * kPhone;
    curTx += (tTx - curTx) * kPhone;
    curTy += (tTy - curTy) * kPhone;
    curSc += (tSc - curSc) * kPhone;

    // 反向投影随倾角自然游移
    const shx = -curRy * 0.85 - 4;
    const shy = curRx * 0.9 + 20 + hoverBlend * 6;
    const sha = 0.18 + hoverBlend * 0.09;

    phoneHost.style.setProperty('--phone-ry', `${curRy.toFixed(2)}deg`);
    phoneHost.style.setProperty('--phone-rx', `${curRx.toFixed(2)}deg`);
    phoneHost.style.setProperty('--phone-tx', `${curTx.toFixed(2)}px`);
    phoneHost.style.setProperty('--phone-ty', `${curTy.toFixed(2)}px`);
    phoneHost.style.setProperty('--phone-sc', curSc.toFixed(4));
    phoneHost.style.setProperty('--phone-shx', `${shx.toFixed(1)}px`);
    phoneHost.style.setProperty('--phone-shy', `${shy.toFixed(1)}px`);
    phoneHost.style.setProperty('--phone-sha', sha.toFixed(3));

    const moving =
      Math.abs(targetHx - curHx) > 0.0012 ||
      Math.abs(targetHy - curHy) > 0.0012 ||
      Math.abs(phoneHoverTarget - hoverBlend) > 0.002 ||
      Math.abs(tRy - curRy) > 0.03 ||
      Math.abs(tRx - curRx) > 0.03 ||
      Math.abs(tTx - curTx) > 0.05 ||
      Math.abs(tTy - curTy) > 0.05 ||
      Math.abs(tSc - curSc) > 0.0004;

    if (moving) {
      pRaf = requestAnimationFrame(stepParallax);
    } else {
      curHx = targetHx;
      curHy = targetHy;
      hoverBlend = phoneHoverTarget;
      curRy = tRy;
      curRx = tRx;
      curTx = tTx;
      curTy = tTy;
      curSc = tSc;
      pRaf = 0;
      pLastTs = 0;
    }
  };

  const onPointerMove = (e: PointerEvent) => {
    if (e.pointerType !== 'mouse' || reduced) return;
    const r = hero.getBoundingClientRect();
    targetHx = (e.clientX - r.left) / r.width - 0.5;
    targetHy = (e.clientY - r.top) / r.height - 0.5;
    ensureParallaxLoop();
  };
  const onPointerLeave = () => {
    targetHx = 0;
    targetHy = 0;
    phoneHoverTarget = 0;
    phoneHost.style.setProperty('--glare-o', '0');
    ensureParallaxLoop();
  };

  // 右侧 3D 手机掌心倾角 + 双层光学斜向流光追踪
  const onPhoneEnter = (e: PointerEvent) => {
    if (e.pointerType !== 'mouse' || reduced) return;
    phoneHoverTarget = 1;
    phoneHost.style.setProperty('--glare-o', '1');
    ensureParallaxLoop();
  };
  const onPhoneMove = (e: PointerEvent) => {
    if (e.pointerType !== 'mouse' || reduced || !phoneWrap) return;
    const r = phoneWrap.getBoundingClientRect();
    const nx = Math.max(-0.5, Math.min(0.5, (e.clientX - r.left) / Math.max(1, r.width) - 0.5));
    const ny = Math.max(-0.5, Math.min(0.5, (e.clientY - r.top) / Math.max(1, r.height) - 0.5));
    phoneHoverTarget = 1;
    phoneLx = nx;
    phoneLy = ny;

    const gx = (nx + 0.5) * 100;
    const gy = (ny + 0.5) * 100;
    const shift = 15 + (nx * 0.65 + ny * 0.35 + 0.5) * 70;
    phoneHost.style.setProperty('--glare-x', `${gx.toFixed(1)}%`);
    phoneHost.style.setProperty('--glare-y', `${gy.toFixed(1)}%`);
    phoneHost.style.setProperty('--glare-shift', `${shift.toFixed(1)}%`);
    phoneHost.style.setProperty('--glare-o', '1');
    ensureParallaxLoop();
  };
  const onPhoneLeave = () => {
    phoneHoverTarget = 0;
    phoneHost.style.setProperty('--glare-o', '0');
    ensureParallaxLoop();
  };
  phoneWrap?.addEventListener('pointerenter', onPhoneEnter, { passive: true });
  phoneWrap?.addEventListener('pointermove', onPhoneMove, { passive: true });
  phoneWrap?.addEventListener('pointerleave', onPhoneLeave, { passive: true });

  // 屏内课程块点击弹性反馈
  const onPhoneClick = (e: MouseEvent) => {
    const course = (e.target as HTMLElement | null)?.closest?.('.dp-course') as HTMLElement | null;
    if (!course || !phoneHost.contains(course)) return;
    soundEngine.playTick();
    if (!reduced) {
      course.classList.remove('is-tapped');
      void course.offsetWidth;
      course.classList.add('is-tapped');
      window.setTimeout(() => course.classList.remove('is-tapped'), 360);
    }
  };
  phoneHost.addEventListener('click', onPhoneClick);

  // ==================== 主标题字符波浪悬停（Headline Kinetic Wave） ====================
  const onTitleMove = (e: PointerEvent) => {
    if (e.pointerType !== 'mouse' || reduced) return;
    if ((e.target as HTMLElement)?.closest('.dc-hero__celestial')) return;
    const mx = e.clientX;
    const my = e.clientY;
    glyphs.forEach((g) => {
      const r = g.getBoundingClientRect();
      const cx = r.left + r.width * 0.5;
      const cy = r.top + r.height * 0.5;
      const dx = mx - cx;
      const dy = my - cy;
      const dist = Math.hypot(dx, dy * 1.15);
      const influence = Math.exp(-(dist * dist) / (2 * 96 * 96));
      if (influence > 0.03) {
        const lift = -8.5 * influence;
        const rot = Math.max(-4.5, Math.min(4.5, (-dx / 38) * influence));
        const sc = 1 + 0.055 * influence;
        g.style.transform = `translate3d(0, ${lift.toFixed(2)}px, 0) rotate(${rot.toFixed(2)}deg) scale(${sc.toFixed(3)})`;
      } else {
        g.style.transform = '';
      }
    });
  };
  const onTitleLeave = () => {
    glyphs.forEach((g) => {
      g.style.transform = '';
    });
  };
  heroTitle.addEventListener('pointermove', onTitleMove, { passive: true });
  heroTitle.addEventListener('pointerleave', onTitleLeave, { passive: true });

  hero.addEventListener('pointermove', onPointerMove, { passive: true });
  hero.addEventListener('pointerleave', onPointerLeave, { passive: true });

  // 顶栏浮岛：严格 52px 等高 · 60fps 阻尼追踪滚动进度 · 底色桥逐帧贴合三组胶囊真实外包络
  const dockEl = document.getElementById('dc-topbar-dock') as HTMLElement;
  const bridgeEl = document.getElementById('dc-topbar-bridge') as HTMLElement;
  const brandEl = topbar.querySelector<HTMLElement>('.dc-brand') as HTMLElement;
  const rightGroup = topbar.querySelector<HTMLElement>('.dc-topbar__right') as HTMLElement;

  let m = {
    brandLeft: 0,
    brandW: 0,
    navLeft: 0,
    navW: 0,
    rightLeft: 0,
    rightW: 0,
    brandMergeDx: 0,
    navMergeDx: 0,
    rightMergeDx: 0
  };

  /** 仅在初始化、字体加载完成和 resize 时读取几何（滚动期间零 layout read） */
  const measureTopbar = () => {
    const prevBrand = brandEl.style.transform;
    const prevNav = navPill.style.transform;
    const prevRight = rightGroup.style.transform;
    brandEl.style.transform = '';
    navPill.style.transform = '';
    rightGroup.style.transform = '';

    const dockW = dockEl.clientWidth;
    const brandLeft = brandEl.offsetLeft;
    const brandW = brandEl.offsetWidth;
    const navLeft = navPill.offsetLeft;
    const navW = navPill.offsetWidth;
    const rightLeft = rightGroup.offsetLeft;
    const rightW = rightGroup.offsetWidth;

    const hasNav = navW > 0;
    const totalW = hasNav ? brandW + navW + rightW : brandW + rightW;
    // 无聚拢余量时放弃居中偏移，防止窄屏或横竖屏切换瞬间将右侧按钮推离视口
    if (totalW >= dockW - 6) {
      m = {
        brandLeft,
        brandW,
        navLeft,
        navW,
        rightLeft,
        rightW,
        brandMergeDx: 0,
        navMergeDx: 0,
        rightMergeDx: 0
      };
    } else {
      const startX = Math.max(0, (dockW - totalW) / 2);
      m = {
        brandLeft,
        brandW,
        navLeft,
        navW,
        rightLeft,
        rightW,
        brandMergeDx: startX - brandLeft,
        navMergeDx: hasNav ? startX + brandW - navLeft : 0,
        rightMergeDx: hasNav ? startX + brandW + navW - rightLeft : startX + brandW - rightLeft
      };
    }

    brandEl.style.transform = prevBrand;
    navPill.style.transform = prevNav;
    rightGroup.style.transform = prevRight;
  };

  let targetP = Math.max(0, Math.min(1, window.scrollY / 110));
  let visualP = targetP;
  let topbarRaf = 0;
  let lastTs = 0;
  let isScrolledFlag: boolean | null = null;

  /** 按归一化进度 p ∈ [0, 1] 更新位置、外包络底色桥长度与互补透明度 */
  const renderTopbar = (p: number) => {
    const clamped = Math.max(0, Math.min(1, p));
    const e = clamped < 0.5 ? 2 * clamped * clamped : 1 - Math.pow(-2 * clamped + 2, 2) / 2;
    const inv = 1 - e;

    brandEl.style.transform = `translate3d(${(m.brandMergeDx * inv).toFixed(2)}px, 0, 0)`;
    if (m.navW > 0) {
      navPill.style.transform = `translate3d(${(m.navMergeDx * inv).toFixed(2)}px, 0, 0)`;
    } else {
      navPill.style.transform = '';
    }
    rightGroup.style.transform = `translate3d(${(m.rightMergeDx * inv).toFixed(2)}px, 0, 0)`;

    const curLeft = m.brandLeft + m.brandMergeDx * inv;
    const curRight = m.rightLeft + m.rightW + m.rightMergeDx * inv;
    const curW = Math.max(0, curRight - curLeft);
    bridgeEl.style.transform = `translate3d(${curLeft.toFixed(2)}px, 0, 0)`;
    bridgeEl.style.width = `${curW.toFixed(2)}px`;

    // 细分隔线在展开前 24% 淡出；底色桥与三枚独立磨砂底色在 0.16..0.60 互补无缝交接
    const sepOp = Math.max(0, 1 - e / 0.24) * 0.18;
    const handoff = Math.max(0, Math.min(1, (e - 0.16) / 0.44));
    const bridgeOp = 1 - handoff;
    const pillOp = handoff;

    topbar.style.setProperty('--tb-sep-op', sepOp.toFixed(3));
    topbar.style.setProperty('--tb-bridge-op', bridgeOp.toFixed(3));
    topbar.style.setProperty('--tb-pill-op', pillOp.toFixed(3));
    topbar.style.transform = `translate3d(0, ${(-4 * e).toFixed(2)}px, 0)`;

    const scrolled = clamped > 0.5;
    if (scrolled !== isScrolledFlag) {
      isScrolledFlag = scrolled;
      topbar.classList.toggle('is-scrolled', scrolled);
      topbar.classList.toggle('is-dark', !scrolled && currentPhase === 'night');
    }
  };

  const stepTopbar = (ts: number) => {
    const dt = lastTs ? Math.min(0.05, (ts - lastTs) / 1000) : 1 / 60;
    lastTs = ts;
    const factor = 1 - Math.exp(-16 * dt);
    visualP += (targetP - visualP) * factor;
    if (Math.abs(targetP - visualP) < 0.0012) {
      visualP = targetP;
      renderTopbar(visualP);
      topbarRaf = 0;
      lastTs = 0;
      return;
    }
    renderTopbar(visualP);
    topbarRaf = requestAnimationFrame(stepTopbar);
  };

  const onScroll = () => {
    targetP = Math.max(0, Math.min(1, window.scrollY / 110));
    if (reduced) {
      visualP = targetP;
      renderTopbar(visualP);
      return;
    }
    if (!topbarRaf) {
      lastTs = 0;
      topbarRaf = requestAnimationFrame(stepTopbar);
    }
  };

  // 移动端浮岛导航抽屉（<= 760px 启用）
  const mobileMenuBtn = document.getElementById('dc-mobile-menu-btn') as HTMLButtonElement | null;
  const mobileNav = document.getElementById('dc-mobile-nav') as HTMLElement | null;
  let mobileMenuOpen = false;
  let mobileMenuCloseTimer = 0;

  const setMobileMenu = (next: boolean, withSound = false) => {
    if (!mobileMenuBtn || !mobileNav || mobileMenuOpen === next) return;
    mobileMenuOpen = next;
    window.clearTimeout(mobileMenuCloseTimer);
    mobileMenuBtn.setAttribute('aria-expanded', String(next));
    mobileMenuBtn.setAttribute('aria-label', next ? '关闭章节导航' : '打开章节导航');
    topbar.classList.toggle('is-menu-open', next);
    if (next) {
      mobileNav.hidden = false;
      requestAnimationFrame(() => {
        if (mobileMenuOpen) mobileNav.classList.add('is-open');
      });
    } else {
      mobileNav.classList.remove('is-open');
      mobileMenuCloseTimer = window.setTimeout(() => {
        if (!mobileMenuOpen) mobileNav.hidden = true;
      }, 220);
    }
    if (withSound) soundEngine.playSwitch();
  };

  mobileMenuBtn?.addEventListener('click', (e) => {
    e.stopPropagation();
    setMobileMenu(!mobileMenuOpen, true);
  });

  mobileNav?.querySelectorAll('a').forEach((link) => {
    link.addEventListener('click', () => setMobileMenu(false, false));
  });

  const onDocClickMenu = (e: MouseEvent) => {
    if (!mobileMenuOpen) return;
    const t = e.target as Node | null;
    if (t && (mobileNav?.contains(t) || mobileMenuBtn?.contains(t))) return;
    setMobileMenu(false, false);
  };

  const onMenuKeydown = (e: KeyboardEvent) => {
    if (e.key === 'Escape' && mobileMenuOpen) {
      setMobileMenu(false, false);
      mobileMenuBtn?.focus();
    }
  };

  const onScrollCloseMenu = () => {
    if (mobileMenuOpen && Math.abs(window.scrollY - lastMenuScrollY) > 36) {
      setMobileMenu(false, false);
    }
  };
  let lastMenuScrollY = window.scrollY;
  mobileMenuBtn?.addEventListener('click', () => {
    lastMenuScrollY = window.scrollY;
  });

  const onResizeTopbar = () => {
    if (window.innerWidth > 760 && mobileMenuOpen) setMobileMenu(false, false);
    measureTopbar();
    renderTopbar(visualP);
  };

  const onOrientationChange = () => {
    requestAnimationFrame(() => {
      measureTopbar();
      renderTopbar(visualP);
    });
  };

  measureTopbar();
  renderTopbar(visualP);
  document.fonts?.ready?.then(() => {
    measureTopbar();
    renderTopbar(visualP);
  });

  document.addEventListener('click', onDocClickMenu);
  window.addEventListener('keydown', onMenuKeydown);
  window.addEventListener('scroll', onScroll, { passive: true });
  window.addEventListener('scroll', onScrollCloseMenu, { passive: true });
  window.addEventListener('resize', onResizeTopbar, { passive: true });
  window.addEventListener('orientationchange', onOrientationChange, { passive: true });

  // 按持久化全站主题初始化首屏时段（暗色为星夜 21:00，浅色为清晨 07:50）
  const initialMinutes = getSiteTheme() === 'dark' ? 1260 : TIME_PHASES[1].minutes;
  slider.value = String(initialMinutes);
  applyTime(initialMinutes);

  return {
    openPixelCampus: onOpenPixelCampus,
    destroy() {
      offSiteTheme();
      if (rafTime) cancelAnimationFrame(rafTime);
      if (pRaf) cancelAnimationFrame(pRaf);
      if (topbarRaf) cancelAnimationFrame(topbarRaf);
      window.clearTimeout(mobileMenuCloseTimer);
      hero.removeEventListener('pointermove', onPointerMove);
      hero.removeEventListener('pointerleave', onPointerLeave);
      phoneWrap?.removeEventListener('pointerenter', onPhoneEnter);
      phoneWrap?.removeEventListener('pointermove', onPhoneMove);
      phoneWrap?.removeEventListener('pointerleave', onPhoneLeave);
      phoneHost.removeEventListener('click', onPhoneClick);
      heroTitle.removeEventListener('pointermove', onTitleMove);
      heroTitle.removeEventListener('pointerleave', onTitleLeave);
      document.removeEventListener('click', onDocClickMenu);
      window.removeEventListener('keydown', onMenuKeydown);
      window.removeEventListener('scroll', onScroll);
      window.removeEventListener('scroll', onScrollCloseMenu);
      window.removeEventListener('resize', onResizeTopbar);
      window.removeEventListener('orientationchange', onOrientationChange);
      atmosphere.destroy();
      phoneCtrl.destroy();
    }
  };
}
