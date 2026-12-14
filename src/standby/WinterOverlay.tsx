import { memo } from 'react';

interface Bulb {
  x: number;
  y: number;
  color: string;
  group: 0 | 1;
}

interface Flake {
  left: string;
  size: number;
  duration: string;
  delay: string;
  opacity: number;
}

const BULBS: readonly Bulb[] = [
  { x: 54, y: 20, color: '#FFD166', group: 0 },
  { x: 152, y: 31, color: '#FF6B6B', group: 1 },
  { x: 256, y: 36, color: '#FFF3D1', group: 0 },
  { x: 362, y: 31, color: '#4CD964', group: 1 },
  { x: 468, y: 20, color: '#FF9F43', group: 0 },
  { x: 568, y: 31, color: '#FFD166', group: 1 },
  { x: 640, y: 35, color: '#FF6B6B', group: 0 },
  { x: 712, y: 31, color: '#FFF3D1', group: 1 },
  { x: 812, y: 20, color: '#4CD964', group: 0 },
  { x: 918, y: 31, color: '#FF9F43', group: 1 },
  { x: 1024, y: 36, color: '#FFD166', group: 0 },
  { x: 1128, y: 31, color: '#FF6B6B', group: 1 },
  { x: 1226, y: 20, color: '#FFF3D1', group: 0 },
];

// 14 tiny GPU-composited sprites animated purely on Chromium's compositor thread (0ms JS).
// On tile-based Mali-400 MP, 14 x 8px sprites touch ~14 tiles instead of all 4,000 screen tiles.
const FLAKES: readonly Flake[] = [
  { left: '4%', size: 6, duration: '15s', delay: '-2s', opacity: 0.72 },
  { left: '11%', size: 8, duration: '19s', delay: '-9s', opacity: 0.85 },
  { left: '18%', size: 5, duration: '13s', delay: '-4s', opacity: 0.62 },
  { left: '25%', size: 7, duration: '17s', delay: '-12s', opacity: 0.8 },
  { left: '33%', size: 6, duration: '14s', delay: '-6s', opacity: 0.7 },
  { left: '41%', size: 9, duration: '21s', delay: '-15s', opacity: 0.88 },
  { left: '49%', size: 5, duration: '16s', delay: '-3s', opacity: 0.65 },
  { left: '56%', size: 7, duration: '18s', delay: '-10s', opacity: 0.78 },
  { left: '63%', size: 6, duration: '14s', delay: '-7s', opacity: 0.72 },
  { left: '71%', size: 8, duration: '20s', delay: '-14s', opacity: 0.86 },
  { left: '78%', size: 5, duration: '15s', delay: '-5s', opacity: 0.64 },
  { left: '85%', size: 7, duration: '17s', delay: '-11s', opacity: 0.82 },
  { left: '91%', size: 6, duration: '16s', delay: '-1s', opacity: 0.74 },
  { left: '96%', size: 8, duration: '19s', delay: '-8s', opacity: 0.84 },
];

export const WinterOverlay = memo(function WinterOverlay() {
  return (
    <div className="sb-winter" aria-hidden="true">
      <svg className="sb-garland" viewBox="0 0 1280 54" preserveAspectRatio="none">
        <path
          d="M0,4 Q256,48 468,14 Q640,48 812,14 Q1024,48 1280,4"
          fill="none"
          stroke="rgba(255,255,255,0.28)"
          strokeWidth="1.6"
        />
        {[0, 1].map(group => (
          <g key={group} className={`sb-bulb-group sb-bulb-group--${group}`}>
            {BULBS.filter(b => b.group === group).map((bulb, idx) => (
              <g key={idx}>
                <circle cx={bulb.x} cy={bulb.y + 4} r="11" fill={bulb.color} fillOpacity="0.26" />
                <rect x={bulb.x - 2} y={bulb.y - 4} width="4" height="4" rx="1" fill="rgba(255,255,255,0.52)" />
                <ellipse cx={bulb.x} cy={bulb.y + 3} rx="3.4" ry="5" fill={bulb.color} />
              </g>
            ))}
          </g>
        ))}
      </svg>

      <div className="sb-snow-field">
        {FLAKES.map((flake, idx) => (
          <span
            key={idx}
            className="sb-flake"
            style={{
              left: flake.left,
              width: `${flake.size}px`,
              height: `${flake.size}px`,
              opacity: flake.opacity,
              animationDuration: flake.duration,
              animationDelay: flake.delay,
            }}
          />
        ))}
      </div>
    </div>
  );
});
