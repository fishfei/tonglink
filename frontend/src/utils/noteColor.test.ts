import { describe, expect, it } from 'vitest'
import { normalizeHex, noteColorToHex, resolveNoteTheme } from './noteColor'

describe('noteColor', () => {
  it('预设色保留原有主题', () => {
    expect(resolveNoteTheme('yellow').bg).toBe('#fff8d6')
    expect(resolveNoteTheme('blue').text).toBe('#17365c')
  })

  it('自定义色值按亮度推导可读文字：深色用浅字，浅色用深字', () => {
    const dark = resolveNoteTheme('#1e293b')
    expect(dark.bg).toBe('#1E293B')
    expect(dark.text).toBe('#f8fafc')

    const light = resolveNoteTheme('#fde68a')
    expect(light.bg).toBe('#FDE68A')
    expect(light.text).toBe('#1f2937')
  })

  it('兼容不带井号的色值，非法值回退为黄色', () => {
    expect(normalizeHex('fff000')).toBe('#FFF000')
    expect(normalizeHex('red')).toBeNull()
    expect(resolveNoteTheme('not-a-color').bg).toBe('#fff8d6')
    expect(noteColorToHex('green')).toBe('#e9f8ee')
    expect(noteColorToHex('#123abc')).toBe('#123ABC')
  })
})
