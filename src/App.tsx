import { lazy, Suspense } from 'react';
import { Route, Routes, useNavigate } from 'react-router-dom';
import { StandByFrame } from './standby/StandByFrame';

const PairScreen = lazy(() =>
  import('./standby/PairScreen').then(mod => ({ default: mod.PairScreen })),
);

function PairRoute() {
  const navigate = useNavigate();
  return (
    <Suspense fallback={null}>
      <PairScreen onClose={() => navigate('/', { replace: true })} />
    </Suspense>
  );
}

export default function App() {
  return (
    <Routes>
      <Route path="/pair" element={<PairRoute />} />
      <Route path="*" element={<StandByFrame />} />
    </Routes>
  );
}
