import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { QueryView } from '~/components/query-view';
import { Button, Check, Choice, Dialog, Field, Notice, PageTitle } from '~/components/ui';
import { api, body, unwrap, type Schemas } from '~/lib/api';
import { when } from '~/lib/format';
import { email, indianMobile } from '~/lib/schemas';
import { useCan } from '~/lib/session';
import { useBranches } from './shared';

type Member = Schemas['Member'];
type Role = Schemas['Role'];

export function Team() {
  const can = useCan();
  const queries = useQueryClient();
  const members = useQuery({ queryKey: ['members'], queryFn: () => unwrap(api.GET('/members')) });
  const roles = useQuery({ queryKey: ['roles'], queryFn: () => unwrap(api.GET('/roles')) });
  const invitations = useQuery({ queryKey: ['invitations'], queryFn: () => unwrap(api.GET('/invitations')) });
  const branches = useBranches();
  const [inviting, setInviting] = useState(false);
  const [member, setMember] = useState<Member | null>(null);
  const [role, setRole] = useState<Role | 'new' | null>(null);
  const cancel = useMutation({ mutationFn: (id: string) => body(api.DELETE('/invitations/{id}', { params: { path: { id } } })), onSuccess: () => queries.invalidateQueries({ queryKey: ['invitations'] }) });
  const names = (ids: string[]) => ids.map((id) => branches.data?.find((b) => b.id === id)?.name).filter(Boolean).join(', ');
  return (
    <>
      <PageTitle action={can('member.invite') && <Button onClick={() => setInviting(true)}>Invite someone</Button>}>Employees</PageTitle>
      <QueryView query={members}>{(list) => (
        <ul className="divide-y divide-line border-y border-line">
          {list.map((m) => (
            <li key={m.id} className="flex flex-wrap items-center justify-between gap-3 py-3">
              <div><h2 className="font-bold">{m.fullName}{m.isMe && ' (you)'}</h2><p className="text-ink-soft">{[m.status === 'DEACTIVATED' ? 'No longer works here' : m.roleName, names(m.branchIds), m.phone ?? m.email].filter(Boolean).join(', ')}</p></div>
              {can('member.invite') && !m.isMe && <Button look="secondary" aria-label={`Change ${m.fullName}`} onClick={() => setMember(m)}>Change</Button>}
            </li>
          ))}
        </ul>
      )}</QueryView>
      {cancel.isError && <Notice tone="error">{cancel.error.message}</Notice>}
      {!!invitations.data?.length && (
        <section aria-label="Open invitations" className="mt-10"><h2 className="mb-2 text-xl font-bold">Open invitations</h2>
          <ul className="divide-y divide-line border-y border-line">{invitations.data.map((i) => <li key={i.id} className="flex flex-wrap items-center justify-between gap-3 py-3"><span><strong>{i.phone ?? i.email}</strong><span className="block text-ink-soft">{i.roleName}, until {when(i.expiresAt)}</span></span>{can('member.invite') && <Button look="secondary" aria-label={`Cancel the invitation to ${i.phone ?? i.email}`} busy={cancel.isPending && cancel.variables === i.id} onClick={() => cancel.mutate(i.id)}>Cancel</Button>}</li>)}</ul>
        </section>
      )}
      <section aria-label="Roles" className="mt-10">
        <div className="mb-2 flex items-center justify-between gap-3"><h2 className="text-xl font-bold">Roles</h2>{can('role.manage') && <Button look="secondary" onClick={() => setRole('new')}>Add a role</Button>}</div>
        <QueryView query={roles}>{(list) => <ul className="divide-y divide-line border-y border-line">{list.map((r) => <li key={r.id} className="flex items-center justify-between gap-3 py-3"><span><strong>{r.name}</strong><span className="block text-ink-soft">{r.permissions.length} permissions{r.standard && ', standard role'}</span></span>{can('role.manage') && !r.standard && <Button look="secondary" aria-label={`Edit role ${r.name}`} onClick={() => setRole(r)}>Edit</Button>}</li>)}</ul>}</QueryView>
      </section>
      {inviting && <InviteForm roles={roles.data ?? []} branches={branches.data ?? []} onClose={() => setInviting(false)} />}
      {member && <MemberForm member={member} roles={roles.data ?? []} branches={branches.data ?? []} onClose={() => setMember(null)} />}
      {role && <RoleForm role={role === 'new' ? undefined : role} onClose={() => setRole(null)} />}
    </>
  );
}

function BranchChoice({ branches, value, onChange }: { branches: Schemas['Branch'][]; value: string[]; onChange: (v: string[]) => void }) {
  return <fieldset><legend className="font-semibold">Works at</legend>{branches.filter((b) => b.status !== 'CLOSED').map((b) => <Check key={b.id} label={b.name} checked={value.includes(b.id)} onChange={(e) => onChange(e.target.checked ? [...value, b.id] : value.filter((x) => x !== b.id))} />)}</fieldset>;
}

function InviteForm({ roles, branches, onClose }: { roles: Role[]; branches: Schemas['Branch'][]; onClose: () => void }) {
  const queries = useQueryClient();
  const [to, setTo] = useState('');
  const [roleId, setRole] = useState(roles.find((r) => r.code === 'WAITER')?.id ?? roles[0]?.id ?? '');
  const [at, setAt] = useState(branches.length === 1 ? [branches[0]!.id] : []);
  const role = roles.find((r) => r.id === roleId);
  const send = useMutation({
    mutationFn: async () => {
      const byEmail = to.includes('@');
      const parsed = (byEmail ? email : indianMobile).safeParse(to);
      if (!parsed.success) throw new Error(parsed.error.issues[0]!.message);
      return unwrap(api.POST('/invitations', { body: { [byEmail ? 'email' : 'phone']: parsed.data, roleId, branchIds: role?.allBranches ? [] : at } }));
    },
    onSuccess: async () => { await queries.invalidateQueries({ queryKey: ['invitations'] }); onClose(); },
  });
  return (
    <Dialog title="Invite someone" onClose={onClose}>
      <form className="space-y-4" onSubmit={(e) => { e.preventDefault(); send.mutate(); }}>
        {send.isError && <Notice tone="error">{send.error.message}</Notice>}
        <Field label="Mobile number or email" hint="They get a link that works for 7 days." required value={to} onChange={(e) => setTo(e.target.value)} />
        <Choice label="Role" value={roleId} onChange={(e) => setRole(e.target.value)}>{roles.map((r) => <option key={r.id} value={r.id}>{r.name}</option>)}</Choice>
        {role && !role.allBranches && <BranchChoice branches={branches} value={at} onChange={setAt} />}
        <div className="flex gap-3"><Button type="submit" busy={send.isPending}>Send invitation</Button><Button look="secondary" onClick={onClose}>Cancel</Button></div>
      </form>
    </Dialog>
  );
}

function MemberForm({ member: m, roles, branches, onClose }: { member: Member; roles: Role[]; branches: Schemas['Branch'][]; onClose: () => void }) {
  const queries = useQueryClient();
  const all = useQuery({ queryKey: ['permissions'], queryFn: () => unwrap(api.GET('/permissions')) });
  const [roleId, setRole] = useState(m.roleId);
  const [at, setAt] = useState(m.branchIds);
  const [active, setActive] = useState(m.status !== 'DEACTIVATED');
  const role = roles.find((r) => r.id === roleId);
  // Shown as one list; saved as differences from the role, so a later change to the role still reaches this person.
  const [differences, setDifferences] = useState<Record<string, boolean>>(() => Object.fromEntries([...m.grants.map((g) => [g, true]), ...m.denials.map((d) => [d, false])]));
  const has = (code: string) => differences[code] ?? role?.permissions.includes(code) ?? false;
  const save = useMutation({
    mutationFn: () => {
      const real = Object.entries(differences).filter(([code, on]) => on !== role?.permissions.includes(code));
      return unwrap(api.PATCH('/members/{id}', { params: { path: { id: m.id } }, body: { version: m.version, roleId, branchIds: at, status: active ? 'ACTIVE' : 'DEACTIVATED', grants: real.filter(([, on]) => on).map(([c]) => c), denials: real.filter(([, on]) => !on).map(([c]) => c) } }));
    },
    onSuccess: async () => { await queries.invalidateQueries({ queryKey: ['members'] }); onClose(); },
  });
  const reset = useMutation({ mutationFn: () => body(api.POST('/members/{id}/password-reset', { params: { path: { id: m.id } } })) });
  return (
    <Dialog wide title={m.fullName} onClose={onClose}>
      <form className="space-y-4" onSubmit={(e) => { e.preventDefault(); save.mutate(); }}>
        {save.isError && <Notice tone="error">{save.error.message}</Notice>}
        <Choice label="Role" value={roleId} onChange={(e) => setRole(e.target.value)}>{roles.map((r) => <option key={r.id} value={r.id}>{r.name}</option>)}</Choice>
        {role && !role.allBranches && <BranchChoice branches={branches} value={at} onChange={setAt} />}
        <Check label="Works here" hint="Turning this off signs them out at once." checked={active} onChange={(e) => setActive(e.target.checked)} />
        <details><summary className="min-h-12 cursor-pointer py-3 font-semibold">What this person may do</summary>
          <QueryView query={all}>{(list) => <div className="grid sm:grid-cols-2 sm:gap-x-4">{list.map((p) => <Check key={p.code} label={p.description} checked={has(p.code)} onChange={(e) => setDifferences({ ...differences, [p.code]: e.target.checked })} />)}</div>}</QueryView>
        </details>
        <p className="text-ink-soft">New permissions apply the next time they sign in, or within 10 minutes.</p>
        {reset.isError && <Notice tone="error">{reset.error.message}</Notice>}
        {reset.isSuccess && <Notice tone="success">We sent a link to set a new password.</Notice>}
        <div className="flex flex-wrap gap-3"><Button type="submit" busy={save.isPending}>Save</Button><Button look="secondary" onClick={onClose}>Cancel</Button><Button look="secondary" busy={reset.isPending} disabled={reset.isSuccess} onClick={() => reset.mutate()}>Send a password link</Button></div>
      </form>
    </Dialog>
  );
}

const screens: [Role['homeScreen'], string][] = [['PORTAL', 'Management portal'], ['WAITER', 'Waiter'], ['KITCHEN', 'Kitchen'], ['TILL', 'Till'], ['DELIVERY', 'Delivery']];
function RoleForm({ role, onClose }: { role?: Role; onClose: () => void }) {
  const queries = useQueryClient();
  const can = useCan();
  const all = useQuery({ queryKey: ['permissions'], queryFn: () => unwrap(api.GET('/permissions')) });
  const [name, setName] = useState(role?.name ?? '');
  const [homeScreen, setHome] = useState<Role['homeScreen']>(role?.homeScreen ?? 'WAITER');
  const [allBranches, setAll] = useState(role?.allBranches ?? false);
  const [permissions, setPermissions] = useState(role?.permissions ?? []);
  const save = useMutation({
    mutationFn: () => { const r = { code: role?.code ?? '', name, homeScreen, allBranches, permissions }; return unwrap(role ? api.PUT('/roles/{id}', { params: { path: { id: role.id! } }, body: r }) : api.POST('/roles', { body: r })); },
    onSuccess: async () => { await queries.invalidateQueries({ queryKey: ['roles'] }); onClose(); },
  });
  return (
    <Dialog wide title={role ? `Edit role ${role.name}` : 'Add a role'} onClose={onClose}>
      <form className="space-y-4" onSubmit={(e) => { e.preventDefault(); save.mutate(); }}>
        {save.isError && <Notice tone="error">{save.error.message}</Notice>}
        <Field label="Role name" required maxLength={40} value={name} onChange={(e) => setName(e.target.value)} />
        <Choice label="First screen" value={homeScreen} onChange={(e) => setHome(e.target.value as Role['homeScreen'])}>{screens.map(([v, l]) => <option key={v} value={v}>{l}</option>)}</Choice>
        <Check label="Works at every branch" checked={allBranches} onChange={(e) => setAll(e.target.checked)} />
        <QueryView query={all}>{(list) => <fieldset><legend className="font-semibold">May do</legend><div className="grid sm:grid-cols-2 sm:gap-x-4">{list.map((p) => <Check key={p.code} label={p.description} disabled={!can(p.code)} checked={permissions.includes(p.code)} onChange={(e) => setPermissions(e.target.checked ? [...permissions, p.code] : permissions.filter((x) => x !== p.code))} />)}</div></fieldset>}</QueryView>
        <div className="flex gap-3"><Button type="submit" busy={save.isPending}>Save</Button><Button look="secondary" onClick={onClose}>Cancel</Button></div>
      </form>
    </Dialog>
  );
}
