import type { ReactNode } from 'react'

/** Flat product drawings on a colour field. Shapes use the field's ink so each tile stays two-tone plus marigold. */
const drawings: Record<string, { field: string; ink: string; body: ReactNode }> = {
  mug: { field: '#cfe0f5', ink: '#2c4a7c', body: <><path d="M30 38h38v30a10 10 0 0 1-10 10H40a10 10 0 0 1-10-10z" /><path d="M68 46h6a9 9 0 0 1 0 20h-6" fill="none" stroke="currentColor" strokeWidth="6" /><path d="M30 50h38v6H30z" fill="#f5b82e" /></> },
  tea: { field: '#d5ead9', ink: '#24543a', body: <><rect x="32" y="34" width="36" height="46" rx="3" /><rect x="30" y="26" width="40" height="10" rx="3" /><circle cx="50" cy="57" r="10" fill="#f5b82e" /><path d="M50 50c5 4 5 10 0 14-5-4-5-10 0-14z" /></> },
  lamp: { field: '#f8ddd2', ink: '#7a3522', body: <><path d="M36 80h30v-5H36z" /><path d="M50 76 38 50l22-20" fill="none" stroke="currentColor" strokeWidth="5" strokeLinejoin="round" /><path d="m54 22 20 16-14 10z" /><path d="m62 50 14-11 6 24z" fill="#f5b82e" opacity=".75" /></> },
  kettle: { field: '#dcd9f2', ink: '#3a3480', body: <><path d="M32 44h34l6 36H26z" /><path d="M34 42c0-22 30-22 30 0" fill="none" stroke="currentColor" strokeWidth="5" /><path d="m68 50 14-6-8 18z" /><rect x="26" y="74" width="46" height="6" fill="#f5b82e" /></> },
  pan: { field: '#e6e2dc', ink: '#33302c', body: <><path d="M22 48h56c0 18-12 28-28 28S22 66 22 48z" /><path d="M22 52h-7m63 0h7" stroke="currentColor" strokeWidth="6" strokeLinecap="round" /><path d="M40 40c-4-6 4-8 0-14m10 14c-4-6 4-8 0-14m10 14c-4-6 4-8 0-14" fill="none" stroke="#f5b82e" strokeWidth="3" strokeLinecap="round" /></> },
  shoe: { field: '#fbe3ac', ink: '#6b3d06', body: <><path d="M18 62c0-10 2-18 6-24 8 8 14 6 18 2l16 16 18 5c6 2 8 6 8 9H18z" /><path d="M16 70h70v7H16z" fill="#fff" /><path d="m44 46-6 6m13 1-6 6" stroke="#fff" strokeWidth="3" strokeLinecap="round" /></> },
  bag: { field: '#cfe8e6', ink: '#14504d', body: <><path d="M30 42a20 20 0 0 1 40 0v38H30z" /><path d="M42 24c0-8 16-8 16 0" fill="none" stroke="currentColor" strokeWidth="5" /><rect x="37" y="54" width="26" height="18" rx="2" fill="#f5b82e" /><path d="M37 60h26" stroke="currentColor" strokeWidth="2" /></> },
  watch: { field: '#e2e5ea', ink: '#2b3340', body: <><path d="M41 14h18v22H41zm0 50h18v22H41z" fill="#f5b82e" /><circle cx="50" cy="50" r="22" /><circle cx="50" cy="50" r="16" fill="#fff" /><path d="M50 40v10l7 5" fill="none" stroke="currentColor" strokeWidth="3" strokeLinecap="round" /></> },
  headphones: { field: '#e8d6ee', ink: '#4f2263', body: <><path d="M26 60V50a24 24 0 0 1 48 0v10" fill="none" stroke="currentColor" strokeWidth="6" /><rect x="20" y="54" width="14" height="26" rx="6" /><rect x="66" y="54" width="14" height="26" rx="6" /><path d="M34 58v18m32-18v18" stroke="#f5b82e" strokeWidth="4" /></> },
  book: { field: '#f6d3da', ink: '#7a1f38', body: <><path d="M28 22h40a4 4 0 0 1 4 4v52H32a4 4 0 0 1-4-4z" /><path d="M32 70h40v8H32a4 4 0 0 1 0-8z" fill="#fff" /><circle cx="50" cy="45" r="12" fill="#f5b82e" /><circle cx="50" cy="45" r="5" /></> },
  licence: { field: '#cfdcf8', ink: '#1f3b8c', body: <><rect x="20" y="28" width="60" height="44" rx="4" /><path d="m26 66 16-18 11 11 8-8 13 15z" fill="#fff" /><circle cx="64" cy="41" r="5" fill="#f5b82e" /></> },
  type: { field: '#dff0c9', ink: '#33561a', body: <><path d="M20 26h34M37 26v50" stroke="currentColor" strokeWidth="8" /><path d="M58 40h26M76 40v36M76 54c-4-8-15-6-15 3 0 7 8 9 12 6" fill="none" stroke="#c98a00" strokeWidth="5" /></> },
}

export function Art({ name, className = '' }: { name: string; className?: string }) {
  const drawing = drawings[name] ?? drawings['tea']!
  return (
    <svg viewBox="0 0 100 100" className={`art ${className}`} style={{ background: drawing.field, color: drawing.ink }} fill="currentColor" aria-hidden="true">
      {drawing.body}
    </svg>
  )
}
