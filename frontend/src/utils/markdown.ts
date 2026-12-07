/**
 * 便签用的轻量 Markdown 渲染器。
 *
 * 不引入额外依赖：便签只是辅助说明，支持标题、列表、引用、代码块、
 * 粗体/斜体/删除线/行内代码/链接这些常用语法即可。
 * 所有输入先做 HTML 转义，链接只允许 http(s)、站内绝对路径与锚点，避免便签内容注入脚本。
 */

const HTML_ESCAPES: Record<string, string> = {
  '&': '&amp;',
  '<': '&lt;',
  '>': '&gt;',
  '"': '&quot;',
  "'": '&#39;'
}

function escapeHtml(value: string): string {
  return value.replace(/[&<>"']/g, ch => HTML_ESCAPES[ch])
}

/** 行内语法：先转义，再用占位符保护行内代码，防止 ** 等标记在 code 内被二次解析。 */
function inline(text: string): string {
  let html = escapeHtml(text)
  const codes: string[] = []
  html = html.replace(/`([^`]+)`/g, (_match, code: string) => {
    codes.push(`<code>${code}</code>`)
    return `\u0001${codes.length - 1}\u0001`
  })
  html = html.replace(/\[([^\]]+)\]\(([^)\s]+)\)/g, (match, label: string, href: string) => {
    const url = href.replace(/&amp;/g, '&')
    // javascript: / data: 等危险协议一律不渲染成链接
    if (!/^(https?:\/\/|\/|#)/i.test(url)) return match
    return `<a href="${escapeHtml(url)}" target="_blank" rel="noopener noreferrer">${label}</a>`
  })
  html = html.replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')
  html = html.replace(/(^|[^*])\*([^*\n]+)\*(?!\*)/g, '$1<em>$2</em>')
  html = html.replace(/(^|[^_])_([^_\n]+)_(?!_)/g, '$1<em>$2</em>')
  html = html.replace(/~~([^~]+)~~/g, '<del>$1</del>')
  html = html.replace(/\u0001(\d+)\u0001/g, (_match, index: string) => codes[Number(index)] || '')
  html = html.replace(/ {2,}$/, '<br />')
  return html
}

/** 把 Markdown 原文渲染成可安全插入 DOM 的 HTML 片段。 */
export function renderMarkdown(source: string | null | undefined): string {
  if (!source) return ''
  const text = String(source).replace(/\r\n?/g, '\n')
  const blocks: string[] = []
  // 围栏代码块先抽取，内容不再做行内解析；语言标签只作为纯文本展示
  const normalized = text.replace(/```([\w+-]*)\n([\s\S]*?)```/g, (_match, lang: string, code: string) => {
    const label = lang ? `<span class="md-code-lang">${escapeHtml(lang)}</span>` : ''
    blocks.push(`<pre class="md-code">${label}<code>${escapeHtml(code.replace(/\n$/, ''))}</code></pre>`)
    return `\u0000CODE${blocks.length - 1}\u0000`
  })

  const output: string[] = []
  let listType: 'ul' | 'ol' | null = null
  const closeList = () => {
    if (listType) {
      output.push(`</${listType}>`)
      listType = null
    }
  }

  for (const raw of normalized.split('\n')) {
    const line = raw.trimEnd()
    const trimmed = line.trim()
    if (!trimmed) {
      closeList()
      continue
    }
    const block = /^\u0000CODE(\d+)\u0000$/.exec(trimmed)
    if (block) {
      closeList()
      output.push(blocks[Number(block[1])] || '')
      continue
    }
    // 兼容 "# 标题" 与 "#标题"（中文用户常不加空格），另外允许 "## 标题 ##" 的收尾井号
    const heading = /^(#{1,6})(?!#)[ \t]*(.+)$/.exec(line)
    if (heading) {
      closeList()
      const level = heading[1].length
      const title = heading[2].replace(/\s+#+\s*$/, '')
      output.push(`<h${level}>${inline(title)}</h${level}>`)
      continue
    }
    if (/^(-{3,}|\*{3,})$/.test(trimmed)) {
      closeList()
      output.push('<hr />')
      continue
    }
    const quote = /^>\s?(.*)$/.exec(line)
    if (quote) {
      closeList()
      output.push(`<blockquote>${inline(quote[1])}</blockquote>`)
      continue
    }
    const unordered = /^[-*+]\s+(.+)$/.exec(line)
    const ordered = /^\d+[.)]\s+(.+)$/.exec(line)
    if (unordered || ordered) {
      const type = unordered ? 'ul' : 'ol'
      if (listType !== type) {
        closeList()
        output.push(`<${type}>`)
        listType = type
      }
      output.push(`<li>${inline((unordered || ordered)![1])}</li>`)
      continue
    }
    closeList()
    output.push(`<p>${inline(line)}</p>`)
  }
  closeList()
  return output.join('\n')
}
