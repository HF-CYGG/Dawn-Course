/* 放假模式 · 重力课表彩蛋（动态懒加载 matter-js，0 首屏包体积负担）：
 * 点击触发后才异步加载物理引擎，所有彩色课程块掉落堆叠，支持鼠标/手指任意抓取抛掷！
 */

interface CourseBlock {
  label: string;
  color: string;
  ink: string;
}

const COURSE_BLOCKS: readonly CourseBlock[] = [
  { label: '高等数学', color: '#cde4fd', ink: '#12315e' },
  { label: '工程力学', color: '#ffdccb', ink: '#5b2810' },
  { label: '物理实验', color: '#d4f0dc', ink: '#17472c' },
  { label: '程序设计', color: '#e5dbfa', ink: '#322060' },
  { label: '大学英语', color: '#ffedc0', ink: '#593d00' },
  { label: '设计导论', color: '#c8eee8', ink: '#124640' },
  { label: '线性代数', color: '#fbd8e4', ink: '#5c1a34' },
  { label: '电路基础', color: '#d8e4fb', ink: '#1a315e' },
  { label: '大学体育', color: '#dcf2d2', ink: '#224a18' },
  { label: '放假啦', color: '#ffe194', ink: '#5a3a00' }
];

export async function openGravityEasterEgg(): Promise<void> {
  const existing = document.getElementById('dc-gravity-overlay');
  if (existing) return;

  const Matter = await import('matter-js');
  const overlay = document.createElement('div');
  overlay.id = 'dc-gravity-overlay';
  overlay.className = 'dc-gravity-overlay';
  overlay.innerHTML = `
    <div class="dc-gravity-box" role="dialog" aria-modal="true" aria-label="放假重力课表彩蛋">
      <div class="dc-gravity-head">
        <strong style="font-size:1rem;">放假啦！抓起课程块随便扔</strong>
        <div style="display:flex;gap:8px;">
          <button type="button" class="dc-btn dc-btn--surface" id="dc-grav-shake">再摇一次</button>
          <button type="button" class="dc-icon-btn" id="dc-grav-close" aria-label="关闭重力彩蛋">
            <svg width="20" height="20" aria-hidden="true"><use href="#dc-icon-close"></use></svg>
          </button>
        </div>
      </div>
      <canvas class="dc-gravity-canvas" id="dc-grav-canvas"></canvas>
    </div>`;
  document.body.append(overlay);

  const canvas = overlay.querySelector<HTMLCanvasElement>('#dc-grav-canvas')!;
  const closeBtn = overlay.querySelector<HTMLButtonElement>('#dc-grav-close')!;
  const shakeBtn = overlay.querySelector<HTMLButtonElement>('#dc-grav-shake')!;
  const ctx = canvas.getContext('2d')!;

  const rect = canvas.getBoundingClientRect();
  const W = Math.max(300, Math.round(rect.width));
  const H = Math.max(260, Math.round(rect.height));
  const dpr = Math.min(window.devicePixelRatio || 1, 2);
  canvas.width = W * dpr;
  canvas.height = H * dpr;
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);

  const engine = Matter.Engine.create();
  const walls = [
    Matter.Bodies.rectangle(W / 2, H + 25, W + 80, 50, { isStatic: true }),
    Matter.Bodies.rectangle(-25, H / 2, 50, H * 2, { isStatic: true }),
    Matter.Bodies.rectangle(W + 25, H / 2, 50, H * 2, { isStatic: true })
  ];
  Matter.Composite.add(engine.world, walls);

  // 按画布宽度自适应列数与课块尺寸，确保窄屏手机全部课块完整落在边界内
  const cols = W < 480 ? 3 : 4;
  const gap = W < 480 ? 10 : 14;
  const bw = Math.min(132, Math.max(78, Math.floor((W - 36 - gap * (cols - 1)) / cols)));
  const bh = W < 480 ? 44 : 52;
  const rowW = cols * bw + (cols - 1) * gap;
  const startX = Math.max(bw / 2 + 8, (W - rowW) / 2 + bw / 2);

  const bodies = COURSE_BLOCKS.map((item, i) => {
    const col = i % cols;
    const row = Math.floor(i / cols);
    const body = Matter.Bodies.rectangle(
      startX + col * (bw + gap) + (Math.random() - 0.5) * 10,
      78 + row * (bh + 14),
      bw,
      bh,
      {
        restitution: 0.45,
        friction: 0.4,
        chamfer: { radius: 14 },
        angle: (Math.random() - 0.5) * 0.28
      }
    );
    (body as unknown as { meta: CourseBlock }).meta = item;
    return body;
  });
  Matter.Composite.add(engine.world, bodies);

  const mouse = Matter.Mouse.create(canvas);
  mouse.pixelRatio = dpr;
  const constraint = Matter.MouseConstraint.create(engine, {
    mouse,
    constraint: { stiffness: 0.2, render: { visible: false } }
  });
  Matter.Composite.add(engine.world, constraint);

  let rafId = 0;
  let running = true;

  function drawRoundedRect(x: number, y: number, w: number, h: number, r: number) {
    ctx.beginPath();
    ctx.moveTo(x + r, y);
    ctx.arcTo(x + w, y, x + w, y + h, r);
    ctx.arcTo(x + w, y + h, x, y + h, r);
    ctx.arcTo(x, y + h, x, y, r);
    ctx.arcTo(x, y, x + w, y, r);
    ctx.closePath();
  }

  function step() {
    if (!running) return;
    Matter.Engine.update(engine, 1000 / 60);
    ctx.clearRect(0, 0, W, H);

    // 淡网格底纹模拟课表背景
    ctx.strokeStyle = 'rgba(17, 31, 54, 0.06)';
    ctx.lineWidth = 1;
    for (let x = 0; x < W; x += 64) {
      ctx.beginPath();
      ctx.moveTo(x, 0);
      ctx.lineTo(x, H);
      ctx.stroke();
    }

    for (const b of bodies) {
      const meta = (b as unknown as { meta: CourseBlock }).meta;
      ctx.save();
      ctx.translate(b.position.x, b.position.y);
      ctx.rotate(b.angle);
      drawRoundedRect(-bw / 2, -bh / 2, bw, bh, 14);
      ctx.fillStyle = meta.color;
      ctx.fill();
      ctx.fillStyle = meta.ink;
      ctx.font = '700 14px system-ui, "PingFang SC", "Microsoft YaHei", sans-serif';
      ctx.textAlign = 'center';
      ctx.textBaseline = 'middle';
      ctx.fillText(meta.label, 0, 1);
      ctx.restore();
    }
    rafId = requestAnimationFrame(step);
  }

  function shake() {
    for (const b of bodies) {
      Matter.Body.setVelocity(b, {
        x: (Math.random() - 0.5) * 18,
        y: -12 - Math.random() * 10
      });
      Matter.Body.setAngularVelocity(b, (Math.random() - 0.5) * 0.25);
    }
  }

  let closing = false;

  function destroy() {
    if (closing) return;
    closing = true;
    window.removeEventListener('keydown', onEsc);
    const finish = () => {
      running = false;
      if (rafId) cancelAnimationFrame(rafId);
      Matter.Composite.clear(engine.world, false);
      Matter.Engine.clear(engine);
      overlay.remove();
    };
    if (window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
      finish();
      return;
    }
    overlay.classList.remove('is-open');
    overlay.classList.add('is-closing');
    window.setTimeout(finish, 240);
  }

  function onEsc(e: KeyboardEvent) {
    if (e.key === 'Escape') destroy();
  }

  closeBtn.addEventListener('click', destroy);
  shakeBtn.addEventListener('click', shake);
  overlay.addEventListener('click', (e) => {
    if (e.target === overlay) destroy();
  });
  window.addEventListener('keydown', onEsc);

  requestAnimationFrame(() => {
    requestAnimationFrame(() => overlay.classList.add('is-open'));
  });
  rafId = requestAnimationFrame(step);
}
