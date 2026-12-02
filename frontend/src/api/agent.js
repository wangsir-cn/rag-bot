import request from './request'

// ===== 会话 =====
export const apiAgentSessions = () => request.get('/agent/sessions')
export const apiAgentSession = (id) => request.get(`/agent/sessions/${id}`)
export const apiAgentDeleteSession = (id) => request.delete(`/agent/sessions/${id}`)
export const apiAgentRenameSession = (id, title) => request.patch(`/agent/sessions/${id}`, { title })

// ===== 工具 / MCP / 技能 =====
export const apiAgentTools = () => request.get('/agent/tools')
export const apiAgentSkills = () => request.get('/agent/skills')
export const apiAgentAddMcp = (data) => request.post('/agent/mcp/add', data)
export const apiAgentRemoveMcp = (name) => request.delete(`/agent/mcp/${encodeURIComponent(name)}`)

/**
 * Agent 流式对话。事件与后端 AgentController 一致：
 * start / thinking / delta / tool_call / tool_args / tool_result / tool_end / notice / done / error
 */
export async function streamAgent(payload, handlers = {}) {
  const token = localStorage.getItem('rag_token')
  const response = await fetch('/api/agent/chat/stream', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: `Bearer ${token}` } : {})
    },
    body: JSON.stringify(payload),
    signal: handlers.signal
  })

  if (!response.ok || !response.body) {
    let message = `HTTP ${response.status}`
    try {
      const data = await response.json()
      message = data.message || data.error || message
    } catch (e) { /* 非 JSON 响应保持默认文案 */ }
    throw new Error(message)
  }

  const reader = response.body.getReader()
  const decoder = new TextDecoder('utf-8')
  let buffer = ''
  // 业务层收到 done/error 即结束：经代理转发的 SSE 连接常保持 keep-alive，
  // 只等 HTTP 关闭会一直卡在「生成中」
  let finished = false

  try {
    while (!finished) {
      const { done, value } = await reader.read()
      if (done) break
      buffer += decoder.decode(value, { stream: true }).replace(/\r\n/g, '\n')
      let idx = buffer.indexOf('\n\n')
      while (idx >= 0) {
        const frame = buffer.slice(0, idx)
        buffer = buffer.slice(idx + 2)
        if (handleFrame(frame, handlers)) { finished = true; break }
        idx = buffer.indexOf('\n\n')
      }
    }
    if (buffer.trim() && !finished) handleFrame(buffer, handlers)
  } finally {
    if (finished) {
      try { reader.cancel() } catch (e) { /* ignore */ }
    }
  }
}

/** 返回 true 表示收到业务结束事件 */
function handleFrame(frame, handlers) {
  let event = 'message'
  const dataLines = []
  for (const line of frame.split('\n')) {
    if (line.startsWith('event:')) event = line.slice(6).trim()
    else if (line.startsWith('data:')) dataLines.push(line.slice(5).trimStart())
  }
  if (!dataLines.length) return false

  const raw = dataLines.join('\n')
  let data = raw
  try { data = JSON.parse(raw) } catch (e) { /* 保留原始字符串 */ }

  switch (event) {
    case 'start': handlers.onStart?.(data); break
    case 'thinking': handlers.onThinking?.(data); break
    case 'delta': handlers.onDelta?.(data); break
    case 'tool_call': handlers.onToolCall?.(data); break
    case 'tool_args': handlers.onToolArgs?.(data); break
    case 'tool_result': handlers.onToolResult?.(data); break
    case 'tool_end': handlers.onToolEnd?.(data); break
    case 'notice': handlers.onNotice?.(data); break
    case 'done': handlers.onDone?.(data); return true
    case 'error':
      handlers.onError?.(typeof data === 'string' ? data : (data.message || '执行失败'))
      return true
    default: break
  }
  return false
}
