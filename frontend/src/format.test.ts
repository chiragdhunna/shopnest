import { describe, expect, it } from 'vitest'
import { describeRefund, rupees } from './format'
import type { Refund, RefundState } from './types'

const refund = (state: RefundState): Refund => ({
  id: 'R1', orderId: 'SN-1', amountPaise: 54000, state, reason: 'DAMAGED', createdAt: '', updatedAt: '',
  ticketId: null, closeReason: null, nextReviewAt: null, withdrawable: false,
})

describe('refund wording', () => {
  const others: RefundState[] = ['AWAIT_REVIEW', 'READY', 'SENDING', 'PENDING_PROVIDER', 'UNKNOWN', 'FAILED_FINAL', 'CANCELLED']

  it('says issued only for a recorded success', () => {
    expect(describeRefund(refund('SUCCESS')).detail).toContain('We issued ₹540')
    for (const state of others) {
      const { label, detail } = describeRefund(refund(state))
      expect(label + detail).not.toMatch(/we issued|refund issued|refunded/i)
    }
  })

  it('says approved only once a decision exists', () => {
    expect(describeRefund(refund('READY')).label).toMatch(/approved/i)
    expect(describeRefund(refund('AWAIT_REVIEW')).label).not.toMatch(/approved/i)
  })
})

it('formats rupees with Indian grouping', () => {
  expect(rupees(1234567890)).toBe('₹1,23,45,678.90')
  expect(rupees(54000)).toBe('₹540')
})
