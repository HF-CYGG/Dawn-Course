import { initPageTransition } from './effects/pageTransition';

/* 电影级 2.5D 404 页面脚本（灵感来源：@elayadesigns）：
 * - 鼠标驱动三层视差（云海远景 / 巨型 404 / 前景红砖拱廊）
 * - 入场电影镜头定焦后平滑交接给鼠标视差
 * - Canvas 2D 飘浮阳光微尘与远空飞鸟
 * - 兼容静态托管任意深度路径返回 / 与本地 file: 协议返回 ./index.html
 */

initPageTransition();

const stage = document.getElementById('nf-stage') as HTMLElement;
const canvas = document.getElementById('nf-canvas') as HTMLCanvasElement;
const homeBtn = document.getElementById('nf-home') as HTMLAnchorElement;
const brandBtn = document.getElementById('nf-brand') as HTMLAnchorElement;
const reduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches;

if (reduced) {
  stage.classList.add('is-settled');
} else {
  // 电影入场完成后移除 keyframes 控制，无感交接给鼠标视差
  window.setTimeout(() => stage.classList.add('is-settled'), 980);
}

if (window.location.protocol === 'file:') {
  homeBtn.setAttribute('href', './index.html#home');
  brandBtn.setAttribute('href', './index.html#home');
}

// 细腻鼠标视差
if (!reduced) {
  let raf = 0;
  let tx = 0;
  let ty = 0;
  stage.addEventListener('pointermove', (e) => {
    if (e.pointerType !== 'mouse') return;
    tx = e.clientX / window.innerWidth - 0.5;
    ty = e.clientY / window.innerHeight - 0.5;
    if (!raf) {
      raf = requestAnimationFrame(() => {
        raf = 0;
        stage.style.setProperty('--px', tx.toFixed(3));
        stage.style.setProperty('--py', ty.toFixed(3));
      });
    }
  });
  stage.addEventListener('pointerleave', () => {
    stage.style.setProperty('--px', '0');
    stage.style.setProperty('--py', '0');
  });
}

// Canvas 飞鸟与金色阳光微尘
const ctx = canvas.getContext('2d');
if (ctx && !reduced) {
  let w = 0;
  let h = 0;
  const resize = () => {
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    w = window.innerWidth;
    h = window.innerHeight;
    canvas.width = Math.round(w * dpr);
    canvas.height = Math.round(h * dpr);
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  };
  resize();
  window.addEventListener('resize', resize, { passive: true });

  const motes = Array.from({ length: 34 }, () => ({
    x: Math.random() * w,
    y: Math.random() * h,
    vx: (Math.random() - 0.5) * 14,
    vy: -10 - Math.random() * 14,
    r: 1.5 + Math.random() * 2.6,
    p: Math.random() * Math.PI * 2
  }));

  const birds = Array.from({ length: 7 }, () => ({
    x: Math.random() * w,
    y: h * (0.14 + Math.random() * 0.34),
    vx: 24 + Math.random() * 22,
    wing: Math.random() * Math.PI * 2,
    sc: 0.6 + Math.random() * 0.55
  }));

  let last = performance.now();
  const loop = (ts: number) => {
    const dt = Math.min(0.05, (ts - last) / 1000);
    last = ts;
    const t = ts / 1000;
    ctx.clearRect(0, 0, w, h);

    // 飞鸟
    ctx.strokeStyle = 'rgba(22, 48, 86, 0.32)';
    ctx.lineWidth = 1.6;
    ctx.lineCap = 'round';
    for (const b of birds) {
      b.x += b.vx * dt;
      b.wing += dt * 5.6;
      if (b.x > w + 40) {
        b.x = -35;
        b.y = h * (0.12 + Math.random() * 0.34);
      }
      const flap = Math.sin(b.wing) * 4 * b.sc;
      const bw = 9 * b.sc;
      ctx.beginPath();
      ctx.moveTo(b.x - bw, b.y + flap);
      ctx.quadraticCurveTo(b.x - bw * 0.45, b.y - 3 * b.sc, b.x, b.y);
      ctx.quadraticCurveTo(b.x + bw * 0.45, b.y - 3 * b.sc, b.x + bw, b.y + flap);
      ctx.stroke();
    }

    // 光尘
    for (const m of motes) {
      m.x += m.vx * dt;
      m.y += m.vy * dt;
      if (m.y < -10) {
        m.y = h + 10;
        m.x = Math.random() * w;
      }
      const a = 0.3 + 0.5 * (0.5 + 0.5 * Math.sin(t * 1.8 + m.p));
      ctx.fillStyle = `rgba(255, 248, 210, ${a.toFixed(3)})`;
      ctx.beginPath();
      ctx.arc(m.x, m.y, m.r, 0, Math.PI * 2);
      ctx.fill();
    }
    requestAnimationFrame(loop);
  };
  requestAnimationFrame(loop);
}
