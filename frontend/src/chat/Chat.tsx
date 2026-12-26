import { useCallback, useEffect, useRef, useState, type FormEvent, type ReactNode } from 'react'
import { api, ApiError, messageOf } from '../api'
import { Art } from '../Art'
import { day, moment, orderStatus, rupees } from '../format'
import { RefundCard } from '../RefundCard'
import type { Block, ChatAction, Language, Quote, Reason, Refund, Reply } from '../types'

/** Lets any page open the chat on a specific order. */
export const openChat = (action: ChatAction) => window.dispatchEvent(new CustomEvent('shopnest:chat', { detail: action }))

type Entry = { from: 'me' | 'shop'; id: number; content: ReactNode }

const words: Record<Language, Record<string, string>> = {
  en: { track: 'Track an order', refund: 'Ask for a refund', requests: 'My refund requests', policy: 'Return policy', human: 'Talk to a person', damaged: 'It arrived damaged', changed: 'I changed my mind', next: 'See refund amount', amount: 'Amount (leave empty for the full amount)', confirm: 'Confirm refund', review: 'A person will review this before any money is sent.', check: 'Ask the warehouse to check it', case: 'Case number', type: 'Type a message', send: 'Send', until: 'Valid until', total: 'Refund to original payment' },
  hi: { track: 'ऑर्डर ट्रैक करें', refund: 'रिफ़ंड माँगें', requests: 'मेरे रिफ़ंड अनुरोध', policy: 'वापसी की पॉलिसी', human: 'किसी व्यक्ति से बात करें', damaged: 'सामान टूटा हुआ आया', changed: 'मुझे अब नहीं चाहिए', next: 'रिफ़ंड की राशि देखें', amount: 'राशि (पूरी राशि के लिए खाली छोड़ें)', confirm: 'रिफ़ंड की पुष्टि करें', review: 'पैसे भेजने से पहले कोई व्यक्ति इसकी समीक्षा करेगा।', check: 'वेयरहाउस से जाँच करवाएँ', case: 'केस नंबर', type: 'संदेश लिखें', send: 'भेजें', until: 'इस समय तक मान्य:', total: 'मूल भुगतान माध्यम में रिफ़ंड' },
  hinglish: { track: 'Order track karein', refund: 'Refund maangein', requests: 'Meri refund requests', policy: 'Return policy', human: 'Insaan se baat karein', damaged: 'Item toota hua aaya', changed: 'Ab nahi chahiye', next: 'Refund amount dekhein', amount: 'Amount (poore ke liye khaali chhodein)', confirm: 'Refund confirm karein', review: 'Paise bhejne se pehle ek insaan review karega.', check: 'Warehouse se check karwayein', case: 'Case number', type: 'Message likhein', send: 'Bhejein', until: 'Valid until', total: 'Original payment mein refund' },
}

let nextId = 0

export function Chat() {
  const [open, setOpen] = useState(false)
  const [entries, setEntries] = useState<Entry[]>([])
  const [language, setLanguage] = useState<Language>('en')
  const [busy, setBusy] = useState(false)
  const [draft, setDraft] = useState('')
  const conversation = useRef<string | null>(null)
  const working = useRef(false)
  const log = useRef<HTMLDivElement>(null)
  const t = words[language]

  const add = useCallback((from: Entry['from'], content: ReactNode) => {
    setEntries((all) => [...all, { from, content, id: nextId++ }])
  }, [])

  const send = useCallback(async (turn: { text?: string; action?: ChatAction }, shown?: string) => {
    if (working.current) return
    working.current = true
    setBusy(true)
    if (shown) add('me', shown)
    try {
      const reply = await api<Reply>('/chat', { conversationId: conversation.current, ...turn })
      conversation.current = reply.conversationId
      setLanguage(reply.language)
      for (const block of reply.blocks) add('shop', <BlockView block={block} language={reply.language} send={send} />)
    } catch (e) {
      add('shop', <p className="error" role="alert">{messageOf(e)}</p>)
    } finally {
      working.current = false
      setBusy(false)
    }
  }, [add])

  const started = useRef(false)
  const start = useCallback((action?: ChatAction) => {
    setOpen(true)
    if (action) void send({ action })
    else if (!started.current) void send({})
    started.current = true
  }, [send])

  useEffect(() => {
    const listen = (event: Event) => start((event as CustomEvent<ChatAction>).detail)
    window.addEventListener('shopnest:chat', listen)
    return () => window.removeEventListener('shopnest:chat', listen)
  }, [start])

  useEffect(() => { log.current?.scrollTo({ top: log.current.scrollHeight }) }, [entries, busy, open])

  function submit(event: FormEvent) {
    event.preventDefault()
    const text = draft.trim()
    if (!text || busy) return
    setDraft('')
    void send({ text }, text)
  }

  if (!open) return <button className="chat-open" onClick={() => start()}>Help</button>
  return (
    <aside className="chat" aria-label="Support chat">
      <header>
        <strong>ShopNest help</strong>
        <button className="link" onClick={() => send({ action: { type: 'HUMAN' } }, t.human)}>{t.human}</button>
        <button className="link" aria-label="Close chat" onClick={() => setOpen(false)}>✕</button>
      </header>
      <div className="log" ref={log} role="log" aria-live="polite">
        {entries.map((e) => <div key={e.id} className={`entry ${e.from}`}>{e.content}</div>)}
        {busy && <div className="entry shop"><p className="typing" aria-label="Typing"><i /><i /><i /></p></div>}
      </div>
      <form className="composer" onSubmit={submit}>
        <input aria-label={t.type} placeholder={t.type} value={draft} maxLength={4000} onChange={(e) => setDraft(e.target.value)} autoFocus />
        <button className="button" disabled={busy || !draft.trim()}>{t.send}</button>
      </form>
    </aside>
  )
}

type Send = (turn: { text?: string; action?: ChatAction }, shown?: string) => Promise<void>
type Words = Record<string, string>

function BlockView({ block, language, send }: { block: Block; language: Language; send: Send }) {
  const t = words[language]
  const go = (action: ChatAction, shown?: string) => () => void send({ action }, shown)
  switch (block.type) {
    case 'text':
      return <p>{block.text}</p>
    case 'menu':
      return (
        <div className="choices">
          <button onClick={go({ type: 'STATUS' }, t.track)}>{t.track}</button>
          <button onClick={go({ type: 'REFUND' }, t.refund)}>{t.refund}</button>
          <button onClick={go({ type: 'REQUESTS' }, t.requests)}>{t.requests}</button>
          <button onClick={go({ type: 'POLICY', topic: 'returns' }, t.policy)}>{t.policy}</button>
        </div>
      )
    case 'orderPicker':
      return (
        <div className="choices tall">
          {block.orders.map((o) => (
            <button key={o.id} onClick={go({ type: block.purpose, orderId: o.id }, o.id)}>
              <strong>{o.items}</strong><span>{o.id}, {orderStatus[o.status].toLowerCase()}</span>
            </button>
          ))}
        </div>
      )
    case 'order':
      return (
        <div className="card">
          {block.order.units.map((u) => <div className="mini" key={u.id}><Art name={u.art} /><span>{u.title}</span><span className="money">{rupees(u.netPaise)}</span></div>)}
          <p className="muted small">Placed {day(block.order.placedAt)}, paid {rupees(block.order.paidPaise)}</p>
        </div>
      )
    case 'refundForm':
      return <RefundForm block={block} t={t} send={send} />
    case 'quote':
      return <QuoteCard quote={block.quote} language={language} />
    case 'inspection':
      return <div className="choices"><button onClick={go({ type: 'INSPECT', orderId: block.orderId, unitIds: block.unitIds, reason: block.reason }, t.check)}>{t.check}</button></div>
    case 'policy':
      return <blockquote className="policy"><strong>{block.title}</strong><p>{block.excerpt}</p><cite>{block.ref}, policy {block.version}</cite></blockquote>
    case 'refund':
      return <RefundCard initial={block.refund} language={language} />
    case 'case':
      return <p className="ref">{t.case}: {block.id}</p>
    case 'human':
      return <div className="choices"><button onClick={go({ type: 'HUMAN' }, t.human)}>{t.human}</button></div>
  }
}

function RefundForm({ block, t, send }: { block: Extract<Block, { type: 'refundForm' }>; t: Words; send: Send }) {
  const [chosen, setChosen] = useState<number[]>(block.cancelled ? block.units.map((u) => u.id) : [])
  const [reason, setReason] = useState<Reason | null>(block.cancelled ? 'CANCELLED' : null)
  const [amount, setAmount] = useState('')
  function submit(event: FormEvent) {
    event.preventDefault()
    if (!reason || chosen.length === 0) return
    const names = block.units.filter((u) => chosen.includes(u.id)).map((u) => u.title).join(', ')
    void send({ action: { type: 'QUOTE', orderId: block.orderId, unitIds: chosen, reason, amount: amount.trim() || undefined } }, names)
  }
  return (
    <form className="card stack" onSubmit={submit}>
      {block.units.map((u) => (
        <label className="mini" key={u.id}>
          <input type="checkbox" checked={chosen.includes(u.id)} disabled={u.leftPaise === 0}
            onChange={(e) => setChosen((ids) => e.target.checked ? [...ids, u.id] : ids.filter((i) => i !== u.id))} />
          <Art name={u.art} /><span>{u.title}</span><span className="money">{rupees(u.leftPaise)}</span>
        </label>
      ))}
      {!block.cancelled && (
        <div className="choices" role="group">
          <button type="button" aria-pressed={reason === 'DAMAGED'} onClick={() => setReason('DAMAGED')}>{t.damaged}</button>
          <button type="button" aria-pressed={reason === 'CHANGED_MIND'} onClick={() => setReason('CHANGED_MIND')}>{t.changed}</button>
        </div>
      )}
      <label className="small">{t.amount}<input value={amount} inputMode="decimal" onChange={(e) => setAmount(e.target.value)} placeholder="₹" /></label>
      <button className="button" disabled={!reason || chosen.length === 0}>{t.next}</button>
    </form>
  )
}

/**
 * The trusted confirmation. The one-use nonce lives only here and goes straight to the refund
 * endpoint, so nothing typed into the chat can ever stand in for this click.
 */
function QuoteCard({ quote, language }: { quote: Quote; language: Language }) {
  const t = words[language]
  const [refund, setRefund] = useState<Refund | null>(null)
  const [error, setError] = useState('')
  const [state, setState] = useState<'open' | 'busy' | 'closed'>('open')

  async function confirm() {
    setState('busy')
    setError('')
    try {
      const result = await api<Refund>('/refunds', { quoteId: quote.quoteId, nonce: quote.nonce }, { 'Idempotency-Key': quote.idempotencyKey })
      setRefund(result)
      window.dispatchEvent(new Event('shopnest:refund'))
    } catch (e) {
      setError(messageOf(e))
      // After a stale quote only a new one can work. After a lost reply the same click is safe to repeat.
      setState(e instanceof ApiError && e.status >= 400 && e.status < 500 ? 'closed' : 'open')
    }
  }

  if (refund) return <RefundCard initial={refund} language={language} onChange={() => window.dispatchEvent(new Event('shopnest:refund'))} />
  return (
    <section className="quote" aria-label="Refund confirmation">
      <span className="muted small">{quote.orderId}</span>
      <dl className="totals">
        {quote.lines.map((l) => <div key={l.unitId ?? 'freight'}><dt>{l.title}</dt><dd>{rupees(l.amountPaise)}</dd></div>)}
        <div className="total"><dt>{t.total}</dt><dd>{rupees(quote.amountPaise)}</dd></div>
      </dl>
      {quote.needsReview && <p className="small">{t.review}</p>}
      {error && <p className="error" role="alert">{error}</p>}
      <button className="button" onClick={confirm} disabled={state !== 'open'}>{t.confirm}</button>
      <span className="muted small">{t.until} {moment(quote.expiresAt)}</span>
    </section>
  )
}
