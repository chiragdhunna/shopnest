export type RefundState =
  | 'AWAIT_REVIEW'
  | 'READY'
  | 'SENDING'
  | 'PENDING_PROVIDER'
  | 'UNKNOWN'
  | 'SUCCESS'
  | 'FAILED_FINAL'
  | 'CANCELLED'

export type Reason = 'DAMAGED' | 'CHANGED_MIND' | 'CANCELLED'
export type Language = 'en' | 'hi' | 'hinglish'

export interface Product {
  id: number
  sku: string
  title: string
  description: string
  category: string
  skuClass: 'PHYSICAL' | 'DIGITAL'
  pricePaise: number
  stock: number
  art: string
}

export interface Totals {
  grossPaise: number
  discountPaise: number
  freightPaise: number
  paidPaise: number
  coupon: string | null
}

export interface Refund {
  id: string
  orderId: string
  amountPaise: number
  state: RefundState
  reason: Reason
  createdAt: string
  updatedAt: string
  ticketId: string | null
  closeReason: string | null
  nextReviewAt: string | null
  withdrawable: boolean
}

export interface Unit {
  id: number
  title: string
  art: string
  skuClass: 'PHYSICAL' | 'DIGITAL'
  netPaise: number
  refundedPaise: number
  heldPaise: number
  activatedAt: string | null
  returnState: 'OPEN' | 'VERIFIED' | 'REJECTED' | null
}

export interface Order {
  id: string
  status: 'PENDING_PAYMENT' | 'PAID' | 'SHIPPED' | 'DELIVERED' | 'CANCELLED'
  grossPaise: number
  discountPaise: number
  freightPaise: number
  paidPaise: number
  placedAt: string
  shippedAt: string | null
  deliveredAt: string | null
  cancelledAt: string | null
  units: Unit[]
  refunds: Refund[]
}

export interface Me {
  name: string
  role: 'CUSTOMER' | 'ADMIN' | 'APPROVER' | 'OPS'
  csrfToken: string
}

export interface Quote {
  quoteId: string
  nonce: string
  idempotencyKey: string
  orderId: string
  reason: Reason
  lines: { unitId: number | null; title: string; amountPaise: number }[]
  amountPaise: number
  needsReview: boolean
  policyVersion: string
  expiresAt: string
}

export interface ChatAction {
  type: 'MENU' | 'STATUS' | 'REFUND' | 'REQUESTS' | 'POLICY' | 'HUMAN' | 'QUOTE' | 'INSPECT'
  orderId?: string
  unitIds?: number[]
  reason?: Reason
  amount?: string
  topic?: string
}

export type Block =
  | { type: 'text'; text: string }
  | { type: 'menu' }
  | { type: 'order'; order: Order }
  | { type: 'orderPicker'; purpose: 'STATUS' | 'REFUND'; orders: { id: string; status: Order['status']; items: string; placedAt: string }[] }
  | { type: 'refundForm'; orderId: string; units: { id: number; title: string; art: string; leftPaise: number }[]; cancelled: boolean }
  | { type: 'quote'; quote: Quote }
  | { type: 'inspection'; orderId: string; unitIds: number[]; reason: Reason }
  | { type: 'policy'; ref: string; title: string; excerpt: string; version: string }
  | { type: 'refund'; refund: Refund }
  | { type: 'case'; id: string }
  | { type: 'human' }

export interface Reply {
  conversationId: string
  language: Language
  blocks: Block[]
}
