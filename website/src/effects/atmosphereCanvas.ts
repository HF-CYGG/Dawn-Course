/* 实时昼夜校园大气粒子引擎（Canvas 2D）：
 * 破晓/清晨金色光尘 + 飞鸟；午后丁达尔光束；晚霞暖光浮尘；星夜闪烁群星 + 点击夜空召唤流星。
 * 增强鼠标指针游动交互：空气光晕、时段专属流光尾迹、切向气流旋涡、飞鸟惊起避让与星夜星轨连线。
 * 绑定 IntersectionObserver，离开视口立即暂停 rAF，严禁后台空转。
 */

export type AtmosphereMode = 'dawn' | 'morning' | 'noon' | 'sunset' | 'night' | 'sakura' | 'forest';

interface Mote {
  x: number;
  y: number;
  vx: number;
  vy: number;
  r: number;
  phase: number;
  speed: number;
  alpha: number;
}

interface Bird {
  x: number;
  y: number;
  vx: number;
  wing: number;
  scale: number;
}

interface Meteor {
  x: number;
  y: number;
  vx: number;
  vy: number;
  life: number;
  maxLife: number;
  len: number;
}

interface TrailParticle {
  x: number;
  y: number;
  vx: number;
  vy: number;
  r: number;
  life: number;
  maxLife: number;
  rot: number;
  vRot: number;
  kind: 'spark' | 'petal';
  color: string;
}

export interface AtmosphereController {
  setMode(mode: AtmosphereMode): void;
  spawnMeteor(clientX?: number, clientY?: number): void;
  spawnBurst(clientX: number, clientY: number): void;
  destroy(): void;
}

const MAX_TRAIL = 52;

export function mountAtmosphere(canvas: HTMLCanvasElement, initialMode: AtmosphereMode = 'morning'): AtmosphereController {
  const ctx = canvas.getContext('2d');
  const reduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
  if (!ctx) {
    return { setMode() {}, spawnMeteor() {}, spawnBurst() {}, destroy() {} };
  }

  let mode: AtmosphereMode = initialMode;
  let width = 0;
  let height = 0;
  let dpr = 1;
  let visible = true;
  let rafId = 0;
  let lastTs = 0;

  let pointerActive = false;
  let pointerX = -9999;
  let pointerY = -9999;
  let smoothPx = -9999;
  let smoothPy = -9999;
  let pvx = 0;
  let pvy = 0;
  let lastEmitX = -9999;
  let lastEmitY = -9999;

  const motes: Mote[] = [];
  const birds: Bird[] = [];
  const meteors: Meteor[] = [];
  const trail: TrailParticle[] = [];
  const stars: Array<{ x: number; y: number; r: number; tw: number; sp: number }> = [];

  function initParticles() {
    motes.length = 0;
    birds.length = 0;
    stars.length = 0;

    for (let i = 0; i < 42; i++) {
      motes.push({
        x: Math.random() * Math.max(width, 320),
        y: Math.random() * Math.max(height, 240),
        vx: (Math.random() - 0.5) * 14,
        vy: -8 - Math.random() * 14,
        r: 1.4 + Math.random() * 2.8,
        phase: Math.random() * Math.PI * 2,
        speed: 0.6 + Math.random() * 1.4,
        alpha: 0.25 + Math.random() * 0.55
      });
    }

    for (let i = 0; i < 5; i++) {
      birds.push({
        x: Math.random() * Math.max(width, 600),
        y: height * (0.14 + Math.random() * 0.28),
        vx: 22 + Math.random() * 18,
        wing: Math.random() * Math.PI * 2,
        scale: 0.65 + Math.random() * 0.55
      });
    }

    for (let i = 0; i < 68; i++) {
      stars.push({
        x: Math.random(),
        y: Math.random() * 0.64,
        r: 0.7 + Math.random() * 1.5,
        tw: Math.random() * Math.PI * 2,
        sp: 0.9 + Math.random() * 1.9
      });
    }
  }

  function resize() {
    const rect = canvas.getBoundingClientRect();
    dpr = Math.min(window.devicePixelRatio || 1, 2);
    width = Math.max(1, rect.width);
    height = Math.max(1, rect.height);
    canvas.width = Math.round(width * dpr);
    canvas.height = Math.round(height * dpr);
    ctx!.setTransform(dpr, 0, 0, dpr, 0, 0);
  }

  /** 根据当前时段挑选流光尾迹粒子色值与形态 */
  function pushTrail(x: number, y: number, vx: number, vy: number, burst = false) {
    if (trail.length >= MAX_TRAIL) {
      trail.shift();
    }
    const isPetalMode = mode === 'sakura' || ((mode === 'morning' || mode === 'dawn') && Math.random() < 0.34);
    let color = '255, 240, 178';
    if (isPetalMode) color = '255, 198, 219';
    else if (mode === 'noon') color = Math.random() < 0.5 ? '255, 255, 255' : '180, 224, 255';
    else if (mode === 'sunset') color = Math.random() < 0.5 ? '255, 210, 146' : '255, 176, 170';
    else if (mode === 'night') color = Math.random() < 0.55 ? '196, 224, 255' : '255, 232, 168';
    else if (mode === 'forest') color = '204, 255, 196';

    trail.push({
      x,
      y,
      vx: vx * (burst ? 1 : 0.22) + (Math.random() - 0.5) * (burst ? 140 : 42),
      vy: vy * (burst ? 1 : 0.22) + (Math.random() - 0.5) * (burst ? 120 : 34) - (isPetalMode ? -14 : 10),
      r: isPetalMode ? 2.8 + Math.random() * 2.4 : 1.5 + Math.random() * 2.1,
      life: 0,
      maxLife: burst ? 0.65 + Math.random() * 0.4 : 0.52 + Math.random() * 0.38,
      rot: Math.random() * Math.PI * 2,
      vRot: (Math.random() - 0.5) * 6,
      kind: isPetalMode ? 'petal' : 'spark',
      color
    });
  }

  function spawnMeteor(clientX?: number, clientY?: number) {
    const rect = canvas.getBoundingClientRect();
    const startX = clientX !== undefined ? clientX - rect.left : width * (0.28 + Math.random() * 0.56);
    const startY = clientY !== undefined ? Math.min(clientY - rect.top, height * 0.52) : height * (0.06 + Math.random() * 0.2);
    meteors.push({
      x: startX,
      y: startY,
      vx: -340 - Math.random() * 140,
      vy: 155 + Math.random() * 80,
      life: 0,
      maxLife: 0.75 + Math.random() * 0.35,
      len: 105 + Math.random() * 75
    });
    if (visible && !rafId && !reduced) {
      lastTs = performance.now();
      rafId = requestAnimationFrame(tick);
    }
  }

  /** 点击首屏空白天空绽放轻盈光尘/花瓣微爆 */
  function spawnBurst(clientX: number, clientY: number) {
    if (reduced) return;
    const rect = canvas.getBoundingClientRect();
    const x = clientX - rect.left;
    const y = clientY - rect.top;
    for (let i = 0; i < 14; i++) {
      const angle = (Math.PI * 2 * i) / 14 + (Math.random() - 0.5) * 0.32;
      const spd = 48 + Math.random() * 96;
      pushTrail(x, y, Math.cos(angle) * spd, Math.sin(angle) * spd, true);
    }
    if (visible && !rafId) {
      lastTs = performance.now();
      rafId = requestAnimationFrame(tick);
    }
  }

  function drawTyndallRays(t: number) {
    const rayAlpha = mode === 'noon' ? 0.11 : 0.08;
    const color = mode === 'sunset' ? '255, 206, 148' : '255, 248, 224';
    ctx!.save();
    for (let i = 0; i < 3; i++) {
      const sway = Math.sin(t * 0.22 + i * 1.9) * 28;
      const x = width * (0.18 + i * 0.26) + sway;
      const grad = ctx!.createLinearGradient(x, 0, x - 140, height * 0.85);
      grad.addColorStop(0, `rgba(${color}, ${rayAlpha})`);
      grad.addColorStop(0.65, `rgba(${color}, ${rayAlpha * 0.32})`);
      grad.addColorStop(1, `rgba(${color}, 0)`);
      ctx!.fillStyle = grad;
      ctx!.beginPath();
      ctx!.moveTo(x, 0);
      ctx!.lineTo(x + 95, 0);
      ctx!.lineTo(x - 105, height * 0.9);
      ctx!.lineTo(x - 245, height * 0.9);
      ctx!.closePath();
      ctx!.fill();
    }
    ctx!.restore();
  }

  function drawPointerAura() {
    if (!pointerActive || smoothPx < -500) return;
    const auraColor =
      mode === 'night'
        ? '172, 208, 255'
        : mode === 'sunset'
          ? '255, 202, 142'
          : mode === 'sakura'
            ? '255, 210, 226'
            : '255, 248, 214';
    const auraAlpha = mode === 'night' ? 0.14 : 0.18;
    const radius = 135;
    const grad = ctx!.createRadialGradient(smoothPx, smoothPy, 0, smoothPx, smoothPy, radius);
    grad.addColorStop(0, `rgba(${auraColor}, ${auraAlpha})`);
    grad.addColorStop(0.45, `rgba(${auraColor}, ${(auraAlpha * 0.34).toFixed(3)})`);
    grad.addColorStop(1, `rgba(${auraColor}, 0)`);
    ctx!.fillStyle = grad;
    ctx!.beginPath();
    ctx!.arc(smoothPx, smoothPy, radius, 0, Math.PI * 2);
    ctx!.fill();
  }

  function tick(ts: number) {
    if (!visible) {
      rafId = 0;
      return;
    }
    const dt = Math.min(0.05, Math.max(0.008, (ts - (lastTs || ts)) / 1000));
    lastTs = ts;
    const t = ts / 1000;

    ctx!.clearRect(0, 0, width, height);

    if (pointerActive) {
      const k = 1 - Math.exp(-12 * dt);
      smoothPx += (pointerX - smoothPx) * k;
      smoothPy += (pointerY - smoothPy) * k;
      pvx *= Math.exp(-8 * dt);
      pvy *= Math.exp(-8 * dt);
    }

    if (mode === 'noon' || mode === 'dawn' || mode === 'sunset') {
      drawTyndallRays(t);
    }

    drawPointerAura();

    // 夜景星空闪烁 + 指针附近星轨微连线 + 偶发流星
    if (mode === 'night') {
      const nearStars: Array<{ sx: number; sy: number; d: number }> = [];
      for (const s of stars) {
        const sx = s.x * width;
        const sy = s.y * height;
        const a = 0.28 + 0.65 * (0.5 + 0.5 * Math.sin(t * s.sp + s.tw));
        ctx!.fillStyle = `rgba(244, 248, 255, ${a.toFixed(3)})`;
        ctx!.beginPath();
        ctx!.arc(sx, sy, s.r, 0, Math.PI * 2);
        ctx!.fill();

        if (pointerActive) {
          const d = Math.hypot(sx - smoothPx, sy - smoothPy);
          if (d < 125) nearStars.push({ sx, sy, d });
        }
      }

      if (nearStars.length > 0) {
        nearStars.sort((a, b) => a.d - b.d);
        const picks = nearStars.slice(0, 3);
        ctx!.save();
        ctx!.lineWidth = 1;
        for (const st of picks) {
          const lineOp = (1 - st.d / 125) * 0.18;
          ctx!.strokeStyle = `rgba(196, 224, 255, ${lineOp.toFixed(3)})`;
          ctx!.beginPath();
          ctx!.moveTo(smoothPx, smoothPy);
          ctx!.lineTo(st.sx, st.sy);
          ctx!.stroke();
        }
        ctx!.restore();
      }

      if (Math.random() < dt * 0.14 && meteors.length < 3) {
        spawnMeteor();
      }
    }

    // 白天/黄昏轻柔飞鸟剪影（指针掠过时微抬并加速振翅）
    if (mode !== 'night') {
      ctx!.save();
      ctx!.strokeStyle = mode === 'sunset' ? 'rgba(65, 36, 56, 0.42)' : 'rgba(22, 48, 84, 0.28)';
      ctx!.lineWidth = 1.6;
      ctx!.lineCap = 'round';
      for (const b of birds) {
        const bd = pointerActive ? Math.hypot(b.x - pointerX, b.y - pointerY) : 999;
        const startled = bd < 130;
        b.x += b.vx * (startled ? 1.55 : 1) * dt;
        if (startled) {
          b.y -= (1 - bd / 130) * 32 * dt;
        }
        b.wing += dt * (startled ? 11.5 : 5.2);
        if (b.x > width + 40) {
          b.x = -35;
          b.y = height * (0.12 + Math.random() * 0.3);
        }
        if (b.y < 18) b.y = 18;
        const flap = Math.sin(b.wing) * 4.2 * b.scale;
        const w = 9 * b.scale;
        ctx!.beginPath();
        ctx!.moveTo(b.x - w, b.y + flap);
        ctx!.quadraticCurveTo(b.x - w * 0.45, b.y - 3 * b.scale, b.x, b.y);
        ctx!.quadraticCurveTo(b.x + w * 0.45, b.y - 3 * b.scale, b.x + w, b.y + flap);
        ctx!.stroke();
      }
      ctx!.restore();
    }

    // 浮尘 / 樱瓣 / 森林萤光（加入指针切向气流旋涡）
    const isPetal = mode === 'sakura';
    for (const m of motes) {
      if (isPetal) {
        m.x += (22 + Math.sin(t * m.speed + m.phase) * 18) * dt;
        m.y += (26 + Math.cos(t * 0.8 + m.phase) * 8) * dt;
      } else {
        m.x += (m.vx + Math.sin(t * m.speed + m.phase) * 8) * dt;
        m.y += m.vy * 0.65 * dt;
      }

      if (pointerActive) {
        const dx = m.x - smoothPx;
        const dy = m.y - smoothPy;
        const dist = Math.hypot(dx, dy);
        if (dist < 130 && dist > 1) {
          const factor = 1 - dist / 130;
          const push = factor * 62 * dt;
          // 轻微切向旋涡 + 速度牵引
          m.x += ((dx / dist) * push) + (-dy / dist) * factor * 24 * dt + pvx * factor * 0.08 * dt;
          m.y += ((dy / dist) * push) + (dx / dist) * factor * 24 * dt + pvy * factor * 0.08 * dt;
        }
      }

      if (m.y < -12) {
        m.y = height + 10;
        m.x = Math.random() * width;
      } else if (m.y > height + 12) {
        m.y = -10;
        m.x = Math.random() * width;
      }
      if (m.x < -12) m.x = width + 10;
      else if (m.x > width + 12) m.x = -10;

      const twinkle = 0.55 + 0.45 * Math.sin(t * 1.9 + m.phase);
      if (isPetal) {
        ctx!.save();
        ctx!.translate(m.x, m.y);
        ctx!.rotate(t * m.speed + m.phase);
        ctx!.fillStyle = `rgba(255, 206, 222, ${(m.alpha * 0.95).toFixed(3)})`;
        ctx!.beginPath();
        ctx!.ellipse(0, 0, m.r * 1.8, m.r * 0.9, 0, 0, Math.PI * 2);
        ctx!.fill();
        ctx!.restore();
      } else {
        const rgb =
          mode === 'night'
            ? '202, 224, 255'
            : mode === 'forest'
              ? '212, 255, 198'
              : mode === 'sunset'
                ? '255, 214, 152'
                : '255, 245, 198';
        ctx!.fillStyle = `rgba(${rgb}, ${(m.alpha * twinkle).toFixed(3)})`;
        ctx!.beginPath();
        ctx!.arc(m.x, m.y, m.r, 0, Math.PI * 2);
        ctx!.fill();
      }
    }

    // 绘制鼠标流光尾迹粒子
    for (let i = trail.length - 1; i >= 0; i--) {
      const p = trail[i];
      p.life += dt;
      if (p.life >= p.maxLife) {
        trail.splice(i, 1);
        continue;
      }
      p.x += p.vx * dt;
      p.y += p.vy * dt;
      p.vx *= Math.exp(-3.2 * dt);
      p.vy *= Math.exp(-3.2 * dt);
      p.rot += p.vRot * dt;
      const ratio = 1 - p.life / p.maxLife;
      const alpha = ratio * (p.kind === 'petal' ? 0.85 : 0.92);

      if (p.kind === 'petal') {
        ctx!.save();
        ctx!.translate(p.x, p.y);
        ctx!.rotate(p.rot);
        ctx!.fillStyle = `rgba(${p.color}, ${alpha.toFixed(3)})`;
        ctx!.beginPath();
        ctx!.ellipse(0, 0, p.r * 1.65, p.r * 0.82, 0, 0, Math.PI * 2);
        ctx!.fill();
        ctx!.restore();
      } else {
        ctx!.fillStyle = `rgba(${p.color}, ${alpha.toFixed(3)})`;
        ctx!.beginPath();
        ctx!.arc(p.x, p.y, Math.max(0.5, p.r * (0.45 + 0.55 * ratio)), 0, Math.PI * 2);
        ctx!.fill();
      }
    }

    // 绘制活跃流星尾迹
    for (let i = meteors.length - 1; i >= 0; i--) {
      const mt = meteors[i];
      mt.life += dt;
      if (mt.life >= mt.maxLife) {
        meteors.splice(i, 1);
        continue;
      }
      mt.x += mt.vx * dt;
      mt.y += mt.vy * dt;
      const fade = 1 - mt.life / mt.maxLife;
      const mag = Math.hypot(mt.vx, mt.vy);
      const tx = mt.x - (mt.vx / mag) * mt.len;
      const ty = mt.y - (mt.vy / mag) * mt.len;
      const grad = ctx!.createLinearGradient(mt.x, mt.y, tx, ty);
      grad.addColorStop(0, `rgba(255, 252, 232, ${fade.toFixed(3)})`);
      grad.addColorStop(0.35, `rgba(176, 216, 255, ${(fade * 0.65).toFixed(3)})`);
      grad.addColorStop(1, 'rgba(176, 216, 255, 0)');
      ctx!.save();
      ctx!.strokeStyle = grad;
      ctx!.lineWidth = 2.4;
      ctx!.lineCap = 'round';
      ctx!.beginPath();
      ctx!.moveTo(mt.x, mt.y);
      ctx!.lineTo(tx, ty);
      ctx!.stroke();
      ctx!.fillStyle = `rgba(255, 255, 244, ${fade.toFixed(3)})`;
      ctx!.beginPath();
      ctx!.arc(mt.x, mt.y, 2.2, 0, Math.PI * 2);
      ctx!.fill();
      ctx!.restore();
    }

    rafId = requestAnimationFrame(tick);
  }

  const onPointerMove = (e: PointerEvent) => {
    const rect = canvas.getBoundingClientRect();
    const nx = e.clientX - rect.left;
    const ny = e.clientY - rect.top;
    if (pointerActive) {
      pvx = Math.max(-600, Math.min(600, (nx - pointerX) * 14));
      pvy = Math.max(-600, Math.min(600, (ny - pointerY) * 14));
    } else {
      smoothPx = nx;
      smoothPy = ny;
      lastEmitX = nx;
      lastEmitY = ny;
    }
    pointerActive = true;
    pointerX = nx;
    pointerY = ny;

    if (!reduced && Math.hypot(nx - lastEmitX, ny - lastEmitY) >= 18) {
      pushTrail(nx, ny, pvx * 0.35, pvy * 0.35, false);
      lastEmitX = nx;
      lastEmitY = ny;
    }
  };

  const onPointerLeave = () => {
    pointerActive = false;
    pointerX = -9999;
    pointerY = -9999;
    smoothPx = -9999;
    smoothPy = -9999;
    pvx = 0;
    pvy = 0;
  };

  const io = new IntersectionObserver(
    (entries) => {
      visible = Boolean(entries[0]?.isIntersecting);
      if (visible && !rafId && !reduced) {
        lastTs = performance.now();
        rafId = requestAnimationFrame(tick);
      }
    },
    { threshold: 0.02 }
  );

  resize();
  initParticles();
  io.observe(canvas);
  window.addEventListener('resize', resize, { passive: true });
  canvas.parentElement?.addEventListener('pointermove', onPointerMove, { passive: true });
  canvas.parentElement?.addEventListener('pointerleave', onPointerLeave, { passive: true });

  if (!reduced) {
    lastTs = performance.now();
    rafId = requestAnimationFrame(tick);
  } else if (mode === 'night') {
    for (const s of stars) {
      ctx.fillStyle = 'rgba(244,248,255,0.65)';
      ctx.beginPath();
      ctx.arc(s.x * width, s.y * height, s.r, 0, Math.PI * 2);
      ctx.fill();
    }
  }

  return {
    setMode(nextMode) {
      mode = nextMode;
    },
    spawnMeteor,
    spawnBurst,
    destroy() {
      visible = false;
      if (rafId) cancelAnimationFrame(rafId);
      io.disconnect();
      window.removeEventListener('resize', resize);
      canvas.parentElement?.removeEventListener('pointermove', onPointerMove);
      canvas.parentElement?.removeEventListener('pointerleave', onPointerLeave);
    }
  };
}
