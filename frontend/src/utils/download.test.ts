import { describe, it, expect } from 'vitest'
import { filenameFromDisposition } from './download'

describe('filenameFromDisposition', () => {
  it('解码 RFC 5987 filename* 中的中文文件名', () => {
    // Spring ContentDisposition 生成的头：ASCII 回退 + filename*=UTF-8''...
    const header = "attachment; filename=\"=?UTF-8?Q?=E4=BA=A7=E7=BA=BF?=.json\"; filename*=UTF-8''%E4%BA%A7%E7%BA%BF%E6%97%A5%E6%8A%A5.json"
    expect(filenameFromDisposition(header)).toBe('产线日报.json')
  })

  it('仅有 filename* 时也能解析', () => {
    expect(filenameFromDisposition("attachment; filename*=UTF-8''flow%20name.json")).toBe('flow name.json')
  })

  it('回退到普通 filename', () => {
    expect(filenameFromDisposition('attachment; filename="flow.json"')).toBe('flow.json')
    expect(filenameFromDisposition('attachment; filename=flow.json')).toBe('flow.json')
  })

  it('优先 filename* 而不是 ASCII 回退值', () => {
    const header = 'attachment; filename="fallback.json"; filename*=UTF-8\'\'%E4%B8%AD%E6%96%87.json'
    expect(filenameFromDisposition(header)).toBe('中文.json')
  })

  it('无响应头或无法解析时返回 null', () => {
    expect(filenameFromDisposition(null)).toBeNull()
    expect(filenameFromDisposition(undefined)).toBeNull()
    expect(filenameFromDisposition('attachment')).toBeNull()
  })
})
