import { describe, expect, it } from 'vitest'
import { describeRefund, rupees } from './format'
import type { Language, Refund, RefundState } from './types'

const refund = (state: RefundState): Refund => ({
  id: 'R1', orderId: 'SN-1', amountPaise: 54000, state, reason: 'DAMAGED', createdAt: '', updatedAt: '',
  ticketId: null, closeReason: null, nextReviewAt: null, withdrawable: false,
})

describe('refund wording', () => {
  const others: RefundState[] = ['AWAIT_REVIEW', 'READY', 'SENDING', 'PENDING_PROVIDER', 'UNKNOWN', 'FAILED_FINAL', 'CANCELLED']

  const languages: Language[] = ['en', 'hi', 'hinglish']

  it('says issued only for a recorded success', () => {
    expect(describeRefund(refund('SUCCESS')).detail).toContain('We issued ₹540')
    const claims = /we issued|refund issued|refunded|issue ho gaya|bhej diye|जारी हुआ|भेज दिए/i
    for (const language of languages) {
      expect(describeRefund(refund('SUCCESS'), language).label).toMatch(claims)
      for (const state of others) {
        const { label, detail } = describeRefund(refund(state), language)
        expect(label + detail).not.toMatch(claims)
      }
    }
  })

  it('says approved only once a decision exists', () => {
    for (const language of languages) {
      expect(describeRefund(refund('READY'), language).label).toMatch(/approve|मंज़ूर/i)
      expect(describeRefund(refund('AWAIT_REVIEW'), language).label).not.toMatch(/approve|मंज़ूर/i)
    }
  })
})

it('formats rupees with Indian grouping', () => {
  expect(rupees(1234567890)).toBe('₹1,23,45,678.90')
  expect(rupees(54000)).toBe('₹540')
})
