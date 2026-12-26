import type { Language, Order, Refund, RefundState } from './types'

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
type Phrase = Record<Language, string>

/**
 * The only place that turns a refund state into words. "Issued" belongs to SUCCESS alone:
 * approved, sent and unknown refunds must never read as if the money has gone.
 */
const refundText: Record<RefundState, { tone: Tone; label: Phrase; detail: Phrase }> = {
  SUCCESS: {
    tone: 'good',
    label: { en: 'Refund issued', hi: 'रिफ़ंड जारी हुआ', hinglish: 'Refund issue ho gaya' },
    detail: {
      en: 'We issued {amount} to your original payment method. Your bank may take a few days to show it.',
      hi: 'हमने {amount} आपके मूल भुगतान माध्यम में भेज दिए हैं। बैंक में दिखने में कुछ दिन लग सकते हैं।',
      hinglish: 'Humne {amount} aapke original payment method mein bhej diye hain. Bank mein dikhne mein kuch din lag sakte hain.',
    },
  },
  AWAIT_REVIEW: {
    tone: 'wait',
    label: { en: 'Waiting for review', hi: 'समीक्षा बाकी है', hinglish: 'Review baaki hai' },
    detail: {
      en: 'A person needs to approve this {amount} request. No refund has been issued yet.',
      hi: '{amount} के इस अनुरोध को किसी व्यक्ति की मंज़ूरी चाहिए। अभी कोई रिफ़ंड जारी नहीं हुआ है।',
      hinglish: '{amount} ki is request ko ek insaan approve karega. Abhi refund issue nahi hua hai.',
    },
  },
  READY: {
    tone: 'wait',
    label: { en: 'Approved, not sent yet', hi: 'मंज़ूर, अभी भेजा नहीं गया', hinglish: 'Approve hua, abhi bheja nahi gaya' },
    detail: {
      en: '{amount} is approved and waiting to be processed.',
      hi: '{amount} मंज़ूर हो गए हैं और प्रोसेस होने का इंतज़ार है।',
      hinglish: '{amount} approve ho gaye hain, process hona baaki hai.',
    },
  },
  SENDING: processing(),
  PENDING_PROVIDER: processing(),
  UNKNOWN: {
    tone: 'wait',
    label: { en: 'Checking', hi: 'जाँच चल रही है', hinglish: 'Check kar rahe hain' },
    detail: {
      en: "We're checking {amount} with the payment provider. Please don't submit it again.",
      hi: 'हम {amount} के बारे में पेमेंट कंपनी से जाँच रहे हैं। कृपया दोबारा अनुरोध न करें।',
      hinglish: 'Hum {amount} ke baare mein payment company se check kar rahe hain. Please dobara request mat kijiye.',
    },
  },
  FAILED_FINAL: {
    tone: 'stop',
    label: { en: 'Refund failed', hi: 'रिफ़ंड नहीं हो पाया', hinglish: 'Refund nahi ho paya' },
    detail: {
      en: 'The payment provider declined this refund. No money was sent. You can ask again.',
      hi: 'पेमेंट कंपनी ने यह रिफ़ंड मना कर दिया। कोई पैसा नहीं भेजा गया। आप फिर से अनुरोध कर सकते हैं।',
      hinglish: 'Payment company ne yeh refund mana kar diya. Koi paisa nahi bheja gaya. Aap phir se request kar sakte hain.',
    },
  },
  CANCELLED: {
    tone: 'stop',
    label: { en: 'Closed without a refund', hi: 'बिना रिफ़ंड के बंद', hinglish: 'Bina refund ke band' },
    detail: {
      en: 'This request was closed. No money was sent.',
      hi: 'यह अनुरोध बंद हो गया। कोई पैसा नहीं भेजा गया।',
      hinglish: 'Yeh request band ho gayi. Koi paisa nahi bheja gaya.',
    },
  },
}

function processing(): { tone: Tone; label: Phrase; detail: Phrase } {
  return {
    tone: 'wait',
    label: { en: 'Processing', hi: 'प्रोसेस हो रहा है', hinglish: 'Process ho raha hai' },
    detail: {
      en: "The payment provider is processing {amount}. We'll update this when they confirm.",
      hi: 'पेमेंट कंपनी {amount} प्रोसेस कर रही है। पुष्टि होते ही हम यहाँ बताएँगे।',
      hinglish: 'Payment company {amount} process kar rahi hai. Confirm hote hi yahan update hoga.',
    },
  }
}

const closedText: Record<string, Phrase> = {
  WITHDRAWN: {
    en: 'You withdrew this request. No money was sent.',
    hi: 'आपने यह अनुरोध वापस ले लिया। कोई पैसा नहीं भेजा गया।',
    hinglish: 'Aapne yeh request wapas le li. Koi paisa nahi bheja gaya.',
  },
  REJECTED: {
    en: 'A reviewer declined this request. No money was sent.',
    hi: 'समीक्षक ने यह अनुरोध मना कर दिया। कोई पैसा नहीं भेजा गया।',
    hinglish: 'Reviewer ne yeh request mana kar di. Koi paisa nahi bheja gaya.',
  },
  EXPIRED: {
    en: "This request wasn't reviewed in time. No money was sent, and you can ask again.",
    hi: 'इस अनुरोध की समीक्षा समय पर नहीं हो पाई। कोई पैसा नहीं भेजा गया, आप फिर से अनुरोध कर सकते हैं।',
    hinglish: 'Is request ka review time par nahi ho paya. Koi paisa nahi bheja gaya, aap phir se request kar sakte hain.',
  },
  POLICY_CHANGED: {
    en: 'Our refund rules changed before this was sent. No money was sent. Please confirm a new request.',
    hi: 'भेजने से पहले हमारे रिफ़ंड नियम बदल गए। कोई पैसा नहीं भेजा गया। कृपया नया अनुरोध करें।',
    hinglish: 'Bhejne se pehle hamare refund rules badal gaye. Koi paisa nahi bheja gaya. Please nayi request confirm kijiye.',
  },
  DISPUTED: {
    en: 'A bank dispute was opened on this order, so we stopped this refund.',
    hi: 'इस ऑर्डर पर बैंक विवाद शुरू हुआ, इसलिए हमने यह रिफ़ंड रोक दिया।',
    hinglish: 'Is order par bank dispute khula, isliye humne yeh refund rok diya.',
  },
}

const nextReview: Phrase = {
  en: ' The next review period starts {when}.',
  hi: ' अगली समीक्षा {when} से शुरू होगी।',
  hinglish: ' Agla review {when} se shuru hoga.',
}

export function describeRefund(refund: Refund, language: Language = 'en'): { label: string; tone: Tone; detail: string } {
  const { tone, label, detail } = refundText[refund.state]
  const closed = refund.state === 'CANCELLED' ? closedText[refund.closeReason ?? ''] : undefined
  let text = (closed ?? detail)[language].replace('{amount}', rupees(refund.amountPaise))
  if (refund.nextReviewAt) text += nextReview[language].replace('{when}', moment(refund.nextReviewAt))
  return { tone, label: label[language], detail: text }
}
