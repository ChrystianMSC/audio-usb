// Recebe PCM int16 intercalado e toca com buffer pequeno, controlando a latência.
class PcmPlayer extends AudioWorkletProcessor {
  constructor(options) {
    super();
    const { srcRate, channels } = options.processorOptions;
    this.srcRate = srcRate;
    this.channels = channels;
    this.step = srcRate / sampleRate;          // reamostragem se o celular não aceitar a taxa do PC
    this.size = srcRate * 2;                   // 2 s de capacidade
    this.L = new Float32Array(this.size);
    this.R = new Float32Array(this.size);
    this.w = 0;                                // posição de escrita (inteira, cresce sempre)
    this.r = 0;                                // posição de leitura (fracionária)
    this.minTarget = 0.03;                     // mínimo escolhido pelo usuário (s)
    this.target = 0.03;                        // alvo atual, adaptativo (s)
    this.stableFrames = 0;                     // tempo sem falhas, em frames de saída
    this.playing = false;
    this.underruns = 0;
    this.tick = 0;

    this.port.onmessage = e => {
      if (e.data instanceof ArrayBuffer) this.push(new Int16Array(e.data));
      else if (e.data.target) this.minTarget = this.target = e.data.target;
    };
  }

  buffered() { return (this.w - this.r) / this.srcRate; }

  push(pcm) {
    const ch = this.channels, n = pcm.length / ch | 0;
    for (let i = 0; i < n; i++) {
      const idx = (this.w + i) % this.size;
      const l = pcm[i * ch] / 32768;
      this.L[idx] = l;
      this.R[idx] = ch > 1 ? pcm[i * ch + 1] / 32768 : l;
    }
    this.w += n;
    // Se acumulou atraso demais (ex.: celular engasgou), pula para perto do alvo.
    const max = this.target + 0.04;
    if (this.buffered() > max) this.r = this.w - this.target * this.srcRate;
    if (!this.playing && this.buffered() >= this.target) this.playing = true;
  }

  process(_inputs, outputs) {
    const out = outputs[0], oL = out[0], oR = out[1] || out[0];
    const frames = oL.length;
    if (this.playing && this.w - this.r < frames * this.step + 2) {
      this.playing = false;                    // acabou o buffer: espera reencher
      this.underruns++;
      this.target = Math.min(this.target + 0.01, 0.3);   // rede/USB instável: aumenta o colchão
      this.stableFrames = 0;
    }
    // Estável por 5 s: tenta reduzir o atraso um pouco.
    if (this.playing && (this.stableFrames += frames) > sampleRate * 5) {
      this.stableFrames = 0;
      this.target = Math.max(this.minTarget, this.target - 0.005);
    }
    if (this.playing) {
      // Correção suave de deriva de clock: acelera/desacelera até ±0,5%.
      const err = this.buffered() - this.target;
      const step = this.step * (1 + Math.max(-0.005, Math.min(0.005, err * 0.25)));
      for (let i = 0; i < frames; i++) {
        const i0 = Math.floor(this.r), f = this.r - i0;
        const a = i0 % this.size, b = (i0 + 1) % this.size;
        oL[i] = this.L[a] + (this.L[b] - this.L[a]) * f;
        oR[i] = this.R[a] + (this.R[b] - this.R[a]) * f;
        this.r += step;
      }
    } else {
      oL.fill(0); if (oR !== oL) oR.fill(0);
    }
    if (++this.tick % 50 === 0) this.port.postMessage({ buffered: this.buffered(), target: this.target, underruns: this.underruns });
    return true;
  }
}
registerProcessor('pcm-player', PcmPlayer);
