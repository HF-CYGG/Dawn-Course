import { formatMinutes } from '../data/campus';
import { burstConfetti, mountOdometer, wireSegmentedThumb } from '../effects/microInteractions';
import { getSiteTheme, onSiteThemeChange } from '../effects/siteTheme';
import { soundEngine } from '../effects/soundEngine';
import { mountDawnPhone } from '../phone/phone';

interface DayPreview {
  label: string;
  date: string;
  firstStart: number | null;
  isEarly: boolean;
}

const WEEK_PREVIEW: readonly DayPreview[] = [
  { label: '周三', date: '10/28', firstStart: 480, isEarly: true },
  { label: '周四', date: '10/29', firstStart: 480, isEarly: true },
  { label: '周五', date: '10/30', firstStart: 600, isEarly: false },
  { label: '周六', date: '10/31', firstStart: 840, isEarly: false },
  { label: '周日', date: '11/1', firstStart: null, isEarly: false },
  { label: '周一', date: '11/2', firstStart: 480, isEarly: true },
  { label: '周二', date: '11/3', firstStart: 600, isEarly: false }
];

/**
 * 第一章重塑（图 1）：
 * - 极细 2px Hairline 精密游标刻度轨 + 早八倒计时弹性时间带（起床洗漱/早餐/出门）
 * - 3D 立体翻牌日历卡（带发光铃铛圆点，背面「免打扰」印章）
 * - 磁性弹性连线调课台（拖动时绘制实时 SVG 贝塞尔橡皮筋轨迹线 + 几何星环扩散 + 微纸屑）
 */
export function mountTimetableStage(onTriggerGravity: () => void): { destroy(): void } {
  const phoneHost = document.getElementById('dc-stage-phone') as HTMLElement;
  const widgetHost = document.getElementById('dc-widget-mini') as HTMLElement;
  const segHost = document.getElementById('dc-alarm-seg') as HTMLElement;
  const segButtons = Array.from(segHost.querySelectorAll<HTMLButtonElement>('[data-alarm-mode]'));
  const clockEl = document.getElementById('dc-alarm-value') as HTMLElement;
  const leadInput = document.getElementById('dc-alarm-lead') as HTMLInputElement;
  const leadReadout = document.getElementById('dc-alarm-lead-val') as HTMLElement | null;
  const railFill = document.getElementById('dc-alarm-rail-fill') as HTMLElement | null;
  const bubble = document.getElementById('dc-alarm-bubble') as HTMLElement;
  const daysHost = document.getElementById('dc-flip-days') as HTMLElement;
  const timelineSegWash = document.getElementById('dc-tl-wash') as HTMLElement | null;
  const timelineSegEat = document.getElementById('dc-tl-eat') as HTMLElement | null;
  const timelineSegWalk = document.getElementById('dc-tl-walk') as HTMLElement | null;

  const board = document.getElementById('dc-drag-board') as HTMLElement;
  const dragWire = document.getElementById('dc-drag-wire') as unknown as SVGPathElement | null;
  const dragOriginDot = document.getElementById('dc-drag-origin-dot') as unknown as SVGCircleElement | null;
  const labCard = document.getElementById('dc-drag-lab') as HTMLElement;
  const wedSlot = document.getElementById('dc-slot-wed') as HTMLElement;
  const thuSlot = document.getElementById('dc-slot-thu') as HTMLElement;
  const dragStatus = document.getElementById('dc-drag-status') as HTMLElement;
  const undoBtn = document.getElementById('dc-drag-undo') as HTMLButtonElement;
  const gravityBtn = document.getElementById('dc-gravity-trigger') as HTMLButtonElement;

  const initialTheme = getSiteTheme();
  const stagePhone = mountDawnPhone(phoneHost, {
    view: 'week',
    theme: initialTheme,
    wallpaper: initialTheme === 'dark' ? 'night' : 'morning',
    minutes: 560,
    interactive: true
  });

  const miniWidget = mountDawnPhone(widgetHost, {
    view: 'widget',
    theme: initialTheme,
    wallpaper: initialTheme === 'dark' ? 'night' : 'morning',
    minutes: 500,
    interactive: true
  });

  // 订阅全站亮暗主题，实时同步右侧真机与桌面小组件
  const offSiteTheme = onSiteThemeChange((theme) => {
    stagePhone.update({ theme, wallpaper: theme === 'dark' ? 'night' : 'morning' });
    miniWidget.update({ theme, wallpaper: theme === 'dark' ? 'night' : 'morning' });
  });

  const alarmOdo = mountOdometer(clockEl, '07:30');
  const syncAlarmThumb = wireSegmentedThumb(segHost);

  let mode: 'early' | 'first' = 'early';
  const skipped = new Set<number>();

  function renderAlarmDays() {
    const lead = Number(leadInput.value);
    daysHost.innerHTML = '';
    WEEK_PREVIEW.forEach((d, idx) => {
      const enabled = d.firstStart !== null && (mode === 'first' || d.isEarly);
      const isSkipped = skipped.has(idx);
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'dc-flip-day' + (enabled ? ' is-armed' : '') + (isSkipped ? ' is-skipped' : '');
      btn.disabled = !enabled;
      btn.setAttribute('aria-pressed', String(isSkipped));
      const wake = d.firstStart !== null ? formatMinutes(d.firstStart - lead) : '无课';
      btn.innerHTML = `<span class="dc-flip-face dc-flip-front">
          ${enabled ? '<i class="dc-bell-dot" aria-hidden="true"></i>' : ''}
          <strong>${d.label}</strong>
          <small>${d.date}</small>
          <span class="dc-tnum">${enabled ? wake : '休息'}</span>
        </span>
        <span class="dc-flip-face dc-flip-back" aria-hidden="true">
          <strong>${d.label}</strong>
          <span class="dc-flip-stamp">免打扰</span>
        </span>`;
      btn.addEventListener('click', () => {
        if (!enabled) return;
        if (skipped.has(idx)) skipped.delete(idx);
        else skipped.add(idx);
        soundEngine.playFlip();
        renderAlarmDays();
      });
      daysHost.append(btn);
    });
  }

  function updateMorningTimeline(lead: number) {
    if (!timelineSegWash || !timelineSegEat || !timelineSegWalk) return;
    // 按提前分钟数动态分配三段比例；<= 10 分钟时挤扁早餐段并弹走
    const max = Math.max(1, lead);
    let wash = 0;
    let eat = 0;
    let walk = 0;
    if (lead <= 10) {
      wash = Math.max(2, lead * 0.45);
      eat = 0;
      walk = Math.max(2, max - wash);
    } else if (lead <= 25) {
      wash = 8;
      eat = Math.max(3, lead - 16);
      walk = 8;
    } else {
      wash = Math.min(20, lead * 0.28);
      eat = Math.min(40, lead * 0.42);
      walk = Math.max(8, lead - wash - eat);
    }
    const total = Math.max(1, wash + eat + walk);
    timelineSegWash.style.flexGrow = String((wash / total) * 100);
    timelineSegEat.style.flexGrow = String((eat / total) * 100);
    timelineSegWalk.style.flexGrow = String((walk / total) * 100);
    timelineSegEat.classList.toggle('is-squeezed', eat === 0);
  }

  function updateAlarm(withSound = false) {
    const lead = Number(leadInput.value);
    const pct = (lead / Number(leadInput.max || 120)) * 100;
    if (railFill) railFill.style.width = `${pct.toFixed(1)}%`;
    if (leadReadout) leadReadout.textContent = `${lead} min`;
    alarmOdo.setValue(formatMinutes(480 - lead));
    updateMorningTimeline(lead);

    if (lead <= 10) {
      bubble.textContent = `提前 ${lead} 分钟 · 极限刷牙冲刺！`;
      bubble.classList.add('is-rush');
    } else if (lead <= 25) {
      bubble.textContent = `提前 ${lead} 分钟 · 刚好踩点进教室`;
      bubble.classList.remove('is-rush');
    } else if (lead >= 90) {
      bubble.textContent = `提前 ${lead} 分钟 · 还能顺便跑个晨跑`;
      bubble.classList.remove('is-rush');
    } else {
      bubble.textContent = `提前 ${lead} 分钟 · 留出吃早餐的余量`;
      bubble.classList.remove('is-rush');
    }
    if (withSound) soundEngine.playTick();
    renderAlarmDays();
  }

  segButtons.forEach((btn) => {
    btn.addEventListener('click', () => {
      mode = btn.dataset.alarmMode === 'first' ? 'first' : 'early';
      segButtons.forEach((b) => b.setAttribute('aria-pressed', String(b === btn)));
      syncAlarmThumb();
      soundEngine.playSwitch();
      updateAlarm(false);
    });
  });

  leadInput.addEventListener('input', () => updateAlarm(true));
  updateAlarm(false);

  // ==================== 磁性弹性连线调课台 ====================
  let moved = false;
  let dragging = false;
  let startX = 0;
  let startY = 0;
  let lastX = 0;
  let originRect: DOMRect | null = null;

  function updateWire(clientX: number, clientY: number) {
    if (!dragWire || !dragOriginDot || !originRect) return;
    const br = board.getBoundingClientRect();
    const ox = originRect.left + originRect.width / 2 - br.left;
    const oy = originRect.top + originRect.height / 2 - br.top;
    const cx = clientX - br.left;
    const cy = clientY - br.top;
    const midX = (ox + cx) / 2;
    const sag = Math.min(48, Math.hypot(cx - ox, cy - oy) * 0.24);
    dragWire.setAttribute('d', `M ${ox.toFixed(1)} ${oy.toFixed(1)} Q ${midX.toFixed(1)} ${((oy + cy) / 2 - sag).toFixed(1)} ${cx.toFixed(1)} ${cy.toFixed(1)}`);
    dragWire.style.opacity = '1';
    dragOriginDot.setAttribute('cx', ox.toFixed(1));
    dragOriginDot.setAttribute('cy', oy.toFixed(1));
    dragOriginDot.style.opacity = '1';
  }

  function clearWire() {
    if (dragWire) {
      dragWire.style.opacity = '0';
      dragWire.setAttribute('d', '');
    }
    if (dragOriginDot) dragOriginDot.style.opacity = '0';
  }

  function spawnRingBurst(target: HTMLElement) {
    if (window.matchMedia('(prefers-reduced-motion: reduce)').matches) return;
    const ring = document.createElement('span');
    ring.className = 'dc-snap-ring';
    target.append(ring);
    window.setTimeout(() => ring.remove(), 580);
  }

  function applyLabState(nextMoved: boolean, celebrate = false) {
    moved = nextMoved;
    if (moved) {
      thuSlot.innerHTML = '';
      thuSlot.append(labCard);
      wedSlot.innerHTML = '<span class="dc-slot-empty">周三 14:00<br>已空出</span>';
      dragStatus.textContent = '已调至本周四 14:00，下周仍在周三。';
      dragStatus.classList.add('is-updated');
      undoBtn.classList.add('is-visible');
      undoBtn.removeAttribute('aria-hidden');
      undoBtn.tabIndex = 0;
      if (celebrate) {
        spawnRingBurst(thuSlot);
        burstConfetti(labCard);
        soundEngine.playDrop();
      }
    } else {
      wedSlot.innerHTML = '';
      wedSlot.append(labCard);
      thuSlot.innerHTML = '<span class="dc-slot-empty">拖到这里<br>周四 14:00</span>';
      dragStatus.textContent = '抓起「大学物理实验」拖向周四空格，或直接点击移动。';
      dragStatus.classList.remove('is-updated');
      undoBtn.classList.remove('is-visible');
      undoBtn.setAttribute('aria-hidden', 'true');
      undoBtn.tabIndex = -1;
    }
    stagePhone.setLabMoved(moved);
  }

  const onPointerDown = (e: PointerEvent) => {
    dragging = true;
    startX = e.clientX;
    startY = e.clientY;
    lastX = e.clientX;
    originRect = (moved ? thuSlot : wedSlot).getBoundingClientRect();
    labCard.classList.add('is-dragging');
    labCard.setPointerCapture(e.pointerId);
    updateWire(e.clientX, e.clientY);
  };

  const onPointerMove = (e: PointerEvent) => {
    if (!dragging) return;
    const dx = e.clientX - startX;
    const dy = e.clientY - startY;
    const velX = e.clientX - lastX;
    lastX = e.clientX;
    const tilt = Math.max(-14, Math.min(14, velX * 1.4));
    labCard.style.transform = `translate3d(${dx.toFixed(1)}px, ${dy.toFixed(1)}px, 0) rotate(${tilt.toFixed(1)}deg) scale(1.05)`;
    updateWire(e.clientX, e.clientY);

    const targetRect = (moved ? wedSlot : thuSlot).getBoundingClientRect();
    const inside =
      e.clientX >= targetRect.left - 24 &&
      e.clientX <= targetRect.right + 24 &&
      e.clientY >= targetRect.top - 24 &&
      e.clientY <= targetRect.bottom + 24;
    wedSlot.classList.toggle('is-target', moved && inside);
    thuSlot.classList.toggle('is-target', !moved && inside);
  };

  const onPointerUp = (e: PointerEvent) => {
    if (!dragging) return;
    dragging = false;
    labCard.classList.remove('is-dragging');
    labCard.style.transform = '';
    clearWire();
    const dist = Math.hypot(e.clientX - startX, e.clientY - startY);
    const targetRect = (moved ? wedSlot : thuSlot).getBoundingClientRect();
    const inside =
      e.clientX >= targetRect.left - 28 &&
      e.clientX <= targetRect.right + 28 &&
      e.clientY >= targetRect.top - 28 &&
      e.clientY <= targetRect.bottom + 28;
    wedSlot.classList.remove('is-target');
    thuSlot.classList.remove('is-target');

    if (inside || dist < 6) {
      applyLabState(!moved, !moved);
      if (moved) return;
      soundEngine.playFlip();
    }
  };

  labCard.addEventListener('pointerdown', onPointerDown);
  labCard.addEventListener('pointermove', onPointerMove);
  labCard.addEventListener('pointerup', onPointerUp);
  labCard.addEventListener('pointercancel', onPointerUp);
  labCard.addEventListener('keydown', (e) => {
    if (e.key === 'Enter' || e.key === ' ') {
      e.preventDefault();
      applyLabState(!moved, !moved);
    }
  });
  undoBtn.addEventListener('click', () => {
    soundEngine.playFlip();
    applyLabState(false, false);
  });
  gravityBtn.addEventListener('click', () => {
    soundEngine.playDrop();
    onTriggerGravity();
  });

  return {
    destroy() {
      offSiteTheme();
      stagePhone.destroy();
      miniWidget.destroy();
    }
  };
}
