/* 五通道离线互传 Canvas 2D 特效画布：
 * - nfc:       双机触点炸开多层光学折射波纹 + 彩色课程光粒沿弧线流入右机
 * - lan:       声呐脉冲扫描环 + 发光管道内高速双向数据包
 * - bluetooth: 漂浮低功耗蓝牙呼吸节点 + 锁定目标后拉起优雅曲线连接桥
 * - qr:        中心动态分帧传输光环 + 扫描光束呼应左机像素码与右机取景框
 * - file:      半透明玻璃课程票据弧线抛投轨迹与尾迹光点
 * 绑定 IntersectionObserver，离开视口即暂停 rAF。
 */

export type TransferMode = 'nfc' | 'lan' | 'bluetooth' | 'qr' | 'file';

export interface TransferCanvasController {
  trigger(mode: TransferMode): void;
  setMode(mode: TransferMode): void;
  destroy(): void;
}

interface Orb {
  t: number;
  speed: number;
  arc: number;
  color: string;
  r: number;
}

interface Ring {
  r: number;
  maxR: number;
  alpha: number;
  color: string;
}

export function mountTransferCanvas(canvas: HTMLCanvasElement, initialMode: TransferMode): TransferCanvasController {
  const ctx = canvas.getContext('2d');
  const reduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
  if (!ctx) {
    return { trigger() {}, setMode() {}, destroy() {} };
  }

  let mode: TransferMode = initialMode;
  let width = 0;
  let height = 0;
  let dpr = 1;
  let visible = true;
  let rafId = 0;
  let lastTs = 0;
  let burstTime = 0;

  const orbs: Orb[] = [];
  const rings: Ring[] = [];
  const stars = Array.from({ length: 28 }, () => ({
    x: Math.random(),
    y: Math.random(),
    r: 0.6 + Math.random() * 1.1,
    ph: Math.random() * Math.PI * 2
  }));
  const btNodes = [
    { x: 0.14, y: 0.24, ph: 0.4 },
    { x: 0.22, y: 0.78, ph: 1.9 },
    { x: 0.85, y: 0.22, ph: 3.1 },
    { x: 0.82, y: 0.76, ph: 4.5 },
    { x: 0.5, y: 0.15, ph: 2.2 }
  ];

  const COLORS = ['#8ec5ff', '#ffc49b', '#98ecc6', '#d8bfff', '#ffe082'];

  function resize() {
    const r = canvas.getBoundingClientRect();
    dpr = Math.min(window.devicePixelRatio || 1, 2);
    width = Math.max(1, r.width);
    height = Math.max(1, r.height);
    canvas.width = Math.round(width * dpr);
    canvas.height = Math.round(height * dpr);
    ctx!.setTransform(dpr, 0, 0, dpr, 0, 0);
  }

  function trigger(nextMode: TransferMode) {
    mode = nextMode;
    burstTime = performance.now();
    orbs.length = 0;
    rings.length = 0;

    if (mode === 'nfc') {
      for (let i = 0; i < 3; i++) {
        rings.push({ r: 6 + i * 10, maxR: 135, alpha: 0.9 - i * 0.2, color: i === 1 ? '#ffe082' : '#93c5fd' });
      }
      for (let i = 0; i < 14; i++) {
        orbs.push({
          t: -i * 0.04,
          speed: 1.05 + Math.random() * 0.35,
          arc: (Math.random() - 0.5) * 86,
          color: COLORS[i % COLORS.length],
          r: 2.4 + Math.random() * 2.2
        });
      }
    } else if (mode === 'lan') {
      for (let i = 0; i < 4; i++) {
        rings.push({ r: 4, maxR: 160 + i * 14, alpha: 0.75, color: '#60a5fa' });
      }
      for (let i = 0; i < 10; i++) {
        orbs.push({
          t: -i * 0.09,
          speed: 1.45,
          arc: (i % 2 === 0 ? -1 : 1) * 16,
          color: i % 2 === 0 ? '#7dd3fc' : '#ffe082',
          r: 2.6
        });
      }
    } else if (mode === 'bluetooth') {
      for (let i = 0; i < 2; i++) {
        rings.push({ r: 10, maxR: 150, alpha: 0.72, color: '#a5b4fc' });
      }
      for (let i = 0; i < 8; i++) {
        orbs.push({
          t: -i * 0.1,
          speed: 0.95,
          arc: -28 - (i % 3) * 12,
          color: '#a5b4fc',
          r: 2.5
        });
      }
    } else if (mode === 'file') {
      for (let i = 0; i < 10; i++) {
        orbs.push({
          t: -i * 0.06,
          speed: 1.15,
          arc: -54,
          color: '#ffd97d',
          r: 2.2
        });
      }
    } else if (mode === 'qr') {
      rings.push({ r: 12, maxR: 110, alpha: 0.65, color: '#5eead4' });
    }

    if (visible && !rafId && !reduced) {
      lastTs = performance.now();
      rafId = requestAnimationFrame(tick);
    }
  }

  function tick(ts: number) {
    if (!visible) {
      rafId = 0;
      return;
    }
    const dt = Math.min(0.05, Math.max(0.008, (ts - (lastTs || ts)) / 1000));
    lastTs = ts;
    const t = ts / 1000;
    const cx = width / 2;
    const cy = height / 2;
    const leftX = cx - Math.min(92, width * 0.22);
    const rightX = cx + Math.min(92, width * 0.22);

    ctx!.clearRect(0, 0, width, height);

    // 深海背景细微星光
    for (const s of stars) {
      const a = 0.18 + 0.35 * (0.5 + 0.5 * Math.sin(t * 1.4 + s.ph));
      ctx!.fillStyle = `rgba(210, 228, 255, ${a.toFixed(3)})`;
      ctx!.beginPath();
      ctx!.arc(s.x * width, s.y * height, s.r, 0, Math.PI * 2);
      ctx!.fill();
    }

    // 蓝牙周围呼吸节点
    if (mode === 'bluetooth') {
      for (const n of btNodes) {
        const nx = n.x * width;
        const ny = n.y * height;
        const pulse = 0.5 + 0.5 * Math.sin(t * 2.2 + n.ph);
        ctx!.strokeStyle = `rgba(165, 180, 252, ${(0.18 + pulse * 0.24).toFixed(3)})`;
        ctx!.lineWidth = 1.2;
        ctx!.beginPath();
        ctx!.arc(nx, ny, 7 + pulse * 9, 0, Math.PI * 2);
        ctx!.stroke();
        ctx!.fillStyle = `rgba(199, 210, 254, ${(0.45 + pulse * 0.45).toFixed(3)})`;
        ctx!.beginPath();
        ctx!.arc(nx, ny, 3, 0, Math.PI * 2);
        ctx!.fill();
      }
      // 贝塞尔连接桥
      ctx!.save();
      ctx!.strokeStyle = 'rgba(165, 180, 252, 0.45)';
      ctx!.lineWidth = 1.6;
      ctx!.setLineDash([5, 6]);
      ctx!.lineDashOffset = -t * 26;
      ctx!.beginPath();
      ctx!.moveTo(leftX + 18, cy);
      ctx!.quadraticCurveTo(cx, cy - 42, rightX - 18, cy);
      ctx!.stroke();
      ctx!.restore();
    }

    // 局域网双轨管道
    if (mode === 'lan') {
      ctx!.save();
      ctx!.strokeStyle = 'rgba(125, 211, 252, 0.28)';
      ctx!.lineWidth = 2;
      ctx!.beginPath();
      ctx!.moveTo(leftX + 16, cy - 12);
      ctx!.quadraticCurveTo(cx, cy - 28, rightX - 16, cy - 12);
      ctx!.moveTo(rightX - 16, cy + 12);
      ctx!.quadraticCurveTo(cx, cy + 28, leftX + 16, cy + 12);
      ctx!.stroke();
      ctx!.restore();
    }

    // 二维码中心连接光带
    if (mode === 'qr') {
      const elapsed = Math.min(1, (ts - burstTime) / 900);
      ctx!.save();
      ctx!.strokeStyle = 'rgba(94, 234, 212, 0.26)';
      ctx!.lineWidth = 2.5;
      ctx!.beginPath();
      ctx!.arc(cx, cy, 24, 0, Math.PI * 2);
      ctx!.stroke();
      ctx!.strokeStyle = '#5eead4';
      ctx!.lineWidth = 3;
      ctx!.beginPath();
      ctx!.arc(cx, cy, 24, -Math.PI / 2, -Math.PI / 2 + Math.PI * 2 * Math.max(0.15, elapsed));
      ctx!.stroke();
      ctx!.restore();
    }

    // 同心扩散波纹
    for (let i = rings.length - 1; i >= 0; i--) {
      const ring = rings[i];
      ring.r += 118 * dt;
      ring.alpha -= 0.78 * dt;
      if (ring.alpha <= 0 || ring.r >= ring.maxR) {
        rings.splice(i, 1);
        continue;
      }
      ctx!.save();
      ctx!.strokeStyle = ring.color;
      ctx!.globalAlpha = Math.max(0, ring.alpha);
      ctx!.lineWidth = 2;
      ctx!.beginPath();
      ctx!.arc(cx, cy, ring.r, 0, Math.PI * 2);
      ctx!.stroke();
      ctx!.restore();
    }

    // 彩色传输光粒
    for (let i = orbs.length - 1; i >= 0; i--) {
      const o = orbs[i];
      o.t += o.speed * dt;
      if (o.t > 1) {
        orbs.splice(i, 1);
        continue;
      }
      if (o.t < 0) continue;
      const u = o.t;
      const x = (1 - u) * (1 - u) * leftX + 2 * (1 - u) * u * cx + u * u * rightX;
      const y = (1 - u) * (1 - u) * cy + 2 * (1 - u) * u * (cy + o.arc) + u * u * cy;
      ctx!.save();
      ctx!.fillStyle = o.color;
      ctx!.shadowColor = o.color;
      ctx!.shadowBlur = 12;
      ctx!.globalAlpha = Math.sin(u * Math.PI);
      ctx!.beginPath();
      ctx!.arc(x, y, o.r, 0, Math.PI * 2);
      ctx!.fill();
      ctx!.restore();
    }

    // 循环保持轻量呼吸感
    if ((mode === 'lan' || mode === 'bluetooth') && rings.length === 0 && Math.random() < dt * 0.7) {
      rings.push({ r: 8, maxR: 132, alpha: 0.42, color: mode === 'lan' ? '#60a5fa' : '#a5b4fc' });
    }

    rafId = requestAnimationFrame(tick);
  }

  const io = new IntersectionObserver(
    (entries) => {
      visible = Boolean(entries[0]?.isIntersecting);
      if (visible && !rafId && !reduced) {
        lastTs = performance.now();
        rafId = requestAnimationFrame(tick);
      }
    },
    { threshold: 0.05 }
  );

  resize();
  io.observe(canvas);
  window.addEventListener('resize', resize, { passive: true });
  if (!reduced) {
    lastTs = performance.now();
    rafId = requestAnimationFrame(tick);
  }

  return {
    trigger,
    setMode(nextMode) {
      mode = nextMode;
    },
    destroy() {
      visible = false;
      if (rafId) cancelAnimationFrame(rafId);
      io.disconnect();
      window.removeEventListener('resize', resize);
    }
  };
}
