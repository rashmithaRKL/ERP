import { escapeHtml } from '../receivables/statement';

/**
 * V135: the words printed on customer receipts, the printer test and the drawer slip, in the register's receipt
 * language: English, Sinhala, Tamil, or English with Sinhala beside it. Kept small and in the till's own chunk (not
 * in the lazy interface catalogs) so a receipt prints in its language offline and before any catalog has loaded.
 * Wording follows the V124 receipt messages; the Sinhala and Tamil need a native speaker's review (docs/FEATURES.md,
 * "Shop languages"). Receipts print through the browser and the OS printer driver, so the system's Sinhala and Tamil
 * fonts render them; no ESC/POS code page is involved.
 */

export const receiptLanguages = ['EN', 'SI', 'TA', 'EN_SI'] as const;
export type ReceiptLanguage = (typeof receiptLanguages)[number];

/** The register's setting, English when missing or unknown (registers before V135). */
export function receiptLanguage(value: unknown): ReceiptLanguage {
  return receiptLanguages.includes(value as ReceiptLanguage) ? (value as ReceiptLanguage) : 'EN';
}

/** How the setting reads in the register form, in each script so a cashier finds their own. */
export const receiptLanguageNames: Record<ReceiptLanguage, string> = {
  EN: 'English',
  SI: 'සිංහල (Sinhala)',
  TA: 'தமிழ் (Tamil)',
  EN_SI: 'English + සිංහල',
};

/** [English, Sinhala, Tamil]; `{name}` placeholders are filled with escaped values. */
export const RECEIPT_WORDS = {
  receipt: ['Receipt', 'රිසිට්පත', 'ரசீது'],
  session: ['Session', 'මාරුව', 'ஷிப்ட்'],
  businessDate: ['business date', 'ව්‍යාපාරික දිනය', 'வணிக நாள்'],
  customer: ['Customer', 'පාරිභෝගිකයා', 'வாடிக்கையாளர்'],
  invoice: ['Invoice', 'ඉන්වොයිසිය', 'விலைப்பட்டியல்'],
  pickup: ['Pickup', 'ලබා ගැනීම', 'பெறுதல்'],
  discount: ['discount', 'වට්ටම', 'தள்ளுபடி'],
  subtotal: ['Subtotal', 'උප එකතුව', 'உப மொத்தம்'],
  discounts: ['Discounts', 'වට්ටම්', 'தள்ளுபடிகள்'],
  taxIncluded: ['Tax included', 'බදු ඇතුළත්', 'வரி உட்பட'],
  tax: ['Tax', 'බදු', 'வரி'],
  total: ['TOTAL', 'මුළු මුදල', 'மொத்தம்'],
  change: ['Change', 'ඉතිරිය', 'மீதி'],
  thanks: ['Thank you', 'ස්තූතියි', 'நன்றி'],
  copy: ['COPY', 'පිටපත', 'நகல்'],
  voided: ['VOIDED', 'අවලංගු කළා', 'ரத்து செய்யப்பட்டது'],
  offline: [
    'OFFLINE SALE · WILL SYNC',
    'නොබැඳි විකුණුම · පසුව යාවත්කාලීන වේ',
    'ஆஃப்லைன் விற்பனை · பின்னர் ஒத்திசைக்கப்படும்',
  ],
  reprint: ['REPRINT · Attempt {attempt}', 'නැවත මුද්‍රණය · උත්සාහය {attempt}', 'மறு அச்சு · முயற்சி {attempt}'],
  taxOn: ['{code} on {amount}', '{amount} මත {code}', '{amount} மீது {code}'],
  return: ['Return', 'ආපසු භාරදීම', 'திருப்பி அளிப்பு'],
  postVoid: ['Post-void', 'පසු අවලංගු කිරීම', 'பின் ரத்து'],
  ofReceipt: ['of receipt {number}', 'රිසිට්පත {number} සඳහා', 'ரசீது {number} க்கு'],
  noReceipt: ['(no receipt)', '(රිසිට්පතක් නැත)', '(ரசீது இல்லை)'],
  reason: ['Reason', 'හේතුව', 'காரணம்'],
  quarantine: ['quarantine', 'වෙන් කර තබයි', 'தனியாக வைக்கப்பட்டது'],
  refund: ['REFUND', 'ආපසු ගෙවීම', 'பணத்திருப்பம்'],
  code: ['Code', 'කේතය', 'குறியீடு'],
  warrantyMonth: ['Warranty 1 month', 'වගකීම මාස 1', 'உத்தரவாதம் 1 மாதம்'],
  warrantyMonths: ['Warranty {months} months', 'වගකීම මාස {months}', 'உத்தரவாதம் {months} மாதங்கள்'],
  until: ['until {date}', '{date} දක්වා', '{date} வரை'],
  printerTest: ['Receipt printer test', 'රිසිට්පත් මුද්‍රකය පරීක්ෂාව', 'ரசீது அச்சுப்பொறி சோதனை'],
  paperSetting: [
    'Paper setting: {width} mm ({printed} mm printed)',
    'කඩදාසි සැකසුම: මි.මී. {width} (මි.මී. {printed} මුද්‍රණය වේ)',
    'காகித அமைப்பு: {width} மி.மீ ({printed} மி.மீ அச்சிடப்படும்)',
  ],
  bothEnds: [
    "Both ends of the line above must print. If one is cut off, set the printer's paper to {width} mm and the margins to None.",
    'ඉහත රේඛාවේ කෙළවර දෙකම මුද්‍රණය විය යුතුය. එකක් කැපී ගියහොත් මුද්‍රකයේ කඩදාසිය මි.මී. {width} ලෙසත් මායිම් None ලෙසත් සකසන්න.',
    'மேலே உள்ள கோட்டின் இரு முனைகளும் அச்சிடப்பட வேண்டும். ஒன்று வெட்டப்பட்டால் அச்சுப்பொறியின் காகிதத்தை {width} மி.மீ ஆகவும் ஓரங்களை None ஆகவும் அமைக்கவும்.',
  ],
  scripts: [
    'Sinhala and Tamil: සිංහල අකුරු · தமிழ் எழுத்துகள்',
    'සිංහල සහ දෙමළ: සිංහල අකුරු · தமிழ் எழுத்துகள்',
    'சிங்களம் மற்றும் தமிழ்: සිංහල අකුරු · தமிழ் எழுத்துகள்',
  ],
  scriptsCheck: [
    'If the line above shows boxes, install Noto Sans Sinhala and Noto Sans Tamil on this computer.',
    'ඉහත පේළියේ කොටු පෙනේ නම් මෙම පරිගණකයට Noto Sans Sinhala සහ Noto Sans Tamil ස්ථාපනය කරන්න.',
    'மேலே உள்ள வரியில் பெட்டிகள் தெரிந்தால் இந்தக் கணினியில் Noto Sans Sinhala மற்றும் Noto Sans Tamil ஐ நிறுவவும்.',
  ],
  drawerNote: [
    'Cash drawer: turn on "open cash drawer" in the printer driver to open it with every receipt.',
    'මුදල් ලාච්චුව: සෑම රිසිට්පතක් සමඟම එය විවෘත වීමට මුද්‍රක ධාවකයේ "open cash drawer" සක්‍රිය කරන්න.',
    'பணப் பெட்டி: ஒவ்வொரு ரசீதுடனும் திறக்க அச்சுப்பொறி இயக்கியில் "open cash drawer" ஐ இயக்கவும்.',
  ],
  drawerSlip: ['Cash drawer slip', 'මුදල් ලාච්චු පත්‍රිකාව', 'பணப் பெட்டிச் சீட்டு'],
  drawerActivity: ['Drawer activity {number}', 'ලාච්චු ක්‍රියාව {number}', 'பெட்டி செயல்பாடு {number}'],
  noSale: ['No sale', 'විකුණුමක් නැත', 'விற்பனை இல்லை'],
} as const satisfies Record<string, readonly [string, string, string]>;

export type ReceiptWord = keyof typeof RECEIPT_WORDS;

const fill = (template: string, values: Record<string, unknown>) =>
  template.replace(/\{(\w+)}/g, (whole, name: string) => (name in values ? escapeHtml(values[name]) : whole));

/**
 * The receipt's words in `language`, as escaped HTML. English with Sinhala prints "English / සිංහල"; a word with
 * values fills both halves.
 */
export function receiptWords(language: ReceiptLanguage) {
  return (word: ReceiptWord, values: Record<string, unknown> = {}): string => {
    const [en, si, ta] = RECEIPT_WORDS[word];
    if (language === 'SI') return fill(escapeHtml(si), values);
    if (language === 'TA') return fill(escapeHtml(ta), values);
    if (language === 'EN_SI') return `${fill(escapeHtml(en), values)} / ${fill(escapeHtml(si), values)}`;
    return fill(escapeHtml(en), values);
  };
}

/** The `lang` of a receipt document, so the printer driver's text shaping and font fallback pick the script. */
export function receiptLang(language: ReceiptLanguage): string {
  return language === 'SI' ? 'si' : language === 'TA' ? 'ta' : 'en';
}
