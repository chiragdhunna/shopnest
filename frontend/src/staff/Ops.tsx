import { useState, type FormEvent } from 'react'
import { api } from '../api'
import { moment, rupees } from '../format'
import { useLive } from './Staff'

interface Status { paymentsOn: boolean; epoch: number; resumeRequested: boolean; requestedByYou: boolean; auditBreak: number | null }
interface Bundle { version: string; state: 'DRAFT' | 'ACTIVE' | 'RETIRED'; directPaise: number; capPaise: number; returnDays: number; draftedBy: string | null; approvedBy: string | null }
interface QueueRow { id: string; refundId: string; state: string; amountPaise: number; requiredVotes: number; assignees: string; expiresAt: string }
interface AuditRow { seq: number; at: string; actor: string; action: string; decision: string; subject: string | null; detail: string; hash: string }

export function Ops() {
  const status = useLive<Status>('/staff/ops/status')
  const policies = useLive<Bundle[]>('/staff/ops/policies')
  const queue = useLive<QueueRow[]>('/staff/ops/queue')
  const audit = useLive<AuditRow[]>('/staff/ops/audit')
  const [code, setCode] = useState('')
  const s = status.data
  const withCode = (path: string) => async () => { await api(`/staff/ops${path}`, { code }); setCode('') }
  const ready = /^\d{6}$/.test(code)

  function draft(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const form = event.currentTarget
    const f = new FormData(form)
    void policies.run(async () => {
      await api('/staff/ops/policies', { version: f.get('version'), direct: f.get('direct'), cap: f.get('cap'), returnDays: Number(f.get('returnDays')) })
      form.reset()
    })
  }

  return (
    <>
      {[status, policies, queue, audit].map((x, i) => x.error && <p key={i} className="error" role="alert">{x.error}</p>)}
      {s && (
        <section className={`panel switch ${s.paymentsOn ? 'on' : 'off'}`}>
          <div>
            <h2>{s.paymentsOn ? 'Refunds are being sent' : 'Refunds are stopped'}</h2>
            <p>{s.paymentsOn ? 'One person can stop them. Two are needed to start again.' : s.resumeRequested ? (s.requestedByYou ? 'You asked to restart. A second person has to agree.' : 'A restart was requested. You can approve it.') : 'Status checks and lookups still work.'}</p>
          </div>
          {s.paymentsOn
            ? <button className="button danger" onClick={() => void status.run(() => api('/staff/ops/stop', {}))}>Stop refunds</button>
            : <button className="button" disabled={!ready || s.requestedByYou} onClick={() => void status.run(withCode('/resume'))}>{s.resumeRequested ? 'Approve restart' : 'Ask to restart'}</button>}
        </section>
      )}
      <label className="code">6-digit code for restarts and policy approvals<input value={code} inputMode="numeric" maxLength={6} autoComplete="one-time-code" onChange={(e) => setCode(e.target.value.replace(/\D/g, ''))} /></label>

      <h2>Refund policy</h2>
      <div className="scroll"><table>
        <thead><tr><th>Version</th><th>Per refund</th><th>Per 24 hours</th><th>Return days</th><th>Written by</th><th>State</th></tr></thead>
        <tbody>{policies.data?.map((b) => (
          <tr key={b.version}><td>{b.version}</td><td>{rupees(b.directPaise)}</td><td>{rupees(b.capPaise)}</td><td>{b.returnDays}</td><td>{b.draftedBy ?? 'Demo setup'}</td>
            <td>{b.state === 'DRAFT' ? <button className="link" disabled={!ready} onClick={() => void policies.run(withCode(`/policies/${b.version}/approve`))}>Approve and publish</button> : b.state.toLowerCase()}</td></tr>
        ))}</tbody>
      </table></div>
      <form className="row draft" onSubmit={draft}>
        <label>Version<input name="version" required placeholder="v3.0" /></label>
        <label>Per refund (₹)<input name="direct" required placeholder="4000" /></label>
        <label>Per 24 hours (₹)<input name="cap" required placeholder="10000" /></label>
        <label>Return days<input name="returnDays" type="number" min={1} max={365} required defaultValue={30} /></label>
        <button className="button quiet">Save draft</button>
      </form>

      <h2>Review queue</h2>
      <div className="scroll"><table>
        <thead><tr><th>Ticket</th><th>Amount</th><th>Assigned to</th><th>State</th><th>Expires</th></tr></thead>
        <tbody>{queue.data?.map((q) => <tr key={q.id}><td>{q.id}</td><td>{rupees(q.amountPaise)}</td><td>{q.assignees}</td><td>{q.state.toLowerCase().replace('_', ' ')}</td><td>{moment(q.expiresAt)}</td></tr>)}</tbody>
      </table></div>

      <h2>Audit log</h2>
      {s && <p className={s.auditBreak === null ? 'muted' : 'error'}>{s.auditBreak === null ? 'The hash chain is intact.' : `The chain is broken at entry ${s.auditBreak}.`}</p>}
      <div className="scroll tall"><table>
        <thead><tr><th>#</th><th>When</th><th>Who</th><th>What</th><th>Result</th><th>About</th><th>Details</th></tr></thead>
        <tbody>{audit.data?.map((a) => <tr key={a.seq}><td>{a.seq}</td><td>{moment(a.at)}</td><td>{a.actor}</td><td>{a.action}</td><td>{a.decision}</td><td>{a.subject}</td><td className="detail">{a.detail}</td></tr>)}</tbody>
      </table></div>
    </>
  )
}
