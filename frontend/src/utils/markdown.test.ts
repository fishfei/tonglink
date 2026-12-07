import { describe, expect, it } from 'vitest'
import { renderMarkdown } from './markdown'

describe('renderMarkdown', () => {
  it('渲染标题、列表与引用', () => {
    const html = renderMarkdown('# 标题\n- 第一项\n- 第二项\n> 备注')
    expect(html).toContain('<h1>标题</h1>')
    expect(html).toContain('<ul>')
    expect(html).toContain('<li>第一项</li>')
    expect(html).toContain('<blockquote>备注</blockquote>')
  })

  it('标题不强制要求井号后带空格，支持中文直接写 #标题', () => {
    const html = renderMarkdown('#标题\n##二级标题\n### 三级标题 ###')
    expect(html).toContain('<h1>标题</h1>')
    expect(html).toContain('<h2>二级标题</h2>')
    expect(html).toContain('<h3>三级标题</h3>')
  })

  it('渲染粗体、斜体、删除线、行内代码与代码块', () => {
    const html = renderMarkdown('**粗** *斜* ~~删~~ `code`\n```js\nconst a = 1\n```')
    expect(html).toContain('<strong>粗</strong>')
    expect(html).toContain('<em>斜</em>')
    expect(html).toContain('<del>删</del>')
    expect(html).toContain('<code>code</code>')
    expect(html).toContain('class="md-code"')
    expect(html).toContain('const a = 1')
  })

  it('转义 HTML，且不渲染危险协议链接', () => {
    const html = renderMarkdown('<img src=x onerror=alert(1)>\n[跳转](javascript:alert(1))')
    expect(html).not.toContain('<img')
    expect(html).toContain('&lt;img')
    expect(html).not.toContain('<a href="javascript')
    expect(html).toContain('[跳转](javascript:alert(1))')
  })

  it('保留安全链接与空输入', () => {
    expect(renderMarkdown('[文档](https://example.com/a?b=1&c=2)')).toContain('href="https://example.com/a?b=1&amp;c=2"')
    expect(renderMarkdown('')).toBe('')
    expect(renderMarkdown(null)).toBe('')
  })
})
