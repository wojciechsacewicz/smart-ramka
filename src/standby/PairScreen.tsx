import { useEffect, useRef, useState } from 'react';
import { pairingCreatedSchema, pairingMetadataSchema } from '../features/cloud/schema';
import { cloudRequest, useFrameSettings } from '../features/cloud/use-cloud-data';
import './standby.css';

const messages: Record<string, string> = {
  'Przygotowuję kod QR…': 'Preparing QR code…',
  'Kod wygasł lub połączenie anulowano.': 'Code expired or pairing cancelled.',
  'Porównaj kod z telefonem.': 'Compare the code with your phone.',
  'Telefon połączony.': 'Phone connected.',
  'Nie udało się sprawdzić połączenia.': 'Could not check the connection.',
  'Nie udało się pobrać kodu QR.': 'Could not get the QR code.',
  'Kod wygasł.': 'Code expired.',
  'Nie udało się potwierdzić połączenia.': 'Could not confirm connection.',
  'Zeskanuj kod aparatem telefonu.': 'Scan the code with your phone.',
};

const path = 'settings/pairings';

export function PairScreen({ onClose }: { onClose: () => void }) {
  const { state } = useFrameSettings();
  const english = state.kind === 'ready' && state.data.household?.language === 'en';
  const [rows, setRows] = useState<string[]>([]);
  const [code, setCode] = useState('');
  const [message, setMessage] = useState('Przygotowuję kod QR…');
  const [approving, setApproving] = useState(false);
  const pending = useRef('');
  const timer = useRef(0);

  useEffect(() => {
    let active = true;
    const revoke = (id: string) => {
      void cloudRequest(path + '/' + id + '/revoke', pairingMetadataSchema, 'POST', {}).catch(() => {});
    };
    async function start() {
      if (!active) return;
      try {
        const created = await cloudRequest(path, pairingCreatedSchema, 'POST', {});
        if (!active) return revoke(created.id);
        pending.current = created.id;
        setRows(created.qrRows);
        setMessage('Zeskanuj kod aparatem telefonu.');
        const poll = async () => {
          try {
            const next = await cloudRequest(path + '/' + created.id, pairingMetadataSchema);
            if (!active || pending.current !== created.id) return;
            if (next.status !== 'pending') setRows([]);
            if (next.status === 'claimed' && next.comparisonCode) {
              setCode(next.comparisonCode);
              setMessage('Porównaj kod z telefonem.');
            } else if (next.status !== 'pending') {
              pending.current = '';
              setCode('');
              setMessage(next.status === 'approved' ? 'Telefon połączony.' : 'Kod wygasł lub połączenie anulowano.');
              return;
            }
            timer.current = window.setTimeout(poll, 2000);
          } catch {
            if (active && pending.current) {
              setRows([]);
              setCode('');
              setMessage('Nie udało się sprawdzić połączenia.');
            }
          }
        };
        timer.current = window.setTimeout(poll, 2000);
      } catch {
        if (active) setMessage('Nie udało się pobrać kodu QR.');
      }
    }
    timer.current = window.setTimeout(start, 0);
    return () => {
      active = false;
      window.clearTimeout(timer.current);
      if (pending.current) revoke(pending.current);
    };
  }, []);

  async function approve() {
    const id = pending.current;
    if (!id || approving) return;
    pending.current = '';
    window.clearTimeout(timer.current);
    setApproving(true);
    setCode('');
    try {
      const result = await cloudRequest(path + '/' + id + '/approve', pairingMetadataSchema, 'POST', {});
      setMessage(result.status === 'approved' ? 'Telefon połączony.' : 'Kod wygasł.');
    } catch {
      pending.current = id;
      setMessage('Nie udało się potwierdzić połączenia.');
    } finally {
      setApproving(false);
    }
  }

  return (
    <div className="sb-overlay-backdrop" data-open="true" role="dialog" aria-modal="true" aria-label={english ? 'Connect phone' : 'Połącz telefon'}>
      <div className="sb-overlay-sheet" style={{ maxWidth: 640, alignItems: 'center', textAlign: 'center' }}>
        <h1 style={{ margin: 0, fontSize: 32 }}>{english ? 'Connect phone' : 'Połącz telefon'}</h1>
        {rows.length > 0 && (
          <svg width="288" height="288" viewBox={`-4 -4 ${rows.length + 8} ${rows.length + 8}`} shapeRendering="crispEdges" role="img" aria-label={english ? 'QR code' : 'Kod QR'} style={{ background: 'white' }}>
            <path fill="black" d={rows.map((row, y) => [...row].map((bit, x) => bit === '1' ? `M${x} ${y}h1v1h-1z` : '').join('')).join('')} />
          </svg>
        )}
        <p role="status">{approving ? english ? 'Connecting…' : 'Łączenie…' : english ? messages[message] : message}</p>
        {code && <>
          <strong style={{ fontSize: 44, letterSpacing: '0.16em' }}>{code}</strong>
          <button className="sb-action-btn sb-action-btn--primary" onClick={approve}>{english ? 'Codes match' : 'Kody są zgodne'}</button>
        </>}
        <button className="sb-action-btn" disabled={approving} onClick={onClose}>{english ? 'Back to frame' : 'Wróć do ramki'}</button>
      </div>
    </div>
  );
}
