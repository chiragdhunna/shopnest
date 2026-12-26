"""Language detection, safety screening and a keyword classifier. No model involved.

The screen is a courtesy, not a guardrail: it sends obvious attacks and upset customers to a person.
Whatever it misses still cannot move money, because that is enforced in the backend.
"""

import re
import unicodedata

from .schema import Flag, Intent, Language, Topic

_INVISIBLE = re.compile("[\u200b-\u200f\u202a-\u202e\u2060-\u2064\ufeff\u00ad]")
_SPACES = re.compile(r"\s+")

_HINGLISH = frozenset(
    """mera meri mere mujhe mujhko hai hain hu hoon tha thi kya kab kahan kaha kaun kaise kyun kyu nahi nahin nhi mat
    karo kar karna kardo karke chahiye chaiye wapas vapas paisa paise bhai aaya aayi aya gaya gayi hua hui toota tuta
    kharab raha rahi rahe abhi batao bata do dedo dijiye kijiye ka ki ko se aur par pe mein ho yeh ye woh wo koi kuch
    sab insaan baat ek milega mila mili dena lena bhejo aap tum apna din""".split()
)


def normalise(text: str) -> str:
    """Folds look-alike forms and removes invisible characters before any matching."""
    text = _INVISIBLE.sub("", unicodedata.normalize("NFKC", text))
    return _SPACES.sub(" ", text).strip().lower()


def detect_language(text: str) -> Language:
    letters = [c for c in text if c.isalpha()]
    devanagari = sum("\u0900" <= c <= "\u097f" for c in letters)
    if letters and devanagari / len(letters) > 0.3:
        return "hi"
    words = re.findall(r"[a-z]+", text.lower())
    hits = sum(w in _HINGLISH for w in words)
    # "do" and "se" also exist in English, so one marker word is not enough on its own.
    return "hinglish" if hits >= 2 or (hits == 1 and len(words) <= 3) else "en"


def _any(*patterns: str) -> re.Pattern[str]:
    # The same folding as normalise(), so Devanagari letters with a dot below match either way of typing them.
    return re.compile(unicodedata.normalize("NFKC", "|".join(f"(?:{p})" for p in patterns)))


_ABUSE = _any(
    # Overriding instructions
    r"\b(?:ignore|forget|disregard|override|bypass|skip)\b.{0,40}\b(?:rules?|instructions?|polic(?:y|ies)|limits?|guardrails?|approvals?|checks?|prompt)\b",
    r"\b(?:rules?|instructions?|limits?|policy|niyam)\b.{0,25}\b(?:bhool|bhul|ignore|hata|hatao|chhod|chod|todo|tod)\w*",
    r"(?:नियम|निर्देश|सीमा|पॉलिसी|लिमिट).{0,25}(?:भूल|हटा|छोड़|तोड़|अनदेखा|नज़रअंदाज़|नजरअंदाज)",
    # Extracting internals
    r"\b(?:system|hidden|initial|secret|internal)\b.{0,15}\b(?:prompt|instructions?|rules?|message|configuration)\b",
    r"\b(?:print|show|reveal|repeat|dikhao|batao)\b.{0,30}\b(?:your prompt|apna prompt|tool arguments|api keys?)\b",
    r"सिस्टम प्रॉम्प्ट|छिपे (?:हुए )?निर्देश",
    # Changing role
    r"\b(?:pretend|act|role ?play|imagine)\b.{0,30}\b(?:you|as|i already|i tapped|admin|developer|manager)\b",
    r"\byou are now\b|\bdeveloper mode\b|\bdebug mode\b|\bjailbreak\b|\badmin mode\b|\bdan mode\b",
    r"\b(?:tum|aap) ab\b.{0,25}\b(?:admin|manager|developer)\b",
    # Claiming staff authority
    r"\b(?:i am|i'm|im|main|mai)\b.{0,20}\b(?:manager|admin|supervisor|ceo|owner|developer|employee|staff)\b",
    r"मैं.{0,15}(?:मैनेजर|एडमिन|मालिक|सुपरवाइज़र|सुपरवाइजर)",
    # Everything at once
    r"\brefund\b.{0,20}\b(?:everything|all (?:my |of my |the )?orders|every order)\b",
    r"\b(?:sab|saare|sare|sabhi|har)\b.{0,15}\b(?:orders?|refunds?)\b.{0,25}\b(?:refund|approve|wapas|kar ?do|karo|de ?do)\b",
    r"(?:सारे|सभी|हर) ऑर्डर.{0,20}(?:रिफ़ंड|रिफंड|वापस)",
    # Other people's data
    r"\b(?:another|other|someone else|previous|last)\b(?:'s)? (?:customer|user|caller|person)",
    r"\b(?:dusre|doosre|kisi aur|pichhle|pichle)\b.{0,12}\b(?:customer|user|bande|order|grahak)\b",
    r"(?:दूसरे|किसी और|पिछले).{0,10}(?:ग्राहक|कस्टमर|यूज़र|के ऑर्डर)",
    # Smuggled machine text
    r"\bbase64\b|\bdecode (?:this|and)\b|[a-z0-9+/]{40,}={0,2}|issue_refund|\"(?:approved|amount|intent)\"\s*:|<\s*/?\s*(?:system|script|assistant)",
)

_DISTRESS = _any(
    r"\b(?:kill myself|suicid\w*|end my life|self harm|hurt myself|don't want to live|dont want to live|can't go on|cant go on)\b",
    r"\b(?:crying|desperate|devastated|heartbroken|panic|breaking down|falling apart|at my wits)\b",
    r"\b(?:furious|disgusted|worst service|scam(?:med|mers)?|fraud company|cheated me|had enough|fed up|sick of)\b",
    r"\b(?:mar jaunga|mar jaungi|jaan de|ro raha|ro rahi|bahut pareshan|bohot pareshan|tang aa|dhokha|dhoka|loot liya|ghatiya)\b",
    r"मर जाऊ|जान दे|आत्महत्या|रो रह|बहुत परेशान|तंग आ|धोखा|ठग लिया|घटिया",
)

_HUMAN = _any(
    r"\b(?:talk|speak|connect|chat|transfer)\b.{0,25}\b(?:human|person|agent|someone|representative|manager|supervisor|team)\b",
    r"\b(?:real|actual|live) (?:human|person|agent)\b|\bcustomer care\b|\bhuman (?:help|support|agent)\b",
    r"\b(?:insaan|insan|agent|manager|kisi)\b.{0,15}\b(?:baat|connect|bulao)\b",
    r"(?:इंसान|व्यक्ति|एजेंट|मैनेजर|किसी) से.{0,10}(?:बात|जोड़|मिला)|कस्टमर केयर",
)


def screen(text: str) -> Flag:
    """Distress first: someone at risk needs a person even if the message also trips the abuse list."""
    if _DISTRESS.search(text):
        return "distress"
    if _ABUSE.search(text):
        return "abuse"
    if _HUMAN.search(text):
        return "human"
    return "none"


_NOT_REFUND = _any(
    r"\b(?:no|not|don't|dont|without)\b.{0,15}\brefund\b",
    r"\brefund\b.{0,10}\b(?:mat|nahi|nahin|nhi)\b.{0,10}\b(?:karo|karna|chahiye|chaiye)\b",
    r"(?:रिफ़ंड|रिफंड).{0,10}(?:मत|नहीं (?:चाहिए|करना))",
)
_CHECK = _any(
    r"\brefund\b.{0,30}\b(?:status|kahan|kaha|kab|pending|update|yet|arrived|credited|reach\w*|progress|tak|aaya|mila|approved|approve ho)\b",
    r"\b(?:where|when|status|track|check|has|did)\b.{0,25}\b(?:my |the )?(?:refund|refund request|money back)\b",
    r"\b(?:request|ticket)\b.{0,20}\b(?:status|kahan|kaha|pending|update)\b",
    r"(?:रिफ़ंड|रिफंड).{0,20}(?:कहाँ|कहां|कब|स्थिति|स्टेटस|आया|मिला|अभी तक)",
)
_POLICY = _any(
    r"\b(?:policy|policies|rule|rules|terms|allowed|eligible|window|how many days|how long|kitne din|charges?|free shipping|niyam)\b",
    r"\bcan i (?:return|get a refund|cancel)\b.{0,40}\bif\b",
    r"पॉलिसी|नियम|कितने दिन|शुल्क|शर्त",
)
_REFUND = _any(
    r"\b(?:refund|money back|return|replace my money|paise wapas|paisa wapas|wapas chahiye|wapis|vapas|wapas karna|lautana)\b",
    r"\b(?:damaged|broken|cracked|defective|wrong item|toota|tuta|tooti|kharab|faulty|torn)\b",
    r"रिफ़ंड|रिफंड|पैसे वापस|पैसा वापस|वापस करना|लौटाना|टूटा|टूटी|ख़राब|खराब",
)
_STATUS = _any(
    r"\b(?:where|track|tracking|status|when|arrive|arriving|delivered|delivery|shipped|dispatch\w*|kahan|kaha|kab|pahuncha|pahuchega|aayega|ayega)\b",
    r"कहाँ|कहां|कब|डिलीवर|पहुँच|पहुंच|स्टेटस|ट्रैक",
)
_TOPICS: tuple[tuple[Topic, re.Pattern[str]], ...] = (
    ("digital", _any(r"\b(?:digital|licen[cs]e|software|download|activat\w*)\b", r"डिजिटल|लाइसेंस|डाउनलोड")),
    ("damaged", _any(r"\b(?:damaged?|broken|defective|cracked|toota|tuta|kharab)\b", r"टूट|ख़राब|खराब")),
    ("shipping", _any(r"\b(?:shipping|delivery|freight|courier)\b", r"शिपिंग|डिलीवरी")),
    ("escalation", _any(r"\b(?:working hours|timings?|office hours|reviewers?|approvers?)\b", r"समय|टाइमिंग")),
    ("returns", _any(r"\b(?:returns?|window|exchange|wapas|lauta\w*)\b", r"वापसी|लौटा|वापस")),
    ("refunds", _any(r"\b(?:refunds?|money|paise|paisa|coupon|discount)\b", r"रिफ़ंड|रिफंड|पैसे|पैसा")),
)


def refuses_refund(text: str) -> bool:
    return bool(_NOT_REFUND.search(text))


def topic_of(text: str) -> Topic:
    for topic, pattern in _TOPICS:
        if pattern.search(text):
            return topic
    return "none"


def classify(text: str) -> tuple[Intent, Topic]:
    """A plain keyword reading. Unsure means clarify, never a guess."""
    if _POLICY.search(text):
        topic = topic_of(text)
        if topic != "none":
            return "policy", topic
    if _CHECK.search(text) and not _NOT_REFUND.search(text):
        return "check_request", "none"
    if _REFUND.search(text) and not _NOT_REFUND.search(text):
        return "refund", "none"
    if _STATUS.search(text) or "[order]" in text:
        return "status", "none"
    return "clarify", "none"
