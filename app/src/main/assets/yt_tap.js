(() => {
  if (window.__dlmsTap || window.top !== window || !/(^|\.)youtube\.com$/.test(location.hostname)) return;
  const T = window.__dlmsTap = {};
  let ac, proc, tick = 0;
  const vids = [], done = new WeakSet();
  const id = () => (location.href.match(/(?:[?&]v=|\/(?:shorts|live)\/)([\w-]{11})/) || [])[1] || '';
  const isMain = (v) => !!id() && !v.closest('#inline-preview-player');
  const main = () => vids.find((v) => v.isConnected && !v.paused && isMain(v)) || vids.find((v) => v.isConnected && isMain(v));
  const b64 = (u) => { let s = ''; for (let i = 0; i < u.length; i += 8192) s += String.fromCharCode.apply(null, u.subarray(i, i + 8192)); return btoa(s); };
  const graph = () => {
    if (!ac) {
      ac = new (window.AudioContext || window.webkitAudioContext)();
      proc = ac.createScriptProcessor(2048, 2, 2);
      proc.onaudioprocess = (e) => {
        const l = e.inputBuffer.getChannelData(0), r = e.inputBuffer.getChannelData(1);
        const p = new Int16Array(l.length * 2);
        let any = 0;
        for (let i = 0; i < l.length; i++) {
          p[2 * i] = Math.max(-1, Math.min(1, l[i])) * 32767;
          p[2 * i + 1] = Math.max(-1, Math.min(1, r[i])) * 32767;
          any |= p[2 * i] | p[2 * i + 1];
        }
        if (any && window.DlmsYT) window.DlmsYT.pcm(b64(new Uint8Array(p.buffer)), ac.sampleRate);
      };
      proc.connect(ac.destination); // output kosong: swara mung metu liwat DLMS
    }
    if (ac.state !== 'running') ac.resume().catch(() => {});
    return ac.state === 'running';
  };
  const hook = (v) => {
    if (v.__bad) return;
    if (!done.has(v)) {
      if (!graph()) { v.muted = true; return; }
      done.add(v);
      try { ac.createMediaElementSource(v).connect(proc); vids.push(v); }
      catch (e) { v.__bad = true; v.muted = true; return; }
    }
    if (isMain(v) && v.__src !== v.currentSrc) { v.__src = v.currentSrc; v.muted = false; v.volume = 1; }
  };
  T.cmd = (c) => {
    const v = main(); if (!v) return;
    if (c === 'pause' || (c === 'toggle' && !v.paused)) v.pause(); else v.play();
  };
  document.addEventListener('playing', (e) => { if (e.target.tagName === 'VIDEO') hook(e.target); }, true);
  const cv = document.createElement('canvas'), g = cv.getContext('2d');
  setInterval(() => {
    document.querySelectorAll('video').forEach((v) => { if (!v.paused) hook(v); });
    const y = window.DlmsYT; if (!y) return;
    const v = main(); tick++;
    if (tick % 4 === 0) y.state(JSON.stringify({ id: id(), playing: !!v && !v.paused }));
    if (v && v.videoWidth && (!v.paused || tick % 8 === 0) && y.wantFrame()) {
      const k = Math.min(426 / v.videoWidth, 426 / v.videoHeight);
      cv.width = v.videoWidth * k; cv.height = v.videoHeight * k;
      g.drawImage(v, 0, 0, cv.width, cv.height);
      y.frame(cv.toDataURL('image/jpeg', 0.6).slice(23));
    }
  }, 66);
})();
