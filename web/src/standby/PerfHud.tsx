import { memo, useEffect, useRef } from 'react';

// Zero-re-render live FPS & frame-time HUD, mounted only when ?perf=1 is in the URL.
export const PerfHud = memo(function PerfHud() {
  const elRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    let rafId = 0;
    let lastTs = performance.now();
    let windowStart = lastTs;
    const deltas: number[] = [];

    const tick = (nowTs: number) => {
      const dt = nowTs - lastTs;
      lastTs = nowTs;
      if (dt > 0 && dt < 1000) {
        deltas.push(dt);
      }

      if (nowTs - windowStart >= 500) {
        const el = elRef.current;
        if (el && deltas.length > 0) {
          const sum = deltas.reduce((acc, v) => acc + v, 0);
          const avg = sum / deltas.length;
          const fps = Math.min(120, Math.round(1000 / avg));
          deltas.sort((a, b) => a - b);
          const p95 = deltas[Math.min(deltas.length - 1, Math.floor(deltas.length * 0.95))]!;
          el.textContent = `${fps} fps · avg ${avg.toFixed(1)}ms · p95 ${p95.toFixed(1)}ms`;
          el.dataset.level = fps >= 55 ? 'ok' : fps >= 35 ? 'warn' : 'bad';
        }
        deltas.length = 0;
        windowStart = nowTs;
      }

      rafId = window.requestAnimationFrame(tick);
    };

    rafId = window.requestAnimationFrame(tick);
    return () => window.cancelAnimationFrame(rafId);
  }, []);

  return (
    <div ref={elRef} className="sb-perf-hud" data-level="ok" aria-hidden="true">
      -- fps
    </div>
  );
});
