import { openAnimatedDialog, wireAnimatedDialog } from '../effects/microInteractions';

/* Bayer 4×4 抖动昼夜像素校园互动彩蛋（灵感来源：@AadiChowdhury7 Pixel Weather）：
 * - 拖拽 24h 时间滑条实时插值 4 套复古调色板（破晓 / 晴午 / 晚霞 / 星夜）
 * - 太阳与月亮沿天穹运行 + 湖面像素波光倒影
 * - 点击任意教学楼窗户逐格开关灯
 * - 点击夜空释放彩色像素烟花
 * 仅在弹窗打开时运行 rAF 循环，关闭立即停止。
 */

interface Palette {
  skyTop: string;
  skyBot: string;
  cloud: string;
  hill: string;
  wall: string;
  roof: string;
  water: string;
  sun: string;
}

const PALETTES: Record<'dawn' | 'noon' | 'sunset' | 'night', Palette> = {
  dawn: {
    skyTop: '#2c5e8a',
    skyBot: '#f6c39c',
    cloud: '#ffe7d4',
    hill: '#4e5f7c',
    wall: '#8c6066',
    roof: '#5a3d4a',
    water: '#3a5d80',
    sun: '#ffe9a8'
  },
  noon: {
    skyTop: '#2a7fc4',
    skyBot: '#b6e6ff',
    cloud: '#f7fbff',
    hill: '#498c7c',
    wall: '#b8685c',
    roof: '#7a4440',
    water: '#328ab8',
    sun: '#fff6c4'
  },
  sunset: {
    skyTop: '#3e2d5c',
    skyBot: '#f58f5b',
    cloud: '#ffd1a3',
    hill: '#49314d',
    wall: '#874848',
    roof: '#4a2632',
    water: '#4f335c',
    sun: '#ffe49e'
  },
  night: {
    skyTop: '#0d1730',
    skyBot: '#253963',
    cloud: '#384c78',
    hill: '#192a47',
    wall: '#443c54',
    roof: '#2d2638',
    water: '#162745',
    sun: '#f9e3a8'
  }
};

const BAYER_4X4 = [
  [0, 8, 2, 10],
  [12, 4, 14, 6],
  [3, 11, 1, 9],
  [15, 7, 13, 5]
];

const WINDOWS = [
  { x: 24, y: 54 }, { x: 32, y: 54 }, { x: 40, y: 54 },
  { x: 24, y: 62 }, { x: 32, y: 62 }, { x: 40, y: 62 },
  { x: 108, y: 54 }, { x: 116, y: 54 }, { x: 124, y: 54 },
  { x: 108, y: 62 }, { x: 116, y: 62 }, { x: 124, y: 62 }
];

interface Spark {
  x: number;
  y: number;
  vx: number;
  vy: number;
  color: string;
  life: number;
}

export function mountPixelCampusModal(): { open(): void } {
  const dialog = document.getElementById('dc-pixel-dialog') as HTMLDialogElement;
  const canvas = document.getElementById('dc-pixel-canvas') as HTMLCanvasElement;
  const slider = document.getElementById('dc-pixel-hour') as HTMLInputElement;
  const label = document.getElementById('dc-pixel-label') as HTMLElement;
  const litAllBtn = document.getElementById('dc-pixel-lit-all') as HTMLButtonElement;
  const ctx = canvas.getContext('2d')!;

  // 内部低分辨率像素画布（160×100），CSS pixelated 放大呈现纯正复古点阵质感
  const W = 160;
  const H = 100;
  canvas.width = W;
  canvas.height = H;

  const lit = new Set<number>([0, 3, 7, 10]);
  const sparks: Spark[] = [];
  let rafId = 0;

  function paletteForHour(h: number): Palette {
    if (h < 7) return PALETTES.dawn;
    if (h < 16.5) return PALETTES.noon;
    if (h < 19.5) return PALETTES.sunset;
    return PALETTES.night;
  }

  function formatHour(h: number): string {
    const hh = Math.floor(h);
    const mm = Math.round((h - hh) * 60);
    return `${String(hh).padStart(2, '0')}:${String(mm).padStart(2, '0')}`;
  }

  function spawnFirework(px: number, py: number) {
    const colors = ['#ffd97d', '#ff8fab', '#90e0ef', '#caffbf', '#ffffff'];
    const c = colors[Math.floor(Math.random() * colors.length)];
    for (let i = 0; i < 18; i++) {
      const a = (Math.PI * 2 * i) / 18;
      const sp = 0.6 + Math.random() * 0.9;
      sparks.push({ x: px, y: py, vx: Math.cos(a) * sp, vy: Math.sin(a) * sp, color: c, life: 42 });
    }
  }

  function draw(ts: number) {
    const h = Number(slider.value);
    const p = paletteForHour(h);
    const isNight = h >= 19.5 || h < 5.8;
    label.textContent = `${formatHour(h)} · ${isNight ? '点夜空放烟花，点窗户开关灯' : '拖动滑条看昼夜变化，点窗户开关灯'}`;

    // Bayer 4×4 抖动天空渐变
    for (let y = 0; y < 74; y++) {
      const ratio = y / 74;
      for (let x = 0; x < W; x++) {
        const threshold = BAYER_4X4[y % 4][x % 4] / 16;
        ctx.fillStyle = ratio > threshold ? p.skyBot : p.skyTop;
        ctx.fillRect(x, y, 1, 1);
      }
    }

    // 星星（夜间）
    if (isNight) {
      for (let i = 0; i < 24; i++) {
        const sx = (i * 37 + 11) % W;
        const sy = (i * 19 + 7) % 42;
        const tw = Math.sin(ts * 0.004 + i) > 0.2 ? 1 : 0.45;
        ctx.fillStyle = `rgba(255, 248, 220, ${tw})`;
        ctx.fillRect(sx, sy, 1, 1);
      }
    }

    // 太阳 / 月亮弧线
    const dayProg = Math.max(0, Math.min(1, (h - 5.5) / 13.5));
    const sunX = isNight ? 122 : Math.round(18 + dayProg * 124);
    const sunY = isNight ? 20 : Math.round(48 - Math.sin(dayProg * Math.PI) * 32);
    ctx.fillStyle = p.sun;
    for (let dy = -6; dy <= 6; dy++) {
      for (let dx = -6; dx <= 6; dx++) {
        if (dx * dx + dy * dy <= 34) {
          ctx.fillRect(sunX + dx, sunY + dy, 1, 1);
        }
      }
    }

    // 像素云朵缓移
    const drift = Math.floor(ts * 0.008) % W;
    ctx.fillStyle = p.cloud;
    for (const [bx, by, bw] of [[14, 24, 22], [86, 18, 28], [134, 30, 18]]) {
      const cx = (bx + drift) % (W + 30) - 20;
      ctx.fillRect(cx, by, bw, 4);
      ctx.fillRect(cx + 4, by - 3, bw - 8, 3);
    }

    // 远山
    ctx.fillStyle = p.hill;
    ctx.fillRect(0, 62, W, 14);
    ctx.fillRect(10, 56, 48, 6);
    ctx.fillRect(92, 54, 60, 8);

    // 教学楼与标志钟楼
    ctx.fillStyle = p.wall;
    ctx.fillRect(18, 48, 36, 28);
    ctx.fillRect(102, 48, 36, 28);
    ctx.fillRect(68, 30, 22, 46);
    ctx.fillStyle = p.roof;
    ctx.fillRect(15, 45, 42, 4);
    ctx.fillRect(99, 45, 42, 4);
    ctx.fillRect(66, 27, 26, 4);
    ctx.fillRect(72, 22, 14, 5);
    ctx.fillRect(77, 17, 4, 5);
    // 钟面
    ctx.fillStyle = '#fff5d6';
    ctx.fillRect(75, 36, 8, 8);
    ctx.fillStyle = '#2d2638';
    ctx.fillRect(78, 38, 1, 3);
    ctx.fillRect(78, 40, 3, 1);

    // 教室窗户（点击可切换亮/灭）
    WINDOWS.forEach((win, i) => {
      const on = lit.has(i);
      ctx.fillStyle = on ? '#ffd97d' : isNight ? '#1f2338' : '#3d5878';
      ctx.fillRect(win.x, win.y, 5, 5);
    });

    // 湖面与像素波光倒影
    ctx.fillStyle = p.water;
    ctx.fillRect(0, 76, W, 24);
    for (let y = 78; y < H; y += 2) {
      const wave = Math.round(Math.sin(ts * 0.005 + y * 0.7) * 3);
      ctx.fillStyle = isNight ? 'rgba(249,227,168,0.35)' : 'rgba(255,248,214,0.48)';
      ctx.fillRect(sunX - 7 + wave, y, 14, 1);
    }

    // 烟花粒子
    for (let i = sparks.length - 1; i >= 0; i--) {
      const s = sparks[i];
      s.x += s.vx;
      s.y += s.vy;
      s.vy += 0.03;
      s.life -= 1;
      if (s.life <= 0) {
        sparks.splice(i, 1);
        continue;
      }
      ctx.fillStyle = s.color;
      ctx.fillRect(Math.round(s.x), Math.round(s.y), 2, 2);
    }

    if (dialog.open) rafId = requestAnimationFrame(draw);
  }

  canvas.addEventListener('click', (e) => {
    const r = canvas.getBoundingClientRect();
    const px = ((e.clientX - r.left) / r.width) * W;
    const py = ((e.clientY - r.top) / r.height) * H;
    // 检测是否点中教室窗户
    const hitIdx = WINDOWS.findIndex((w) => px >= w.x - 2 && px <= w.x + 7 && py >= w.y - 2 && py <= w.y + 7);
    if (hitIdx >= 0) {
      if (lit.has(hitIdx)) lit.delete(hitIdx);
      else lit.add(hitIdx);
      return;
    }
    if (py < 60) {
      spawnFirework(px, py);
    }
  });

  litAllBtn.addEventListener('click', () => {
    if (lit.size === WINDOWS.length) lit.clear();
    else WINDOWS.forEach((_, i) => lit.add(i));
  });

  wireAnimatedDialog(dialog);

  dialog.addEventListener('close', () => {
    if (rafId) cancelAnimationFrame(rafId);
    rafId = 0;
  });

  return {
    open() {
      if (!dialog.open) openAnimatedDialog(dialog);
      if (!rafId) rafId = requestAnimationFrame(draw);
    }
  };
}
