import { shortcutDefaults } from '../features/cloud/household';
import { memo, useEffect, useRef, useState } from 'react';
import lunch from '../../native/kiosk/res/drawable-nodpi/note_lunch.png';
import laundry from '../../native/kiosk/res/drawable-nodpi/note_laundry.png';
import dishes from '../../native/kiosk/res/drawable-nodpi/note_dishes.png';
import heart from '../../native/kiosk/res/drawable-nodpi/note_heart.png';
import type { FrameNote } from '../features/cloud/schema';

const PAPER_BG = '#fff6d6';

const icons = [lunch, laundry, dishes, heart];

const INK_COLORS = ['#1c1917', '#dc2626', '#0284c7'] as const;
const MAX_STROKES = 40;

interface Stroke {
  color: string;
  eraser: boolean;
  points: [number, number][];
}

function fillPaper(ctx: CanvasRenderingContext2D, width: number, height: number) {
  ctx.fillStyle = PAPER_BG;
  ctx.fillRect(0, 0, width, height);
}

function replayStrokes(ctx: CanvasRenderingContext2D, width: number, height: number, strokes: Stroke[]) {
  fillPaper(ctx, width, height);
  ctx.lineCap = 'round';
  ctx.lineJoin = 'round';
  for (const stroke of strokes) {
    const color = stroke.eraser ? PAPER_BG : stroke.color;
    ctx.strokeStyle = color;
    ctx.fillStyle = color;
    ctx.lineWidth = stroke.eraser ? 20 : 5;
    if (stroke.points.length === 1) {
      const [x, y] = stroke.points[0]!;
      ctx.beginPath();
      ctx.arc(x, y, stroke.eraser ? 10 : 2.5, 0, Math.PI * 2);
      ctx.fill();
    } else if (stroke.points.length > 1) {
      ctx.beginPath();
      ctx.moveTo(stroke.points[0]![0], stroke.points[0]![1]);
      for (let i = 1; i < stroke.points.length; i++) {
        ctx.lineTo(stroke.points[i]![0], stroke.points[i]![1]);
      }
      ctx.stroke();
    }
  }
}

export const NoteComposer = memo(function NoteComposer({
  open,
  onSave,
  saving,
  english,
  shortcuts,
  onClose,
}: {
  open: boolean;
  onSave: (note: FrameNote) => Promise<boolean>;
  saving: boolean;
  english: boolean;
  shortcuts?: string[];
  onClose: () => void;
}) {
  const [custom, setCustom] = useState('');
  const [hours, setHours] = useState<number>(6);
  const [ink, setInk] = useState<string>(INK_COLORS[0]);
  const [tool, setTool] = useState<'pen' | 'eraser'>('pen');
  const [strokeCount, setStrokeCount] = useState(0);

  const canvasRef = useRef<HTMLCanvasElement>(null);
  const ctxRef = useRef<CanvasRenderingContext2D | null>(null);
  const strokesRef = useRef<Stroke[]>([]);
  const activeStrokeRef = useRef<Stroke | null>(null);
  const rectRef = useRef<DOMRect | null>(null);

  const hasDrawing = strokeCount > 0;

  useEffect(() => {
    if (!open || saving) return;
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') onClose();
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [open, onClose, saving]);

  const getCtx = () => {
    if (ctxRef.current) return ctxRef.current;
    const canvas = canvasRef.current;
    if (!canvas) return null;
    // Opaque 2D context skips per-frame alpha blending on Mali-400 MP and avoids broken desynchronized buffers.
    const ctx = canvas.getContext('2d', { alpha: false }) ?? canvas.getContext('2d');
    if (ctx) {
      ctx.lineCap = 'round';
      ctx.lineJoin = 'round';
      fillPaper(ctx, canvas.width, canvas.height);
      ctxRef.current = ctx;
    }
    return ctx;
  };

  useEffect(() => {
    if (open) {
      getCtx();
    }
  }, [open]);

  const undo = () => {
    const canvas = canvasRef.current;
    const ctx = getCtx();
    if (!canvas || !ctx || !strokesRef.current.length) return;
    strokesRef.current.pop();
    replayStrokes(ctx, canvas.width, canvas.height, strokesRef.current);
    setStrokeCount(strokesRef.current.length);
  };

  const clearCanvas = () => {
    const canvas = canvasRef.current;
    const ctx = getCtx();
    if (!canvas || !ctx) return;
    fillPaper(ctx, canvas.width, canvas.height);
    strokesRef.current = [];
    activeStrokeRef.current = null;
    setStrokeCount(0);
  };

  const toCanvasPoint = (clientX: number, clientY: number): [number, number] => {
    const canvas = canvasRef.current!;
    const rect = rectRef.current ?? canvas.getBoundingClientRect();
    return [
      ((clientX - rect.left) / rect.width) * canvas.width,
      ((clientY - rect.top) / rect.height) * canvas.height,
    ];
  };

  const onPointerDown = (event: React.PointerEvent<HTMLCanvasElement>) => {
    const canvas = canvasRef.current;
    const ctx = getCtx();
    if (!canvas || !ctx) return;
    event.currentTarget.setPointerCapture(event.pointerId);
    rectRef.current = canvas.getBoundingClientRect();

    const pt = toCanvasPoint(event.clientX, event.clientY);
    const eraser = tool === 'eraser';
    const stroke: Stroke = { color: ink, eraser, points: [pt] };
    strokesRef.current.push(stroke);
    if (strokesRef.current.length > MAX_STROKES) strokesRef.current.shift();
    activeStrokeRef.current = stroke;

    const drawColor = eraser ? PAPER_BG : ink;
    ctx.fillStyle = drawColor;
    ctx.strokeStyle = drawColor;
    ctx.lineWidth = eraser ? 20 : 5;
    ctx.beginPath();
    ctx.arc(pt[0], pt[1], eraser ? 10 : 2.5, 0, Math.PI * 2);
    ctx.fill();
  };

  const onPointerMove = (event: React.PointerEvent<HTMLCanvasElement>) => {
    const stroke = activeStrokeRef.current;
    const ctx = ctxRef.current;
    if (!stroke || !ctx) return;

    const native = event.nativeEvent;
    const samples = typeof native.getCoalescedEvents === 'function' ? native.getCoalescedEvents() : null;
    const events = samples && samples.length > 0 ? samples : [native];

    let prev = stroke.points[stroke.points.length - 1]!;
    let drew = false;
    ctx.beginPath();
    ctx.moveTo(prev[0], prev[1]);

    for (const sample of events) {
      const pt = toCanvasPoint(sample.clientX, sample.clientY);
      // Skip sub-pixel jitter to cut draw calls on weak CPUs.
      if (Math.abs(pt[0] - prev[0]) < 1.5 && Math.abs(pt[1] - prev[1]) < 1.5) continue;
      stroke.points.push(pt);
      ctx.lineTo(pt[0], pt[1]);
      prev = pt;
      drew = true;
    }

    if (drew) ctx.stroke();
  };

  const onPointerUp = () => {
    if (!activeStrokeRef.current) return;
    activeStrokeRef.current = null;
    rectRef.current = null;
    setStrokeCount(strokesRef.current.length);
  };

  const commitText = async (text: string) => {
    const trimmed = text.trim();
    if (!trimmed) return;
    const expiresAt = hours ? new Date(Date.now() + hours * 3_600_000).toISOString() : null;
    if (!await onSave({ text: trimmed.slice(0, 160), expiresAt })) return;
    setCustom('');
    clearCanvas();
    onClose();
  };

  const commitDrawing = async () => {
    const canvas = canvasRef.current;
    if (!canvas || !hasDrawing) return;
    const dataUrl = canvas.toDataURL('image/png');
    const expiresAt = hours ? new Date(Date.now() + hours * 3_600_000).toISOString() : null;
    if (!await onSave({ drawing: dataUrl, expiresAt })) return;
    clearCanvas();
    onClose();
  };

  return (
    <div
      className="sb-overlay-backdrop"
      data-open={open}
      role="dialog"
      aria-modal={open ? 'true' : undefined}
      aria-hidden={!open}
      aria-label={english ? 'Leave a note' : 'Zostaw karteczkę'}
      inert={saving}
      onClick={onClose}
    >
      <div className="sb-overlay-sheet sb-note-sheet" onClick={e => e.stopPropagation()}>
        <header className="sb-note-head">
          <h2 className="sb-note-title">{english ? 'Leave a note' : 'Zostaw karteczkę'}</h2>
          <div className="sb-note-ttl" role="group" aria-label={english ? 'Show for' : 'Czas wyświetlania'}>
            {[
              { label: english ? 'Forever' : 'Na zawsze', value: 0 },
              { label: '6 h', value: 6 },
              { label: '24 h', value: 24 },
            ].map(opt => (
              <button
                key={opt.value}
                type="button"
                className="sb-ttl-btn"
                aria-pressed={hours === opt.value}
                data-active={hours === opt.value}
                onClick={() => setHours(opt.value)}
              >
                {opt.value === 0 && (
                  <svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.4" aria-hidden="true">
                    <path d="M6.5 7C.3 7 .3 17 6.5 17S13 7 17.5 7C23.7 7 23.7 17 17.5 17S11 7 6.5 7Z" />
                  </svg>
                )}
                {opt.label}
              </button>
            ))}
          </div>
        </header>

        <div className="sb-note-layout">
          <div className="sb-sticky-pad-wrap">
            <canvas
              ref={canvasRef}
              width={300}
              height={300}
              className="sb-sticky-canvas"
              onPointerDown={onPointerDown}
              onPointerMove={onPointerMove}
              onPointerUp={onPointerUp}
              onPointerCancel={onPointerUp}
            />
            <div className="sb-sticky-tools">
              <div className="sb-ink-dots">
                {INK_COLORS.map(color => (
                  <button
                    key={color}
                    type="button"
                    className="sb-ink-dot"
                    data-active={tool === 'pen' && ink === color}
                    style={{ background: color }}
                    aria-label={`${english ? 'Colour' : 'Kolor'} ${color}`}
                    onClick={() => {
                      setInk(color);
                      setTool('pen');
                    }}
                  />
                ))}
                <button
                  type="button"
                  className="sb-mini-tool"
                  data-active={tool === 'eraser'}
                  onClick={() => setTool(prev => (prev === 'eraser' ? 'pen' : 'eraser'))}
                  aria-label={english ? 'Eraser' : 'Gumka'}
                >
                  {english ? 'Eraser' : 'Gumka'}
                </button>
              </div>
              <div className="sb-sticky-actions">
                <button type="button" className="sb-mini-tool" onClick={undo} disabled={!hasDrawing} aria-label={english ? 'Undo' : 'Cofnij'}>
                  <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.1" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                    <path d="M9 4 3 9.5 9 15M4 9.5h11C23 9.5 23 20 15 20h-3" />
                  </svg>
                </button>
                <button type="button" className="sb-mini-tool" onClick={clearCanvas} disabled={!hasDrawing}>
                  {english ? 'Clear' : 'Wyczyść'}
                </button>
                <button
                  type="button"
                  className="sb-mini-tool sb-mini-tool--primary"
                  onClick={commitDrawing}
                  disabled={!hasDrawing}
                >
                  {english ? 'Pin' : 'Przypnij'}
                </button>
              </div>
            </div>
          </div>

          <div className="sb-note-right">
            <div className="sb-quick-notes">
              {(shortcuts ?? shortcutDefaults[english ? 'en' : 'pl']).map((text, index) => (
                <button
                  key={icons[index]}
                  type="button"
                  className="sb-quick-note-btn"
                  onClick={() => commitText(text)}
                >
                  <img src={icons[index]} width="56" height="56" alt="" />
                  {text}
                </button>
              ))}
            </div>

            <form
              className="sb-note-custom"
              onSubmit={e => {
                e.preventDefault();
                commitText(custom);
              }}
            >
              <input
                type="text"
                className="sb-note-input"
                value={custom}
                onChange={e => setCustom(e.target.value)}
                placeholder={english ? 'Custom note…' : 'Własna karteczka…'}
                maxLength={160}
              />
              <button type="submit" className="sb-action-btn sb-action-btn--primary" disabled={!custom.trim()}>
                {english ? 'Pin' : 'Przypnij'}
              </button>
            </form>
          </div>
        </div>
      </div>
    </div>
  );
});
