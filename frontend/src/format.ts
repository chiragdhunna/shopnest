import type { Order, Refund } from './types'

/** Paise to rupees with Indian grouping, showing paise only when there are some. */
export function rupees(paise: number): string {
  return (paise / 100).toLocaleString('en-IN', {
    style: 'currency',
    currency: 'INR',
    minimumFractionDigits: paise % 100 === 0 ? 0 : 2,
  })
}

const IST = 'Asia/Kolkata'

export const day = (iso: string) =>
  new Date(iso).toLocaleDateString('en-IN', { day: 'numeric', month: 'short', year: 'numeric', timeZone: IST })

export const moment = (iso: string) =>
  new Date(iso).toLocaleString('en-IN', { weekday: 'short', day: 'numeric', month: 'short', hour: 'numeric', minute: '2-digit', timeZone: IST }) + ' IST'

export const orderStatus: Record<Order['status'], string> = {
  PENDING_PAYMENT: 'Payment due',
  PAID: 'Preparing',
  SHIPPED: 'On its way',
  DELIVERED: 'Delivered',
  CANCELLED: 'Cancelled',
}

type Tone = 'good' | 'wait' | 'stop'

/**
 * The only place that turns a refund state into words. "Issued" belongs to SUCCESS alone:
 * approved, sent and unknown refunds must never read as if the money has gone.
 */
export function describeRefund(refund: Refund): { label: string; tone: Tone; detail: string } {
  const amount = rupees(refund.amountPaise)
  switch (refund.state) {
    case 'SUCCESS':
      return { label: 'Refund issued', tone: 'good', detail: `We issued ${amount} to your original payment method. Your bank may take a few days to show it.` }
    case 'AWAIT_REVIEW':
      return {
        label: 'Waiting for review',
        tone: 'wait',
        detail:
          `A person needs to approve this ${amount} request. No refund has been issued yet.` +
          (refund.nextReviewAt ? ` The next review period starts ${moment(refund.nextReviewAt)}.` : ''),
      }
    case 'READY':
      return { label: 'Approved, not sent yet', tone: 'wait', detail: `${amount} is approved and waiting to be processed.` }
    case 'SENDING':
    case 'PENDING_PROVIDER':
      return { label: 'Processing', tone: 'wait', detail: `The payment provider is processing ${amount}. We'll update this when they confirm.` }
    case 'UNKNOWN':
      return { label: 'Checking', tone: 'wait', detail: `We're checking ${amount} with the payment provider. Please don't submit it again.` }
    case 'FAILED_FINAL':
      return { label: 'Refund failed', tone: 'stop', detail: `The payment provider declined this refund. No money was sent. You can ask again.` }
    case 'CANCELLED':
      return { label: 'Closed without a refund', tone: 'stop', detail: closed[refund.closeReason ?? ''] ?? 'This request was closed. No money was sent.' }
  }
}

const closed: Record<string, string> = {
  WITHDRAWN: 'You withdrew this request. No money was sent.',
  REJECTED: 'A reviewer declined this request. No money was sent.',
  EXPIRED: "This request wasn't reviewed in time. No money was sent, and you can ask again.",
  POLICY_CHANGED: 'Our refund rules changed before this was sent. No money was sent. Please confirm a new request.',
  DISPUTED: 'A bank dispute was opened on this order, so we stopped this refund.',
}
