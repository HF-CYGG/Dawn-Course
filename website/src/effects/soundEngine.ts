/* 轻柔物理微触感音效引擎（纯 Web Audio API 代码合成，零外链音频文件）：
 * 默认静音，仅在用户主动开启顶栏音效开关后才会发声，所有音色控制在 15–120ms 极轻柔包络内。
 */

class SoundEngine {
  private ctx: AudioContext | null = null;
  private enabled = false;

  /** 查询当前是否已开启音效 */
  public isEnabled(): boolean {
    return this.enabled;
  }

  /** 切换音效开关状态（必须在用户点击手势内调用以合法唤醒 AudioContext） */
  public toggle(): boolean {
    this.enabled = !this.enabled;
    if (this.enabled) {
      this.ensureCtx();
      this.playSwitch();
    }
    return this.enabled;
  }

  private ensureCtx(): AudioContext | null {
    if (!this.enabled) return null;
    if (typeof window === 'undefined') return null;
    const Ctor = window.AudioContext || (window as unknown as { webkitAudioContext?: typeof AudioContext }).webkitAudioContext;
    if (!Ctor) return null;
    if (!this.ctx) {
      this.ctx = new Ctor();
    }
    if (this.ctx.state === 'suspended') {
      void this.ctx.resume();
    }
    return this.ctx;
  }

  private playTone(
    freq: number,
    endFreq: number,
    duration: number,
    volume: number,
    type: OscillatorType = 'sine',
    delay = 0
  ): void {
    const ctx = this.ensureCtx();
    if (!ctx) return;
    const now = ctx.currentTime + delay;
    const osc = ctx.createOscillator();
    const gain = ctx.createGain();
    osc.type = type;
    osc.frequency.setValueAtTime(freq, now);
    if (endFreq !== freq) {
      osc.frequency.exponentialRampToValueAtTime(Math.max(40, endFreq), now + duration);
    }
    gain.gain.setValueAtTime(0.0001, now);
    gain.gain.linearRampToValueAtTime(volume, now + Math.min(0.012, duration * 0.25));
    gain.gain.exponentialRampToValueAtTime(0.0001, now + duration);
    osc.connect(gain);
    gain.connect(ctx.destination);
    osc.start(now);
    osc.stop(now + duration + 0.02);
  }

  private lastTick = 0;

  /** 刻度 / 滑块精密微响（带 38ms 节流避免拖动刺耳） */
  public playTick(): void {
    if (!this.enabled) return;
    const now = performance.now();
    if (now - this.lastTick < 38) return;
    this.lastTick = now;
    this.playTone(980, 620, 0.024, 0.028, 'sine');
  }

  /** 日历翻牌 / 卡片轻敲 */
  public playFlip(): void {
    if (!this.enabled) return;
    this.playTone(320, 560, 0.055, 0.045, 'triangle');
    this.playTone(680, 520, 0.045, 0.02, 'sine', 0.025);
  }

  /** 拖拽调课落位成功双音和弦 */
  public playDrop(): void {
    if (!this.enabled) return;
    this.playTone(523.25, 523.25, 0.14, 0.05, 'sine', 0);
    this.playTone(659.25, 659.25, 0.16, 0.045, 'sine', 0.05);
    this.playTone(783.99, 783.99, 0.22, 0.036, 'sine', 0.1);
  }

  /** 教务激光扫描柔和泛音 */
  public playScan(): void {
    if (!this.enabled) return;
    this.playTone(360, 820, 0.24, 0.032, 'sine', 0);
    this.playTone(540, 1080, 0.22, 0.02, 'triangle', 0.04);
  }

  /** NFC 碰一碰 / 雷达波纹清脆回响 */
  public playRipple(): void {
    if (!this.enabled) return;
    this.playTone(640, 960, 0.12, 0.045, 'sine', 0);
    this.playTone(960, 1280, 0.16, 0.03, 'sine', 0.07);
  }

  /** 画廊扇面拨动 / 模式切换轻声 */
  public playSwitch(): void {
    if (!this.enabled) return;
    this.playTone(460, 620, 0.06, 0.034, 'sine');
  }
}

export const soundEngine = new SoundEngine();
