/* 全站可复用物理微交互工具：
 * 1. Odometer 滚轮数字
 * 2. 弹簧分段滑块（Travel）
 * 3. 磁吸按钮（Magnetic CTA）
 * 4. Liquid Glass 镜面光泽指针跟随
 * 5. 调课成功微纸屑爆发（轻量 DOM 粒子，无需重依赖）
 */

export interface OdometerController {
  setValue(text: string): void;
}

/** 将时钟、时长或计数渲染为逐位垂直滚动的 Odometer 数字 */
export function mountOdometer(el: HTMLElement, initial: string): OdometerController {
  el.classList.add('dc-odo');
  el.setAttribute('aria-label', initial);
  let last = '';

  function build(text: string) {
    el.textContent = '';
    for (const ch of text) {
      if (/\d/.test(ch)) {
        const col = document.createElement('span');
        col.className = 'dc-odo__col';
        col.setAttribute('aria-hidden', 'true');
        const strip = document.createElement('span');
        strip.className = 'dc-odo__strip';
        strip.style.setProperty('--odo-d', ch);
        for (let d = 0; d <= 9; d++) {
          const span = document.createElement('span');
          span.textContent = String(d);
          strip.append(span);
        }
        col.append(strip);
        el.append(col);
      } else {
        const sep = document.createElement('span');
        sep.className = 'dc-odo__sep';
        sep.setAttribute('aria-hidden', 'true');
        sep.textContent = ch;
        el.append(sep);
      }
    }
  }

  function setValue(text: string) {
    if (text === last) return;
    el.setAttribute('aria-label', text);
    if (text.length !== last.length || [...text].some((c, i) => /\d/.test(c) !== /\d/.test(last[i] || ''))) {
      build(text);
    } else {
      const cols = el.querySelectorAll<HTMLElement>('.dc-odo__strip');
      let colIdx = 0;
      for (const ch of text) {
        if (/\d/.test(ch)) {
          cols[colIdx]?.style.setProperty('--odo-d', ch);
          colIdx++;
        }
      }
    }
    last = text;
  }

  setValue(initial);
  return { setValue };
}

/** 驱动弹簧分段控件（Travel）的底托胶囊跟随选中项，并维护溢出滑动渐隐提示与自动居中 */
export function wireSegmentedThumb(container: HTMLElement): () => void {
  let thumb = container.querySelector<HTMLElement>('.dc-seg__thumb');
  if (!thumb) {
    thumb = document.createElement('span');
    thumb.className = 'dc-seg__thumb';
    thumb.setAttribute('aria-hidden', 'true');
    container.prepend(thumb);
  }

  let lastActive: HTMLElement | null = null;

  const syncEdgeClasses = () => {
    const canScroll = container.scrollWidth > container.clientWidth + 2;
    container.classList.toggle('has-scroll-left', canScroll && container.scrollLeft > 4);
    container.classList.toggle(
      'has-scroll-right',
      canScroll && container.scrollLeft + container.clientWidth < container.scrollWidth - 4
    );
  };

  const centerActive = (active: HTMLElement) => {
    if (container.scrollWidth <= container.clientWidth + 2) return;
    const left = Math.max(0, active.offsetLeft - (container.clientWidth - active.offsetWidth) / 2);
    const reduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    container.scrollTo({ left, behavior: reduced ? 'auto' : 'smooth' });
  };

  const update = (scrollIntoView = false) => {
    const active = container.querySelector<HTMLElement>('[aria-pressed="true"], [aria-selected="true"]');
    if (!active || !thumb) {
      if (thumb) thumb.style.opacity = '0';
      syncEdgeClasses();
      return;
    }
    thumb.style.opacity = '1';
    thumb.style.setProperty('--seg-x', `${active.offsetLeft}px`);
    thumb.style.setProperty('--seg-w', `${active.offsetWidth}px`);
    if (scrollIntoView || (lastActive && lastActive !== active)) {
      centerActive(active);
    }
    lastActive = active;
    syncEdgeClasses();
  };

  requestAnimationFrame(() => update(false));
  window.addEventListener('resize', () => update(false), { passive: true });
  container.addEventListener('scroll', syncEdgeClasses, { passive: true });
  container.addEventListener('click', () => {
    requestAnimationFrame(() => update(true));
  });
  return () => update(false);
}

/** 仅桌面精细指针开启磁吸按钮微偏移 */
export function bindMagneticButtons(root: ParentNode = document): void {
  if (!window.matchMedia('(pointer: fine)').matches) return;
  if (window.matchMedia('(prefers-reduced-motion: reduce)').matches) return;

  root.querySelectorAll<HTMLElement>('[data-magnetic]').forEach((btn) => {
    btn.addEventListener('pointermove', (e) => {
      const r = btn.getBoundingClientRect();
      const x = ((e.clientX - r.left) / r.width - 0.5) * 12;
      const y = ((e.clientY - r.top) / r.height - 0.5) * 9;
      btn.style.transform = `translate3d(${x.toFixed(1)}px, ${y.toFixed(1)}px, 0)`;
    });
    btn.addEventListener('pointerleave', () => {
      btn.style.transform = '';
    });
  });
}

/** 仅桌面精细指针开启 Liquid Glass 镜面光泽追踪 */
export function bindGlassSheen(root: ParentNode = document): void {
  if (!window.matchMedia('(pointer: fine)').matches) return;
  if (window.matchMedia('(prefers-reduced-transparency: reduce)').matches) return;

  root.querySelectorAll<HTMLElement>('.dc-glass').forEach((panel) => {
    panel.addEventListener('pointermove', (e) => {
      const r = panel.getBoundingClientRect();
      panel.style.setProperty('--gx', `${(e.clientX - r.left).toFixed(0)}px`);
      panel.style.setProperty('--gy', `${(e.clientY - r.top).toFixed(0)}px`);
      panel.style.setProperty('--go', '1');
    });
    panel.addEventListener('pointerleave', () => {
      panel.style.setProperty('--go', '0');
    });
  });
}

/** 调课成功时的轻量彩色微纸屑爆发 */
export function burstConfetti(origin: HTMLElement): void {
  if (window.matchMedia('(prefers-reduced-motion: reduce)').matches) return;
  const r = origin.getBoundingClientRect();
  const cx = r.left + r.width / 2;
  const cy = r.top + r.height / 2;
  const palette = ['#3b82f6', '#f5b942', '#e86b8d', '#2ec4b6', '#7c6df0', '#fb8a55'];

  const layer = document.createElement('div');
  layer.style.cssText = 'position:fixed;inset:0;pointer-events:none;z-index:110;overflow:hidden;';
  document.body.append(layer);

  for (let i = 0; i < 24; i++) {
    const piece = document.createElement('span');
    const color = palette[i % palette.length];
    const angle = (Math.PI * 2 * i) / 24 + (Math.random() - 0.5) * 0.35;
    const dist = 62 + Math.random() * 98;
    const tx = Math.cos(angle) * dist;
    const ty = Math.sin(angle) * dist - 42;
    const rot = (Math.random() - 0.5) * 520;
    const w = 6 + Math.random() * 5;
    const h = 4 + Math.random() * 4;
    piece.style.cssText = `position:fixed;left:${cx}px;top:${cy}px;width:${w}px;height:${h}px;border-radius:2px;background:${color};`;
    layer.append(piece);
    piece.animate(
      [
        { transform: 'translate3d(-50%,-50%,0) rotate(0deg) scale(1)', opacity: 1 },
        { transform: `translate3d(calc(-50% + ${tx}px),calc(-50% + ${ty + 52}px),0) rotate(${rot}deg) scale(0.4)`, opacity: 0 }
      ],
      {
        duration: 720 + Math.random() * 260,
        easing: 'cubic-bezier(0.16, 0.84, 0.34, 1)',
        fill: 'forwards'
      }
    );
  }

  window.setTimeout(() => layer.remove(), 1100);
}

/* ==================== 弹窗双向平滑进出（告别原生 dialog 瞬间闪灭） ==================== */
const dialogClosing = new WeakSet<HTMLDialogElement>();

/** 打开带弹簧放大与遮罩淡入动画的原生 dialog */
export function openAnimatedDialog(dialog: HTMLDialogElement): void {
  dialogClosing.delete(dialog);
  if (window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
    dialog.dataset.state = 'open';
    if (!dialog.open) dialog.showModal();
    return;
  }
  dialog.dataset.state = 'opening';
  if (!dialog.open) dialog.showModal();
  requestAnimationFrame(() => {
    requestAnimationFrame(() => {
      if (!dialogClosing.has(dialog) && dialog.open) {
        dialog.dataset.state = 'open';
      }
    });
  });
}

/** 先播放缩回淡出动画，再真正关闭 dialog */
export function closeAnimatedDialog(dialog: HTMLDialogElement): void {
  if (!dialog.open || dialogClosing.has(dialog)) return;
  if (window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
    dialog.close();
    delete dialog.dataset.state;
    return;
  }
  dialogClosing.add(dialog);
  dialog.dataset.state = 'closing';
  window.setTimeout(() => {
    dialogClosing.delete(dialog);
    if (dialog.open) dialog.close();
    delete dialog.dataset.state;
  }, 220);
}

/** 为 dialog 统一绑定关闭按钮、遮罩点击与 Escape/cancel 的平滑退出 */
export function wireAnimatedDialog(dialog: HTMLDialogElement): void {
  dialog.addEventListener('cancel', (e) => {
    e.preventDefault();
    closeAnimatedDialog(dialog);
  });
  dialog.addEventListener('click', (e) => {
    if (e.target === dialog) closeAnimatedDialog(dialog);
  });
  dialog.querySelectorAll<HTMLButtonElement>('form[method="dialog"] button[type="submit"]').forEach((btn) => {
    btn.addEventListener('click', (e) => {
      e.preventDefault();
      closeAnimatedDialog(dialog);
    });
  });
}

/** 柔焦文本交替过渡（用于明信片标题、导入方式说明等原位切换） */
export function swapTextWithBlur(el: HTMLElement, nextText: string, delayMs = 80): void {
  if (el.textContent === nextText) return;
  if (window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
    el.textContent = nextText;
    return;
  }
  el.classList.add('is-swapping');
  window.setTimeout(() => {
    el.textContent = nextText;
    el.classList.remove('is-swapping');
  }, delayMs);
}
