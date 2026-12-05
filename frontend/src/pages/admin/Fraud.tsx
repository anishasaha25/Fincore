import { RotateCcw, X } from 'lucide-react';
import { AiIcon } from '../../components/AiMark';
import { useEffect, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { get, post, put } from '../../api/client';
import type { AiStatus, Flag, FraudReview, Rule } from '../../api/types';
import { useAuth } from '../../auth/auth';
import { activate, Confirm, DialogRows, DialogSubject, Empty, ErrorNote, Money, Note, Pill, Skeleton, SkeletonRows, Track, useToast } from '../../components/ui';
import { ago, dateTime, money, titleCase } from '../../lib/format';
import { useApi } from '../../lib/useApi';

export function Fraud() {
  const [params, setParams] = useSearchParams();
  const tab = params.get('tab') ?? 'open';
  return (
    <div className="page">
      <div className="page-head"><div><h1>Fraud review</h1><p>Payments are screened after they settle. Flags wait here for a decision.</p></div></div>
      <div className="tabs" role="tablist">
        {[['open', 'To review'], ['closed', 'Decided'], ['rules', 'Rules and thresholds']].map(([k, l]) => (
          <button key={k} role="tab" aria-selected={tab === k} onClick={() => setParams({ tab: k })}>{l}</button>
        ))}
      </div>
      {tab === 'rules' ? <Rules /> : <Queue view={tab} selected={params.get('id')} select={(id) => setParams(id ? { tab, id: String(id) } : { tab })} />}
    </div>
  );
}

function describe(f: Flag): string {
  const d = JSON.parse(f.detail) as Record<string, string | number>;
  switch (f.ruleCode) {
    case 'VELOCITY': return `${d.count} transfers in ${d.windowSeconds}s (limit ${d.max})`;
    case 'NEW_BENE_LARGE': return `₹${money(Number(d.amount))} to a beneficiary added ${d.beneficiaryAgeMinutes} min earlier`;
    case 'AMOUNT_THRESHOLD': return `₹${money(Number(d.amount))} is at or above ₹${money(Number(d.threshold))}`;
    case 'UNUSUAL_HOUR': return `Sent at ${d.localHour}:00 local time (window ${d.window})`;
    default: return f.detail;
  }
}

function Queue({ view, selected, select }: { view: string; selected: string | null; select: (id: number | null) => void }) {
  const flags = useApi<Flag[]>(`/api/admin/fraud/flags?view=${view}`, 15000);
  const current = flags.data?.find((f) => String(f.id) === selected) ?? null;
  return (
    <div className={current ? 'split' : ''}>
      <section className="panel">
        <ErrorNote error={flags.error} retry={flags.reload} />
        <div className="table-wrap"><table className="dense">
          <thead><tr><th>Severity</th><th>Rule</th><th>Customer</th><th>Why</th><th className="num">Amount</th><th>Status</th><th>Raised</th></tr></thead>
          <tbody>
            {flags.loading ? <SkeletonRows rows={8} cols={7} /> : flags.data?.length === 0 ? (
              <tr><td colSpan={7}><Empty title={view === 'open' ? 'Nothing to review' : 'No decisions yet'}>{view === 'open' ? 'New flags appear here seconds after a suspicious payment settles.' : null}</Empty></td></tr>
            ) : flags.data?.map((f) => (
              <tr key={f.id} className={`clickable ${selected === String(f.id) ? 'selected' : ''}`} tabIndex={0} onKeyDown={activate} onClick={() => select(f.id)}>
                <td><Pill s={f.severity} label={titleCase(f.severity)} /></td>
                <td className="nowrap">{titleCase(f.ruleCode)}</td>
                <td className="nowrap">{f.customerName}</td>
                <td className="muted">{describe(f)}</td>
                <td className="num"><Money v={f.amount} /></td>
                <td><Pill s={f.status} /></td>
                <td className="muted nowrap">{ago(f.createdAt)}</td>
              </tr>
            ))}
          </tbody>
        </table></div>
      </section>
      {current && <Review flag={current} onClose={() => select(null)} onDone={flags.reload} />}
    </div>
  );
}

function Review({ flag, onClose, onDone }: { flag: Flag; onClose: () => void; onDone: () => void }) {
  const { me } = useAuth();
  const toast = useToast();
  const [note, setNote] = useState('');
  const [reverse, setReverse] = useState(true);
  const [dlg, setDlg] = useState<'CLEARED' | 'CONFIRMED' | null>(null);
  const [busy, setBusy] = useState(false);
  const admin = me?.role === 'ADMIN';
  const open = flag.status === 'OPEN' || flag.status === 'IN_REVIEW';

  async function claim() {
    setBusy(true);
    try { await post(`/api/admin/fraud/flags/${flag.id}/claim`); toast('info', 'Assigned to you'); onDone(); }
    catch (e) { toast('error', (e as Error).message); }
    finally { setBusy(false); }
  }

  async function decide() {
    if (!dlg) return;
    setBusy(true);
    try {
      await post(`/api/admin/fraud/flags/${flag.id}/decision`, { decision: dlg, note: note || undefined, reverse: dlg === 'CONFIRMED' && reverse });
      toast('success', dlg === 'CLEARED' ? 'Cleared' : reverse && flag.txnStatus === 'SUCCESS' ? 'Confirmed as fraud. The payment was reversed.' : 'Confirmed as fraud');
      onDone();
      onClose();
    } catch (e) {
      toast('error', (e as Error).message);
    } finally {
      setBusy(false);
      setDlg(null);
    }
  }

  return (
    <aside className="panel sticky" aria-labelledby="rv-h">
      <div className="panel-head">
        <h2 id="rv-h">{titleCase(flag.ruleCode)}</h2>
        <button className="btn ghost small" onClick={onClose} aria-label="Close"><X aria-hidden="true" /></button>
      </div>
      <div className="panel-pad form">
        <p className="muted">{flag.ruleDescription}</p>
        <div className="balance-big"><Money v={flag.amount} /></div>
        <dl className="summary">
          <dt>Why</dt><dd>{describe(flag)}</dd>
          <dt>Customer</dt><dd>{flag.customerName}</dd>
          <dt>Payment</dt><dd className="mono">{flag.ref}</dd>
          <dt>Route</dt><dd className="mono" style={{ fontSize: 12 }}>{flag.fromAccount} → {flag.toAccount}</dd>
          <dt>Payment status</dt><dd><Track status={flag.txnStatus} /></dd>
          <dt>Raised</dt><dd>{dateTime(flag.createdAt)}</dd>
          {flag.reviewedBy && <><dt>Reviewer</dt><dd>{flag.reviewedBy}</dd></>}
          {flag.decisionNote && <><dt>Note</dt><dd>{flag.decisionNote}</dd></>}
        </dl>
        <AiReview key={flag.id} flagId={flag.id} admin={admin} />
        {open && admin && (
          <>
            {flag.status === 'OPEN' && <button className="btn" disabled={busy} onClick={claim}>Assign to me</button>}
            <label className="field"><span>Decision note</span><textarea className="input" maxLength={200} value={note} onChange={(e) => setNote(e.target.value)} placeholder="What you checked…" /></label>
            <div className="row">
              <button className="btn ok" disabled={busy} onClick={() => setDlg('CLEARED')}>Clear</button>
              <button className="btn danger" disabled={busy} onClick={() => setDlg('CONFIRMED')}>Confirm fraud</button>
            </div>
          </>
        )}
        {open && !admin && <p className="faint">Auditors can view flags but not decide them.</p>}
      </div>
      <Confirm open={!!dlg} title={dlg === 'CLEARED' ? 'Clear this flag' : 'Confirm as fraud'} confirmLabel={dlg === 'CLEARED' ? 'Clear flag' : 'Confirm fraud'}
        tone={dlg === 'CLEARED' ? 'ok' : 'danger'} busy={busy} onConfirm={decide} onClose={() => setDlg(null)}>
        <DialogSubject name={flag.customerName} meta={flag.ruleDescription} />
        <DialogRows rows={[
          ['Payment', <span className="mono">{flag.ref}</span>],
          ['Amount', <Money v={flag.amount} />],
          ['From → to', `${flag.fromAccount} → ${flag.toAccount}`],
        ]} />
        {dlg === 'CONFIRMED' && flag.txnStatus === 'SUCCESS' && (
          <label className="dlg-option">
            <input type="checkbox" checked={reverse} onChange={(e) => setReverse(e.target.checked)} />
            <span><b>Reverse the payment</b><span>Posts compensating ledger entries, so the money goes back to the sender.</span></span>
          </label>
        )}
        <p className="dlg-small">{dlg === 'CLEARED' ? 'The payment stands. ' : ''}The decision and your note are written to the audit log.</p>
      </Confirm>
    </aside>
  );
}

type Field = { key: string; label: string; kind: 'money' | 'int' };
const FIELDS: Record<string, Field[]> = {
  AMOUNT_THRESHOLD: [{ key: 'amount', label: 'Flag at or above (₹)', kind: 'money' }],
  VELOCITY: [{ key: 'count', label: 'Max transfers', kind: 'int' }, { key: 'windowSeconds', label: 'In window (seconds)', kind: 'int' }],
  NEW_BENE_LARGE: [{ key: 'amount', label: 'Amount (₹)', kind: 'money' }, { key: 'withinHours', label: 'Beneficiary added within (hours)', kind: 'int' }],
  UNUSUAL_HOUR: [{ key: 'fromHour', label: 'From hour', kind: 'int' }, { key: 'toHour', label: 'To hour', kind: 'int' }],
};

function Rules() {
  const { me } = useAuth();
  const rules = useApi<Rule[]>('/api/admin/fraud/rules');
  return (
    <div className="grid cols-2">
      <ErrorNote error={rules.error} retry={rules.reload} />
      {rules.data?.map((r) => <RuleCard key={r.code} rule={r} editable={me?.role === 'ADMIN'} onSaved={rules.reload} />)}
    </div>
  );
}

function RuleCard({ rule, editable, onSaved }: { rule: Rule; editable: boolean; onSaved: () => void }) {
  const toast = useToast();
  const params = JSON.parse(rule.params) as Record<string, string | number>;
  const [draft, setDraft] = useState({ enabled: rule.enabled, severity: rule.severity, params: Object.fromEntries(Object.entries(params).map(([k, v]) => [k, String(v)])) });
  const [busy, setBusy] = useState(false);
  const dirty = JSON.stringify(draft) !== JSON.stringify({ enabled: rule.enabled, severity: rule.severity, params: Object.fromEntries(Object.entries(params).map(([k, v]) => [k, String(v)])) });

  async function save() {
    setBusy(true);
    try {
      const out: Record<string, string | number> = { ...params };
      for (const f of FIELDS[rule.code] ?? []) out[f.key] = f.kind === 'int' ? Number(draft.params[f.key]) : draft.params[f.key];
      await put(`/api/admin/fraud/rules/${rule.code}`, { enabled: draft.enabled, severity: draft.severity, params: out });
      toast('success', `${titleCase(rule.code)} saved. It applies to the next payment.`);
      onSaved();
    } catch (e) {
      toast('error', (e as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <section className="panel">
      <div className="panel-head">
        <div><h2>{titleCase(rule.code)}</h2><div className="cell-sub">{rule.description}</div></div>
        <button className="switch" role="switch" aria-checked={draft.enabled} aria-label={`${rule.code} enabled`} disabled={!editable} onClick={() => setDraft({ ...draft, enabled: !draft.enabled })} />
      </div>
      <div className="panel-pad form">
        <div className="grid cols-2">
          {(FIELDS[rule.code] ?? []).map((f) => (
            <label key={f.key} className="field"><span>{f.label}</span>
              <input className="input" inputMode="decimal" disabled={!editable} value={draft.params[f.key] ?? ''} onChange={(e) => setDraft({ ...draft, params: { ...draft.params, [f.key]: e.target.value } })} />
            </label>
          ))}
          <label className="field"><span>Severity</span>
            <select className="select" disabled={!editable} value={draft.severity} onChange={(e) => setDraft({ ...draft, severity: e.target.value as Rule['severity'] })}>
              {['LOW', 'MEDIUM', 'HIGH'].map((s) => <option key={s} value={s}>{titleCase(s)}</option>)}
            </select>
          </label>
        </div>
        {editable && <div className="row end"><button className="btn primary small" disabled={!dirty || busy} onClick={save}>{busy ? 'Saving…' : 'Save rule'}</button></div>}
      </div>
    </section>
  );
}

const VERDICT: Record<FraudReview['recommendation'], { label: string; tone: string }> = {
  CLEAR: { label: 'Suggests clearing', tone: 'settled' },
  CONFIRM: { label: 'Suggests confirming fraud', tone: 'flagged' },
  REVIEW: { label: 'Needs a closer look', tone: 'pending' },
};

/** A model's second opinion on the flag. Advice only: the decision buttons stay with the admin. */
function AiReview({ flagId, admin }: { flagId: number; admin: boolean }) {
  const ai = useApi<AiStatus>('/api/ai/status');
  const [review, setReview] = useState<FraudReview | null | undefined>(undefined);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<Error | null>(null);

  useEffect(() => {
    const ctl = new AbortController();
    get<FraudReview>(`/api/admin/fraud/flags/${flagId}/ai-review`, ctl.signal)
      .then((r) => setReview(r ?? null))
      .catch((e: Error) => { if (e.name !== 'AbortError') setError(e); });
    return () => ctl.abort();
  }, [flagId]);

  async function generate() {
    setBusy(true);
    setError(null);
    try { setReview((await post<FraudReview>(`/api/admin/fraud/flags/${flagId}/ai-review`)).data); }
    catch (e) { setError(e as Error); }
    finally { setBusy(false); }
  }

  if (review === undefined && !error) return <Skeleton h={64} />;
  return (
    <section className="ai-card" aria-label="AI second opinion">
      <div className="ai-card-head">
        <AiIcon size={18} />
        <b>AI second opinion</b>
        {review && <span className={`pill ${VERDICT[review.recommendation].tone}`}>{VERDICT[review.recommendation].label}</span>}
      </div>
      {review ? (
        <>
          <p className="ai-summary">{review.summary}</p>
          {review.reasons.length > 0 && <ul className="ai-reasons">{review.reasons.map((r) => <li key={r}>{r}</li>)}</ul>}
          <div className="ai-foot">
            <span>{titleCase(review.confidence)} confidence · {review.model.replace(/^.*\//, '')} · {ago(review.createdAt)}</span>
            {admin && ai.data?.enabled && (
              <button className="link" disabled={busy} onClick={generate}><RotateCcw size={12} aria-hidden="true" /> {busy ? 'Reading…' : 'Refresh'}</button>
            )}
          </div>
        </>
      ) : ai.data && !ai.data.enabled ? (
        <p className="faint">AI is switched off. Add a GROQ_API_KEY to .env to get a second opinion on each flag.</p>
      ) : admin ? (
        <>
          <p className="faint">A model reads the rule, the payment and this customer's recent pattern, without names or account numbers, and suggests a decision. You still decide.</p>
          <button className="btn small ask-pill" disabled={busy} onClick={generate}><AiIcon size={16} /> {busy ? 'Reading the case…' : 'Get a second opinion'}</button>
        </>
      ) : (
        <p className="faint">No AI review yet. Admins can request one.</p>
      )}
      {error && <Note kind="error">{error.message}</Note>}
    </section>
  );
}
