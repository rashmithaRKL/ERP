import { lazy, Suspense, useEffect, useRef, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { LoaderCircle, TriangleAlert } from 'lucide-react';
import { ForcePasswordChange } from '../features/admin/ForcePasswordChange';
import { MfaChallenge, MfaSetupRequired } from '../features/admin/TwoStep';
import { session, SESSION_CHANGED } from '../lib/api';
import { Login } from './Login';
import { PageErrorBoundary } from './PageLoader';

const WorkspaceShell = lazy(() => import('./WorkspaceShell'));
const ScopedWorkspace = lazy(() => import('./ScopedWorkspace'));

function OpeningWorkspace() {
  return (
    <div className="boot" role="status">
      <div className="brand">
        <span>Dex</span>Lanka
      </div>
      <LoaderCircle className="spin" />
      <p>Opening your workspace…</p>
    </div>
  );
}

/** Resolve the session and account requirements before mounting either workspace. */
export default function App() {
  const qc = useQueryClient();
  const userQuery = useQuery({ queryKey: ['user'], queryFn: session, retry: false });
  const user = userQuery.data;
  const [dark, setDark] = useState(() => localStorage.getItem('dex-theme') === 'dark');
  const [rechecking, setRechecking] = useState(false);
  const recheckInFlight = useRef(false);
  const reloadUser = () => qc.invalidateQueries({ queryKey: ['user'] });

  useEffect(() => {
    document.documentElement.dataset.theme = dark ? 'dark' : 'light';
    localStorage.setItem('dex-theme', dark ? 'dark' : 'light');
  }, [dark]);
  useEffect(() => {
    const recheck = () => {
      if (recheckInFlight.current) return;
      recheckInFlight.current = true;
      setRechecking(true);
      void qc.invalidateQueries({ queryKey: ['user'] }, { cancelRefetch: false }).finally(() => {
        qc.removeQueries({ predicate: (q) => q.queryKey[0] !== 'user' });
        recheckInFlight.current = false;
        setRechecking(false);
      });
    };
    window.addEventListener(SESSION_CHANGED, recheck);
    return () => window.removeEventListener(SESSION_CHANGED, recheck);
  }, [qc]);

  if (userQuery.isPending || rechecking) return <OpeningWorkspace />;
  if (userQuery.isError)
    return (
      <div className="boot">
        <TriangleAlert size={32} />
        <h2>The workspace could not connect</h2>
        <p>{userQuery.error.message}</p>
        <p>
          Start the backend with <code>npm run api</code>, then retry.
        </p>
        <button className="button primary" onClick={() => userQuery.refetch()}>
          Try again
        </button>
      </div>
    );
  if (!user) return <Login onSuccess={reloadUser} />;
  if (user.mfaPending) return <MfaChallenge user={user} onDone={reloadUser} />;
  if (user.mustChangePassword) return <ForcePasswordChange user={user} onDone={reloadUser} />;
  if (user.mfaSetupRequired) return <MfaSetupRequired user={user} onDone={reloadUser} />;

  const Shell = user.warehouseScoped ? ScopedWorkspace : WorkspaceShell;
  return (
    <PageErrorBoundary key={user.id}>
      <Suspense fallback={<OpeningWorkspace />}>
        <Shell user={user} dark={dark} onToggleTheme={() => setDark(!dark)} />
      </Suspense>
    </PageErrorBoundary>
  );
}
