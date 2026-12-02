/**
 * 轻量 Markdown 渲染（无第三方依赖，先转义再解析，避免 XSS）。
 * 支持：标题、段落、粗体/斜体/删除线、行内代码、代码块（带复制按钮）、
 *      有序/无序列表、引用、分割线、表格、链接与裸链接。
 */

const ESCAPE_MAP = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }

export function escapeHtml(value) {
  return String(value ?? '').replace(/[&<>"']/g, (ch) => ESCAPE_MAP[ch])
}

/** 代码块内容用 base64 放进 data 属性，避免引号/换行破坏 HTML */
function encodeCode(text) {
  const bytes = new TextEncoder().encode(text)
  let binary = ''
  for (let i = 0; i < bytes.length; i += 1) binary += String.fromCharCode(bytes[i])
  return btoa(binary)
}

export function decodeCode(base64) {
  try {
    const binary = atob(base64 || '')
    const bytes = new Uint8Array(binary.length)
    for (let i = 0; i < binary.length; i += 1) bytes[i] = binary.charCodeAt(i)
    return new TextDecoder().decode(bytes)
  } catch (e) {
    return ''
  }
}

function renderInline(raw) {
  const codes = []
  let text = escapeHtml(raw)
  // 行内代码先抽出来，避免里面的 * _ 被当成强调语法
  text = text.replace(/`([^`\n]+)`/g, (_, code) => {
    codes.push(code)
    return `\u0000${codes.length - 1}\u0000`
  })
  text = text.replace(/\[([^\]]+)\]\((https?:\/\/[^\s)]+)\)/g,
    '<a class="md-link" href="$2" target="_blank" rel="noopener noreferrer">$1</a>')
  text = text.replace(/\*\*([^*\n]+)\*\*/g, '<strong>$1</strong>')
  text = text.replace(/__([^_\n]+)__/g, '<strong>$1</strong>')
  text = text.replace(/(^|[^*])\*([^*\n]+)\*/g, '$1<em>$2</em>')
  text = text.replace(/~~([^~\n]+)~~/g, '<del>$1</del>')
  // 裸链接（前面不是引号/字母，避免匹配到刚生成的 href）
  text = text.replace(/(^|[\s(])(https?:\/\/[^\s<)]+)/g,
    '$1<a class="md-link" href="$2" target="_blank" rel="noopener noreferrer">$2</a>')
  text = text.replace(/\u0000(\d+)\u0000/g, (_, idx) => `<code class="md-inline-code">${codes[Number(idx)]}</code>`)
  return text
}

function codeBlock(code, lang) {
  const label = lang ? escapeHtml(lang) : 'text'
  return `<div class="md-code"><div class="md-code-head"><span class="md-code-lang">${label}</span>`
    + `<button type="button" class="md-copy" data-code="${encodeCode(code)}">复制</button></div>`
    + `<pre class="md-pre"><code>${escapeHtml(code)}</code></pre></div>`
}

function splitRow(line) {
  return line.trim().replace(/^\|/, '').replace(/\|$/, '').split('|').map((cell) => cell.trim())
}

function isSeparator(line) {
  if (!line || !line.includes('-')) return false
  const cells = splitRow(line)
  return cells.length > 0 && cells.every((cell) => /^:?-{1,}:?$/.test(cell.replace(/\s/g, '')))
}

function listItemHtml(text, indent) {
  const pad = Math.min(indent, 8) * 12
  return `<li class="md-li"${pad ? ` style="margin-left:${pad}px"` : ''}>${renderInline(text)}</li>`
}

/**
 * @param {string} source markdown 文本
 * @returns {string} 安全的 HTML
 */
export function renderMarkdown(source) {
  const lines = String(source ?? '').replace(/\r\n?/g, '\n').split('\n')
  const html = []
  let i = 0

  while (i < lines.length) {
    const line = lines[i]

    // 代码块
    const fence = line.match(/^\s*```(\S*)\s*$/)
    if (fence) {
      const lang = fence[1] || ''
      const buffer = []
      i += 1
      while (i < lines.length && !/^\s*```\s*$/.test(lines[i])) {
        buffer.push(lines[i])
        i += 1
      }
      i += 1 // 跳过结尾 ```
      html.push(codeBlock(buffer.join('\n'), lang))
      continue
    }

    if (/^\s*$/.test(line)) { i += 1; continue }

    // 标题
    const heading = line.match(/^(#{1,6})\s+(.*)$/)
    if (heading) {
      const level = heading[1].length
      html.push(`<h${level} class="md-h md-h${level}">${renderInline(heading[2])}</h${level}>`)
      i += 1
      continue
    }

    // 分割线
    if (/^\s*([-*_])\s*(\1\s*){2,}$/.test(line)) {
      html.push('<hr class="md-hr">')
      i += 1
      continue
    }

    // 表格
    if (line.includes('|') && i + 1 < lines.length && isSeparator(lines[i + 1])) {
      const headers = splitRow(line)
      const aligns = splitRow(lines[i + 1]).map((cell) => {
        const c = cell.replace(/\s/g, '')
        if (c.startsWith(':') && c.endsWith(':')) return 'center'
        if (c.endsWith(':')) return 'right'
        return 'left'
      })
      i += 2
      const rows = []
      while (i < lines.length && lines[i].includes('|') && !/^\s*$/.test(lines[i])) {
        rows.push(splitRow(lines[i]))
        i += 1
      }
      const head = headers.map((h, idx) =>
        `<th style="text-align:${aligns[idx] || 'left'}">${renderInline(h)}</th>`).join('')
      const body = rows.map((row) => `<tr>${headers.map((_, idx) =>
        `<td style="text-align:${aligns[idx] || 'left'}">${renderInline(row[idx] || '')}</td>`).join('')}</tr>`).join('')
      html.push(`<div class="md-table-wrap"><table class="md-table"><thead><tr>${head}</tr></thead><tbody>${body}</tbody></table></div>`)
      continue
    }

    // 引用
    if (/^\s*>\s?/.test(line)) {
      const buffer = []
      while (i < lines.length && /^\s*>\s?/.test(lines[i])) {
        buffer.push(lines[i].replace(/^\s*>\s?/, ''))
        i += 1
      }
      html.push(`<blockquote class="md-quote">${renderMarkdown(buffer.join('\n'))}</blockquote>`)
      continue
    }

    // 列表
    if (/^\s*([-*+]|\d+\.)\s+/.test(line)) {
      const ordered = /^\s*\d+\./.test(line)
      const items = []
      while (i < lines.length) {
        const m = lines[i].match(/^(\s*)([-*+]|\d+\.)\s+(.*)$/)
        if (!m) break
        items.push(listItemHtml(m[3], m[1].length))
        i += 1
      }
      html.push(`<${ordered ? 'ol' : 'ul'} class="md-list">${items.join('')}</${ordered ? 'ol' : 'ul'}>`)
      continue
    }

    // 段落：吃到空行或下一个块级语法为止
    const para = [line]
    i += 1
    while (i < lines.length) {
      const next = lines[i]
      if (/^\s*$/.test(next)) break
      if (/^\s*```/.test(next)) break
      if (/^(#{1,6})\s+/.test(next)) break
      if (/^\s*>\s?/.test(next)) break
      if (/^\s*([-*+]|\d+\.)\s+/.test(next)) break
      if (next.includes('|') && i + 1 < lines.length && isSeparator(lines[i + 1])) break
      para.push(next)
      i += 1
    }
    html.push(`<p class="md-p">${para.map(renderInline).join('<br>')}</p>`)
  }

  return html.join('')
}
