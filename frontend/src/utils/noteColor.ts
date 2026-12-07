/**
 * 便签配色工具：预设色与自定义颜色共用同一套解析逻辑。
 *
 * color 字段既可以是预设 key（yellow/green/...），也可以是 #RRGGBB 自定义色值。
 * 自定义颜色按相对亮度自动推导文字/边框颜色，保证深色背景上的文字依然可读。
 */

export type NoteTheme = { bg: string; border: string; text: string; accent: string }

export const NOTE_THEME: Record<string, NoteTheme> = {
  yellow: { bg: '#fff8d6', border: '#f2d675', text: '#4b3f13', accent: '#b45309' },
  green: { bg: '#e9f8ee', border: '#a7dbb8', text: '#164534', accent: '#047857' },
  blue: { bg: '#e8f2ff', border: '#a8c9f5', text: '#17365c', accent: '#2563eb' },
  pink: { bg: '#ffedf3', border: '#f4b7ce', text: '#5c2138', accent: '#db2777' },
  purple: { bg: '#f2edff', border: '#c9b9f5', text: '#3b2b63', accent: '#7c3aed' },
  gray: { bg: '#f1f5f9', border: '#cbd5e1', text: '#334155', accent: '#475569' }
}

export const NOTE_COLORS = [
  { key: 'yellow', label: '黄色', bg: NOTE_THEME.yellow.bg },
  { key: 'green', label: '绿色', bg: NOTE_THEME.green.bg },
  { key: 'blue', label: '蓝色', bg: NOTE_THEME.blue.bg },
  { key: 'pink', label: '粉色', bg: NOTE_THEME.pink.bg },
  { key: 'purple', label: '紫色', bg: NOTE_THEME.purple.bg },
  { key: 'gray', label: '灰色', bg: NOTE_THEME.gray.bg }
]

const HEX = /^#?([0-9a-f]{6})$/i

export function normalizeHex(value: unknown): string | null {
  if (typeof value !== 'string') return null
  const match = HEX.exec(value.trim())
  return match ? '#' + match[1].toUpperCase() : null
}

/** 标准 sRGB 相对亮度，用来判断自定义背景是深色还是浅色。 */
function luminance(hex: string): number {
  const channel = (start: number) => {
    const v = parseInt(hex.slice(start, start + 2), 16) / 255
    return v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4)
  }
  return 0.2126 * channel(1) + 0.7152 * channel(3) + 0.0722 * channel(5)
}

/** 解析便签颜色：预设 key 返回预设主题，自定义色值自动推导可读的文字与边框。 */
export function resolveNoteTheme(color?: string | null): NoteTheme {
  if (color && NOTE_THEME[color]) return NOTE_THEME[color]
  const hex = normalizeHex(color)
  if (!hex) return NOTE_THEME.yellow
  const light = luminance(hex) > 0.42
  return {
    bg: hex,
    border: light ? 'rgba(15, 23, 42, .18)' : 'rgba(255, 255, 255, .28)',
    text: light ? '#1f2937' : '#f8fafc',
    accent: light ? '#b45309' : '#fcd34d'
  }
}

/** 取色器的受控值：预设色取其背景色，自定义色原样返回。 */
export function noteColorToHex(color?: string | null): string {
  return normalizeHex(color) || resolveNoteTheme(color).bg
}
