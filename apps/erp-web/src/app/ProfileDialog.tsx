import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Check, KeyRound, LogOut, ShieldCheck, Users } from 'lucide-react';
import { Badge, Overlay } from '../components';
import '../features/admin/admin.css';
import { request, token } from '../lib/api';
import { useWorkspace } from './workspace';

/** Avatar menu: the signed-in user, the demo persona switcher, password change, two-step sign-in and sign-out. */
export function ProfileDialog({
  onChangeRole,
  onChangePassword,
  onTwoStep,
  onClose,
}: {
  onChangeRole: (role: string) => void;
  onChangePassword: () => void;
  onTwoStep: () => void;
  onClose: () => void;
}) {
  const qc = useQueryClient();
  const { user } = useWorkspace();
  const trialPersona = user.email === 'demo.trial@dexlanka.test';
  const config = useQuery({
    queryKey: ['auth-config'],
    queryFn: () => request<{ demo: boolean }>('/auth/config'),
    enabled: trialPersona && !user.tenant.demo,
    staleTime: Infinity,
  });
  const demo = user.tenant.demo || config.data?.demo;
  const demoRole = trialPersona ? 'trial' : user.role.toLowerCase();
  return (
    <Overlay title="Your workspace profile" subtitle={user.email} onClose={onClose}>
      <div className="profile-body">
        <div className="profile-person">
          <span className="avatar large">
            {user.name
              .split(' ')
              .map((s) => s[0])
              .slice(0, 2)
              .join('')}
          </span>
          <div>
            <strong>{user.name}</strong>
            <Badge value={user.role} />
          </div>
        </div>
        {demo && (
          <>
            <h3>Explore the demo</h3>
            <p className="muted">
              Demo-only role switching. Use a different planner or administrator to approve an order you
              created.
            </p>
            <div className="role-options">
              {[
                { role: 'admin', name: 'Nimal Perera', title: 'Company administrator' },
                { role: 'planner', name: 'Dilini Fernando', title: 'Production planner' },
                { role: 'warehouse', name: 'Amal Jayasinghe', title: 'Warehouse manager' },
                { role: 'operator', name: 'Kasun Silva', title: 'Machine operator' },
                { role: 'quality', name: 'Tharushi Senanayake', title: 'Quality officer' },
                { role: 'maintenance', name: 'Ruwan Wickramasinghe', title: 'Maintenance technician' },
                { role: 'finance', name: 'Sanduni Rajapaksa', title: 'Accountant' },
                { role: 'platform', name: 'Platform operator', title: 'Workspace provisioning' },
                { role: 'trial', name: 'Trial workspace', title: 'Trial workspace administrator' },
              ].map((r) => (
                <button key={r.role} onClick={() => onChangeRole(r.role)}>
                  <Users size={17} />
                  <span>
                    <strong>{r.name}</strong>
                    <small>{r.title}</small>
                  </span>
                  {demoRole === r.role && <Check size={17} />}
                </button>
              ))}
            </div>
          </>
        )}
        <div className="profile-actions">
          <button className="button secondary" onClick={onChangePassword}>
            <KeyRound size={15} />
            Change password
          </button>
          <button className="button secondary" onClick={onTwoStep}>
            <ShieldCheck size={15} />
            Two-step sign-in{user.mfaEnabled ? ' · on' : ''}
          </button>
          <button
            className="button secondary"
            onClick={async () => {
              await request('/auth/logout', {});
              await token();
              qc.clear();
              onClose();
              window.location.reload();
            }}
          >
            <LogOut size={15} />
            {demo ? 'Restart demo session' : 'Sign out'}
          </button>
        </div>
      </div>
    </Overlay>
  );
}
