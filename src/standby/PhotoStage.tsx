import { useEffect, useMemo, useRef, useState } from 'react';
import type { DisplayPreferences } from '../features/cloud/schema';

const DEFAULT_INTERVAL_MS = 3 * 60 * 60 * 1000; // 3 hours
const FADE_DURATION_MS = 700;
const DECODE_TIMEOUT_MS = 12_000;
const RETRY_DELAY_MS = 25_000;

export interface PhotoStageConfig {
  assetIds: string[];
  intervalMs: number;
  fit: 'cover' | 'contain';
}

export function extractPhotoStageConfig(background: DisplayPreferences['screensaver']['background']): PhotoStageConfig {
  if (background.kind === 'image') {
    return { assetIds: [background.assetId], intervalMs: DEFAULT_INTERVAL_MS, fit: 'cover' };
  }
  if (background.kind === 'slideshow') {
    return {
      assetIds: background.assetIds,
      intervalMs: Math.max(5_000, background.intervalSeconds * 1000),
      fit: background.fit,
    };
  }
  return { assetIds: [], intervalMs: DEFAULT_INTERVAL_MS, fit: 'cover' };
}

export function PhotoStage({ config }: { config: PhotoStageConfig }) {
  const containerRef = useRef<HTMLDivElement>(null);
  const [hasPhoto, setHasPhoto] = useState(false);

  // Stable serialized key so unrelated settings/weather polls never restart the photo player.
  const configKey = useMemo(
    () => `${config.fit}|${config.intervalMs}|${config.assetIds.join(',')}`,
    [config.assetIds, config.fit, config.intervalMs],
  );

  useEffect(() => {
    const container = containerRef.current;
    if (!container) return;

    const ids = config.assetIds;
    if (!ids.length) {
      container.replaceChildren();
      setHasPhoto(false);
      return;
    }

    let cancelled = false;
    let displayed: HTMLImageElement | null = null;
    const timers = new Set<number>();
    const waiters = new Set<() => void>();
    const trackedImages = new Set<HTMLImageElement>();

    const delay = (ms: number) =>
      new Promise<void>(resolve => {
        const done = () => {
          waiters.delete(done);
          resolve();
        };
        waiters.add(done);
        const id = window.setTimeout(() => {
          timers.delete(id);
          done();
        }, ms);
        timers.add(id);
      });

    const decodeImage = async (assetId: string): Promise<HTMLImageElement | null> => {
      const img = new Image();
      trackedImages.add(img);
      img.className = 'sb-photo-img';
      img.alt = '';
      img.decoding = 'async';
      img.setAttribute('aria-hidden', 'true');
      img.style.objectFit = config.fit;
      img.src = `/ramka/api/background/${assetId}`;

      let timeoutId = 0;
      let cancelReject = () => {};
      const cancelPromise = new Promise<never>((_, reject) => {
        cancelReject = () => reject(new Error('cancelled'));
        waiters.add(cancelReject);
      });

      try {
        await Promise.race([
          img.decode(),
          cancelPromise,
          new Promise<never>((_, reject) => {
            timeoutId = window.setTimeout(() => reject(new Error('timeout')), DECODE_TIMEOUT_MS);
            timers.add(timeoutId);
          }),
        ]);
        if (cancelled) {
          img.src = '';
          trackedImages.delete(img);
          return null;
        }
        return img;
      } catch {
        img.src = '';
        trackedImages.delete(img);
        return null;
      } finally {
        window.clearTimeout(timeoutId);
        timers.delete(timeoutId);
        waiters.delete(cancelReject);
      }
    };

    const run = async () => {
      let cursor = 0;
      let consecutiveFailures = 0;

      while (!cancelled) {
        const assetId = ids[cursor];
        cursor = (cursor + 1) % ids.length;
        if (!assetId) break;

        const nextImg = await decodeImage(assetId);
        if (cancelled) break;

        if (!nextImg) {
          consecutiveFailures++;
          // Never permanently blacklist: if a full pass fails (e.g. Wi-Fi drop), wait gently and try again.
          if (consecutiveFailures >= ids.length) {
            consecutiveFailures = 0;
            await delay(RETRY_DELAY_MS);
          } else {
            await delay(1_500);
          }
          continue;
        }

        consecutiveFailures = 0;
        const previous = displayed;
        const reducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
        const shouldFade = Boolean(previous) && !reducedMotion;

        nextImg.style.opacity = shouldFade ? '0' : '1';
        nextImg.style.transitionDuration = shouldFade ? `${FADE_DURATION_MS}ms` : '0ms';
        container.appendChild(nextImg);
        displayed = nextImg;
        setHasPhoto(true);

        if (previous) {
          if (shouldFade) {
            // Two frames so the browser commits initial opacity: 0 before fading in.
            await delay(32);
            if (cancelled) break;
            nextImg.style.opacity = '1';
            await delay(FADE_DURATION_MS + 40);
            if (cancelled) break;
          }
          previous.remove();
          previous.src = '';
          trackedImages.delete(previous);
        }

        if (ids.length === 1) break;
        await delay(config.intervalMs);
      }
    };

    void run();

    return () => {
      cancelled = true;
      timers.forEach(id => window.clearTimeout(id));
      waiters.forEach(fn => fn());
      trackedImages.forEach(img => {
        img.remove();
        img.src = '';
      });
      trackedImages.clear();
    };
  }, [configKey]);

  return (
    <div className={`sb-stage${hasPhoto ? ' sb-stage--photo' : ''}`} aria-hidden="true">
      <div className="sb-ambient-backdrop">
        <div className="sb-ambient-horizon" />
      </div>
      <div ref={containerRef} className="sb-photo-layer" />
      <div className="sb-scrim" />
    </div>
  );
}
