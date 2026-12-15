import { useId } from 'react';
import { weatherKind } from './weather';

export function WeatherIcon({
  code,
  isDay = true,
  size = 64,
  animated = false,
}: {
  code: number;
  isDay?: boolean;
  size?: number;
  animated?: boolean;
}) {
  const id = useId();
  const kind = weatherKind(code);
  const sun = kind === 'clear' || kind === 'partly-cloudy';
  const sunCx = kind === 'clear' ? 40 : 28;
  const sunCy = kind === 'clear' ? 40 : 27;

  return (
    <svg
      className={'weather-icon' + (animated ? ' weather-icon--animated' : '')}
      width={size}
      height={size}
      viewBox="0 0 80 80"
      fill="none"
      aria-hidden="true"
    >
      <defs>
        <linearGradient id={id + 'cloud'} x2="0" y2="1">
          <stop stopColor="#fff" />
          <stop offset=".58" stopColor="#f8fcff" />
          <stop offset="1" stopColor={kind === 'storm' ? '#8395b8' : '#bad7f6'} />
        </linearGradient>
        <radialGradient id={id + 'sun'} cx=".35" cy=".2" r=".85">
          <stop stopColor="#fff498" />
          <stop offset=".55" stopColor="#ffcd24" />
          <stop offset="1" stopColor="#ff9005" />
        </radialGradient>
      </defs>
      {sun &&
        (isDay ? (
          <g className="weather-sun">
            <circle cx={sunCx} cy={sunCy} r={kind === 'clear' ? 15 : 13} fill={`url(#${id}sun)`} />
            <circle cx={sunCx} cy={sunCy} r={kind === 'clear' ? 20 : 17} fill="var(--sb-icon-sun-glow, #FF9F0A)" fillOpacity="0.24" />
            {kind === 'clear' ? (
              <path
                d="M40 12V7M40 73V68M12 40H7M73 40H68M20 20L16 16M64 64L60 60M20 60L16 64M64 16L60 20"
                stroke="var(--sb-icon-sun, #FFD60A)"
                strokeWidth="3.5"
                strokeLinecap="round"
              />
            ) : (
              <path
                d="M28 9V5M9 27H5M14 13L11 10M42 13L45 10"
                stroke="var(--sb-icon-sun, #FFD60A)"
                strokeWidth="3"
                strokeLinecap="round"
              />
            )}
          </g>
        ) : (
          <g className="weather-moon">
            <path
              d={
                kind === 'clear'
                  ? 'M52 16A24 24 0 1 0 64 49 24 24 0 0 1 52 16Z'
                  : 'M34 8A16 16 0 1 0 42 30 16 16 0 0 1 34 8Z'
              }
              fill="var(--sb-icon-moon, #C7DBFF)"
              stroke="var(--sb-icon-moon-stroke, #E5EEFF)"
              strokeWidth="2"
              strokeLinejoin="round"
            />
            <path fill="#fff" d={kind === 'clear' ? 'M57 9Q58 20 66 21Q58 22 57 33Q56 22 48 21Q56 20 57 9Z' : 'M41 3Q42 10 47 11Q42 12 41 19Q40 12 35 11Q40 10 41 3Z'} />
          </g>
        ))}

      {kind !== 'clear' && (
        <path
          className="weather-cloud"
          d="M23 55h35a12 12 0 0 0 1-24 19 19 0 0 0-35-4 14 14 0 0 0-1 28Z"
          fill={`url(#${id}cloud)`}
          stroke="var(--sb-icon-cloud-stroke, rgba(255,255,255,0.65))"
          strokeWidth="2"
          strokeLinejoin="round"
        />
      )}

      {kind === 'rain' && (
        <g className="weather-rain" stroke="var(--sb-icon-rain, #5AC8FA)" strokeWidth="3.6" strokeLinecap="round">
          <path d="m28 62-3 8m17-8-3 8m17-8-3 8" />
        </g>
      )}

      {kind === 'snow' && (
        <g className="weather-snow" stroke="var(--sb-icon-snow, #8BE9FD)" strokeWidth="2.8" strokeLinecap="round">
          <path d="M22 60v11m-5-8 10 5m-10 0 10-5M40 65v11m-5-8 10 5m-10 0 10-5M58 60v11m-5-8 10 5m-10 0 10-5" />
        </g>
      )}

      {kind === 'storm' && (
        <path
          className="weather-bolt"
          d="m42 52-9 12h9l-5 12 17-18H43l4-6"
          fill={`url(#${id}sun)`}
        />
      )}

      {kind === 'fog' && (
        <g stroke="var(--sb-icon-fog, #CBD5E1)" strokeWidth="3.5" strokeLinecap="round" strokeOpacity="0.9">
          <path d="M16 63h44M24 71h38" />
        </g>
      )}
    </svg>
  );
}
