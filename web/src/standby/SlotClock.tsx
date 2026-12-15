import { memo, useMemo, useEffect, useRef, useState, type ReactNode } from 'react';

// 0..9 plus a trailing 0 so 9->0 (or 5->0 / 3->0) rolls forward instead of rewinding backward.
const REEL_DIGITS = [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 0] as const;
const CELL_PERCENT = 100 / REEL_DIGITS.length;

const DigitReel = memo(function DigitReel({
  digit,
  staggerMs,
}: {
  digit: number;
  staggerMs: number;
}) {
  const safe = Number.isFinite(digit) ? Math.max(0, Math.min(9, Math.floor(digit))) : 0;
  const prevRef = useRef(safe);
  const [index, setIndex] = useState(safe);
  const [instant, setInstant] = useState(false);

  useEffect(() => {
    const prev = prevRef.current;
    prevRef.current = safe;
    if (prev === safe) return;

    // When wrapping forward to 0 (e.g. 9->0, 5->0, 2->0), roll into trailing cell 10, then snap to 0.
    if (safe === 0 && prev >= 2) {
      setInstant(false);
      setIndex(10);
      return;
    }

    setInstant(false);
    setIndex(safe);
  }, [safe]);

  const handleTransitionEnd = () => {
    if (index === 10) {
      setInstant(true);
      setIndex(0);
    }
  };

  useEffect(() => {
    if (!instant) return;
    const id = requestAnimationFrame(() => setInstant(false));
    return () => cancelAnimationFrame(id);
  }, [instant]);

  return (
    <span className="sb-digit-window" aria-hidden="true">
      <span
        className={`sb-digit-reel${instant ? ' sb-digit-reel--instant' : ''}`}
        style={{
          transform: `translate3d(0, ${-index * CELL_PERCENT}%, 0)`,
          transitionDelay: instant ? '0ms' : `${staggerMs}ms`,
        }}
        onTransitionEnd={handleTransitionEnd}
      >
        {REEL_DIGITS.map((n, cellIdx) => (
          <span key={cellIdx} className="sb-digit-cell">
            {n}
          </span>
        ))}
      </span>
    </span>
  );
});

export function SlotClock({
  now, english, timeZone,
  preset = 'corner',
  showDate = true,
  compactMeta,
}: {
  now: Date;
  english: boolean;
  timeZone: string;
  preset?: 'corner' | 'center';
  showDate?: boolean;
  compactMeta?: ReactNode;
}) {
  const timeFormatter = useMemo(() => new Intl.DateTimeFormat('en-GB', {
    timeZone, hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
  }), [timeZone]);
  const dateFormatter = useMemo(() => new Intl.DateTimeFormat(english ? 'en-GB' : 'pl-PL', {
    timeZone, weekday: 'long', day: 'numeric', month: 'long',
  }), [english, timeZone]);
  const formatted = timeFormatter.format(now);
  const [hStr = '00', mStr = '00'] = formatted.split(':');
  const h1 = Number(hStr[0] ?? '0');
  const h2 = Number(hStr[1] ?? '0');
  const m1 = Number(mStr[0] ?? '0');
  const m2 = Number(mStr[1] ?? '0');

  return (
    <div className={`sb-clock sb-clock--${preset}`}>
      <time
        className="sb-slot-time"
        dateTime={now.toISOString()}
        aria-label={formatted}
      >
        <DigitReel digit={h1} staggerMs={0} />
        <DigitReel digit={h2} staggerMs={28} />
        <span className="sb-colon" aria-hidden="true">:</span>
        <DigitReel digit={m1} staggerMs={56} />
        <DigitReel digit={m2} staggerMs={84} />
      </time>
      {(showDate || compactMeta) && (
        <div className="sb-clock-meta">
          {showDate && <span>{dateFormatter.format(now)}</span>}
          {showDate && compactMeta && <span className="sb-sep" aria-hidden="true">·</span>}
          {compactMeta}
        </div>
      )}
    </div>
  );
}
