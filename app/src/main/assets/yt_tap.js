(() => {
  if (window.__dlmsTap || window.top !== window || !/(^|\.)youtube\.com$/.test(location.hostname)) return;
  const T = window.__dlmsTap = {};
  let ac, input, out, an, nodes = [], shape = '', conf = '', tick = 0, busy = false;
  const vids = [], done = new WeakSet();
  const id = () => (location.href.match(/(?:[?&]v=|\/(?:shorts|live)\/)([\w-]{11})/) || [])[1] || '';
  const isMain = (v) => !!id() && !v.closest('#inline-preview-player');
  const main = () => vids.find((v) => v.isConnected && !v.paused && isMain(v)) || vids.find((v) => v.isConnected && isMain(v));
  const b64 = (u) => { let s = ''; for (let i = 0; i < u.length; i += 8192) s += String.fromCharCode.apply(null, u.subarray(i, i + 8192)); return btoa(s); };
  // DSP mlaku nang kene (thread audio), dadi ora ono jeda lan ora kresek
  const graph = () => {
    if (!ac) {
      ac = new (window.AudioContext || window.webkitAudioContext)({ latencyHint: 0.08 });
      input = ac.createGain(); out = ac.createGain(); out.gain.value = 0; out.connect(ac.destination);
    }
    if (ac.state !== 'running') ac.resume().catch(() => {});
    return ac.state === 'running';
  };
  const MAKE = { BiquadFilterNode: () => ac.createBiquadFilter(), GainNode: () => ac.createGain(), DelayNode: () => ac.createDelay(0.5),
    DynamicsCompressorNode: () => ac.createDynamicsCompressor(), AnalyserNode: () => ac.createAnalyser(), StereoPannerNode: () => ac.createStereoPanner() };
  const applyDsp = () => {
    const s = window.DlmsYT.dsp();
    if (!ac || s === conf) return;
    conf = s;
    if (!s) { out.gain.setTargetAtTime(0, ac.currentTime, 0.02); return; }
    const d = JSON.parse(s), key = d.nodes.map((n) => n.c).join();
    if (key !== shape) {
      shape = key; input.disconnect(); nodes.forEach((n) => n.disconnect());
      nodes = d.nodes.map((n) => MAKE[n.c]());
      nodes.reduce((a, n) => (a.connect(n), n), input).connect(out);
      an = nodes.find((n) => n.fftSize);
    }
    d.nodes.forEach((n, i) => {
      const x = nodes[i];
      if (n.type) x.type = n.type;
      if (n.fft) { x.fftSize = n.fft; x.smoothingTimeConstant = n.sm; }
      for (const k in n.p) x[k].setTargetAtTime(n.p[k], ac.currentTime, 0.02);
    });
    out.gain.setTargetAtTime(d.out, ac.currentTime, 0.02);
  };
  const hook = (v) => {
    if (v.__bad) return;
    if (!done.has(v)) {
      if (!graph()) { v.muted = true; return; }
      done.add(v);
      try { ac.createMediaElementSource(v).connect(input); vids.push(v); }
      catch (e) { v.__bad = true; v.muted = true; return; }
    }
    if (isMain(v) && v.__src !== v.currentSrc) { v.__src = v.currentSrc; v.muted = false; v.volume = 1; }
  };
  T.cmd = (c) => {
    const v = main(); if (!v) return;
    if (c === 'pause' || (c === 'toggle' && !v.paused)) v.pause(); else v.play();
  };
  document.addEventListener('playing', (e) => { if (e.target.tagName === 'VIDEO') hook(e.target); }, true);
  // iklan: banner didelikne, iklan video dibisukne terus dilompati
  let sheet;
  const skipAds = () => {
    if (!sheet) {
      try {
        sheet = new CSSStyleSheet();
        sheet.replaceSync('ytm-promoted-sparkles-web-renderer,ytm-promoted-sparkles-text-search-renderer,ytm-promoted-video-renderer,ytm-companion-ad-renderer,ytm-companion-slot,ad-slot-renderer,ytd-ad-slot-renderer,ytd-in-feed-ad-layout-renderer,ytd-display-ad-renderer,ytd-promoted-sparkles-web-renderer,#masthead-ad,#player-ads,.ytp-ad-overlay-container{display:none!important}');
      } catch (e) { sheet = null; }
    }
    if (sheet && !document.adoptedStyleSheets.includes(sheet)) document.adoptedStyleSheets = [...document.adoptedStyleSheets, sheet];
    let ad = false;
    document.querySelectorAll('video').forEach((v) => {
      if (v.closest('.ad-showing')) {
        ad = true;
        if (isFinite(v.duration) && v.duration > 0) {
          v.__ad = true; v.playbackRate = 16;
          if (v.currentTime < v.duration - 0.5) v.currentTime = v.duration - 0.1;
          if (v.paused) v.play().catch(() => {});
        }
      } else if (v.__ad) { v.__ad = false; v.playbackRate = 1; }
    });
    document.querySelectorAll('.ytp-ad-skip-button,.ytp-ad-skip-button-modern,.ytp-skip-ad-button').forEach((b) => b.click());
    if (input) input.gain.value = ad ? 0 : 1;
  };
  let fb, wb;
  const cv = document.createElement('canvas'), g = cv.getContext('2d');
  setInterval(() => {
    document.querySelectorAll('video').forEach((v) => { if (!v.paused) hook(v); });
    const y = window.DlmsYT; if (!y) return;
    const v = main(); tick++;
    if (ac && ac.state !== 'running') ac.resume().catch(() => {}); // bar ditelpon/ditinggal, swara urip maneh
    if (tick % 3 === 0) applyDsp();
    if (tick % 2 === 0) skipAds();
    if (an && vids.some((x) => x.isConnected && !x.paused)) {
      if (!fb || fb.length !== an.frequencyBinCount) { fb = new Uint8Array(an.frequencyBinCount); wb = new Uint8Array(an.fftSize); }
      an.getByteFrequencyData(fb); an.getByteTimeDomainData(wb);
      y.levels(b64(fb), b64(wb));
    }
    if (tick % 8 === 0) y.state(JSON.stringify({ id: id(), playing: !!v && !v.paused }));
    if (v && v.videoWidth && (!v.paused || tick % 16 === 0) && !busy && y.wantFrame()) {
      const k = Math.min(426 / v.videoWidth, 426 / v.videoHeight);
      cv.width = v.videoWidth * k; cv.height = v.videoHeight * k;
      g.drawImage(v, 0, 0, cv.width, cv.height);
      busy = true; // toBlob ora ngganjel audio
      cv.toBlob((b) => {
        if (!b) { busy = false; return; }
        const f = new FileReader();
        f.onload = () => { busy = false; y.frame(f.result.slice(23)); };
        f.readAsDataURL(b);
      }, 'image/jpeg', 0.6);
    }
  }, 45);
})();
