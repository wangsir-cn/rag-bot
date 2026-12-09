<template>
  <div class="agent-page">
    <!-- ==================== 会话栏 ==================== -->
    <aside class="agent-sidebar">
      <div class="side-head">
        <div class="side-brand">
          <span class="brand-mark"><el-icon><MagicStick /></el-icon></span>
          <div class="brand-text">
            <div class="brand-title">Agent</div>
            <div class="brand-sub">AgentScope Harness</div>
          </div>
        </div>
        <el-tooltip content="新建对话" placement="bottom">
          <el-button class="new-btn" circle size="small" @click="newChat">
            <el-icon><Plus /></el-icon>
          </el-button>
        </el-tooltip>
      </div>

      <div class="session-list">
        <div
          v-for="s in sessions"
          :key="s.id"
          class="session-item"
          :class="{ active: s.id === currentSessionId }"
          @click="openSession(s.id)"
        >
          <el-icon class="session-icon"><ChatLineRound /></el-icon>
          <div class="session-info">
            <div class="session-title">{{ s.title || '新对话' }}</div>
            <div class="session-meta">{{ relativeTime(s.updatedAt) }} · {{ s.messageCount }} 条</div>
          </div>
          <el-dropdown trigger="click" @command="(cmd) => onSessionCommand(cmd, s)" @click.stop>
            <button class="session-more" title="更多" @click.stop>
              <el-icon><MoreFilled /></el-icon>
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="rename">重命名</el-dropdown-item>
                <el-dropdown-item command="delete" divided>删除会话</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
        <div v-if="!sessions.length" class="side-empty">
          还没有对话记录<br />直接在右侧提问开始
        </div>
      </div>

      <div class="side-foot">
        <button class="foot-btn" :class="{ active: panelOpen && activeTab === 'tools' }" @click="openPanel('tools')">
          <el-icon><Tools /></el-icon><span>工具</span><em>{{ tools.length }}</em>
        </button>
        <button class="foot-btn" :class="{ active: panelOpen && activeTab === 'mcp' }" @click="openPanel('mcp')">
          <el-icon><Connection /></el-icon><span>MCP</span><em>{{ mcpServers.length }}</em>
        </button>
        <button class="foot-btn" :class="{ active: panelOpen && activeTab === 'skills' }" @click="openPanel('skills')">
          <el-icon><Reading /></el-icon><span>技能</span><em>{{ skills.length }}</em>
        </button>
      </div>
    </aside>

    <!-- ==================== 主区 ==================== -->
    <main class="agent-main">
      <header class="agent-header">
        <div class="header-left">
          <div class="agent-avatar"><el-icon><MagicStick /></el-icon></div>
          <div class="agent-id">
            <div class="agent-name">
              RAG Agent
              <span class="agent-badge">智能体</span>
            </div>
            <div class="agent-desc">能搜索网页、查知识库、读写文件、执行命令、运行代码</div>
          </div>
        </div>
        <div class="header-right">
          <span class="status" :class="{ busy: sending }">
            <i></i>{{ sending ? '执行中' : '就绪' }}
          </span>
          <el-tooltip :content="panelOpen ? '收起面板' : '展开能力面板'" placement="bottom-end">
            <button class="icon-btn" @click="panelOpen = !panelOpen">
              <el-icon><component :is="panelOpen ? Fold : Expand" /></el-icon>
            </button>
          </el-tooltip>
        </div>
      </header>

      <div ref="messagesRef" class="agent-messages" @scroll="onScroll" @click="onMessagesClick">
        <!-- 加载历史 -->
        <div v-if="loadingSession" class="session-loading">
          <el-icon class="is-loading"><Loading /></el-icon>
          <span>正在加载会话…</span>
        </div>

        <!-- 空状态 -->
        <div v-else-if="!messages.length" class="empty-state">
          <div class="empty-logo"><el-icon><MagicStick /></el-icon></div>
          <h2>今天想让我做点什么？</h2>
          <p>我会自己拆解步骤、调用工具，再把结果整理给你。</p>
          <div class="suggestions">
            <button v-for="item in suggestions" :key="item.title" class="suggestion" @click="send(item.prompt)">
              <span class="suggestion-icon"><el-icon><component :is="item.icon" /></el-icon></span>
              <span class="suggestion-text">
                <strong>{{ item.title }}</strong>
                <em>{{ item.desc }}</em>
              </span>
            </button>
          </div>
        </div>

        <!-- 消息 -->
        <div v-else class="messages-inner">
          <div v-for="m in messages" :key="m.id" class="msg-row" :class="m.role">
            <div class="msg-avatar">
              <el-icon v-if="m.role === 'user'"><User /></el-icon>
              <el-icon v-else><MagicStick /></el-icon>
            </div>
            <div class="msg-body">
              <div class="msg-head">
                <span class="msg-author">{{ m.role === 'user' ? '我' : 'Agent' }}</span>
                <span v-if="m.at" class="msg-time">{{ clock(m.at) }}</span>
              </div>

              <!-- 思考过程 -->
              <div v-if="m.thinking" class="thinking-box">
                <button class="thinking-head" @click="toggleThinking(m)">
                  <el-icon class="thinking-icon">
                    <Loading v-if="m.streaming && !m.content" class="is-loading" />
                    <Cpu v-else />
                  </el-icon>
                  <span>{{ m.streaming && !m.content ? '思考中…' : '思考过程' }}</span>
                  <el-icon class="chev" :class="{ open: m.thinkingOpen }"><ArrowDown /></el-icon>
                </button>
                <div
                  v-show="m.thinkingOpen"
                  :data-thinking-id="m.id"
                  class="thinking-text"
                  @scroll="onThinkingScroll(m.id, $event)"
                >{{ m.thinking }}<span v-if="m.streaming && !m.content" class="caret"></span></div>
              </div>

              <!-- 工具步骤 -->
              <div v-if="m.tools && m.tools.length" class="steps">
                <button class="steps-head" @click="m.stepsOpen = !m.stepsOpen">
                  <span class="steps-pulse" :class="{ running: hasRunning(m) }"></span>
                  <span class="steps-title">{{ stepsSummary(m) }}</span>
                  <el-icon class="chev" :class="{ open: m.stepsOpen }"><ArrowDown /></el-icon>
                </button>
                <div v-show="m.stepsOpen" class="steps-body">
                  <div
                    v-for="t in m.tools"
                    :key="t.id"
                    class="step"
                    :class="'state-' + String(t.state || 'RUNNING').toLowerCase()"
                  >
                    <div class="step-head" @click="t.open = !t.open">
                      <span class="step-dot"></span>
                      <code class="step-name">{{ t.name }}</code>
                      <span class="step-state">{{ stateLabel(t.state) }}</span>
                      <span v-if="t.elapsedMs" class="step-time">{{ (t.elapsedMs / 1000).toFixed(1) }}s</span>
                      <el-icon class="chev" :class="{ open: t.open }"><ArrowDown /></el-icon>
                    </div>
                    <div v-show="t.open" class="step-detail">
                      <div v-if="t.args" class="step-block">
                        <span class="step-label">参数</span>
                        <pre>{{ prettyArgs(t.args) }}</pre>
                      </div>
                      <div v-if="t.result" class="step-block">
                        <span class="step-label">结果</span>
                        <pre>{{ truncate(t.result, 1200) }}</pre>
                      </div>
                      <div v-if="!t.args && !t.result" class="step-empty">
                        {{ (t.state || 'RUNNING') === 'RUNNING' ? '等待返回…' : '没有输出内容' }}
                      </div>
                    </div>
                  </div>
                </div>
              </div>

              <!-- 正文 -->
              <div v-if="m.content" class="bubble markdown-body" v-html="renderMessage(m)"></div>
              <div v-else-if="m.streaming && !m.thinking && !(m.tools && m.tools.length)" class="bubble typing">
                <span></span><span></span><span></span>
              </div>

              <div v-if="m.notice" class="notice">
                <el-icon><InfoFilled /></el-icon><span>{{ m.notice }}</span>
              </div>
              <div v-if="m.error" class="msg-error">
                <el-icon><WarningFilled /></el-icon><span>{{ m.error }}</span>
              </div>

              <!-- 操作条 -->
              <div v-if="m.role === 'assistant' && !m.streaming && (m.content || m.error)" class="msg-actions">
                <button v-if="m.content" class="act" @click="copyMessage(m)">
                  <el-icon><CopyDocument /></el-icon>复制
                </button>
                <button v-if="isLastAnswer(m)" class="act" @click="regenerate">
                  <el-icon><RefreshRight /></el-icon>重新生成
                </button>
                <span v-if="m.elapsedMs" class="act-time">耗时 {{ (m.elapsedMs / 1000).toFixed(1) }}s</span>
              </div>
            </div>
          </div>
        </div>
      </div>

      <button v-if="!atBottom && messages.length" class="to-bottom" title="回到最新" @click="scrollToBottom(true)">
        <el-icon><ArrowDown /></el-icon>
      </button>

      <footer class="composer">
        <div class="composer-inner">
          <div class="composer-box" :class="{ focus: inputFocused, disabled: sending }">
            <el-input
              v-model="input"
              type="textarea"
              :autosize="{ minRows: 1, maxRows: 6 }"
              resize="none"
              :disabled="sending"
              placeholder="描述你的任务，Enter 发送，Shift + Enter 换行"
              @keydown="onKeydown"
              @focus="inputFocused = true"
              @blur="inputFocused = false"
            />
            <div class="composer-foot">
              <span class="composer-hint">
                {{ sending ? '正在执行，可随时停止' : `可调用 ${tools.length} 个工具 · 结果仅作参考` }}
              </span>
              <el-button v-if="sending" class="send-btn stop" circle title="停止" @click="stop">
                <el-icon><CloseBold /></el-icon>
              </el-button>
              <el-button
                v-else
                class="send-btn"
                circle
                type="primary"
                title="发送"
                :disabled="!input.trim()"
                @click="send()"
              >
                <el-icon><Promotion /></el-icon>
              </el-button>
            </div>
          </div>
        </div>
      </footer>
    </main>

    <!-- ==================== 能力面板 ==================== -->
    <transition name="panel">
      <aside v-if="panelOpen" class="agent-panel">
        <div class="panel-head">
          <span>能力面板</span>
          <button class="icon-btn" title="关闭" @click="panelOpen = false">
            <el-icon><Close /></el-icon>
          </button>
        </div>

        <div class="panel-tabs">
          <button
            v-for="tab in tabs"
            :key="tab.key"
            class="panel-tab"
            :class="{ active: activeTab === tab.key }"
            @click="activeTab = tab.key"
          >
            {{ tab.label }}<em>{{ tab.count }}</em>
          </button>
        </div>

        <div class="panel-body">
          <template v-if="activeTab === 'tools'">
            <p class="panel-tip">Agent 会根据任务自动挑选工具，不需要手动调用。</p>
            <div v-for="t in tools" :key="t.name" class="tool-card">
              <code class="tool-name">{{ t.name }}</code>
              <p class="tool-desc">{{ t.description || '暂无描述' }}</p>
              <span class="tool-source">{{ t.source }}</span>
            </div>
            <div v-if="!tools.length" class="panel-empty">未发现可用工具</div>
          </template>

          <template v-else-if="activeTab === 'mcp'">
            <p class="panel-tip">接入外部 MCP 服务器，其工具会自动合并给 Agent 使用。</p>
            <el-button class="panel-btn" size="small" type="primary" plain @click="showMcpDialog = true">
              <el-icon><Plus /></el-icon>添加 MCP 服务器
            </el-button>
            <div v-for="name in mcpServers" :key="name" class="mcp-card">
              <div class="mcp-main">
                <span class="mcp-dot"></span>
                <div>
                  <div class="mcp-name">{{ name }}</div>
                  <div class="mcp-meta">已连接</div>
                </div>
              </div>
              <button class="icon-btn danger" title="移除" @click="removeMcp(name)">
                <el-icon><Delete /></el-icon>
              </button>
            </div>
            <div v-if="!mcpServers.length" class="panel-empty">暂无 MCP 服务器</div>
          </template>

          <template v-else>
            <p class="panel-tip">技能是 Markdown 说明文件，Agent 遇到对应任务时按需加载。</p>
            <el-button class="panel-btn" size="small" plain @click="loadSkills">
              <el-icon><Refresh /></el-icon>刷新列表
            </el-button>
            <div v-for="s in skills" :key="s.name + s.file" class="skill-card">
              <div class="skill-name">{{ s.name }}</div>
              <p class="skill-desc">{{ s.description || '暂无描述' }}</p>
              <code class="skill-file">{{ s.file }}</code>
            </div>
            <div v-if="!skills.length" class="panel-empty">还没有技能文件</div>
          </template>
        </div>
      </aside>
    </transition>

    <!-- MCP 添加 -->
    <el-dialog v-model="showMcpDialog" title="添加 MCP 服务器" width="520px" append-to-body>
      <el-form :model="mcpForm" label-width="92px">
        <el-form-item label="名称">
          <el-input v-model="mcpForm.name" placeholder="如 filesystem" />
        </el-form-item>
        <el-form-item label="传输方式">
          <el-select v-model="mcpForm.transport" style="width: 100%">
            <el-option label="StdIO（本地进程）" value="stdio" />
            <el-option label="SSE（远程）" value="sse" />
            <el-option label="Streamable HTTP" value="streamableHttp" />
          </el-select>
        </el-form-item>
        <template v-if="mcpForm.transport === 'stdio'">
          <el-form-item label="命令">
            <el-input v-model="mcpForm.command" placeholder="如 npx" />
          </el-form-item>
          <el-form-item label="参数">
            <el-input v-model="mcpForm.argsText" placeholder="空格分隔，如 -y @modelcontextprotocol/server-filesystem ./data" />
          </el-form-item>
        </template>
        <el-form-item v-else label="URL">
          <el-input v-model="mcpForm.url" placeholder="https://example.com/mcp" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="showMcpDialog = false">取消</el-button>
        <el-button type="primary" :loading="mcpAdding" @click="addMcp">添加</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, reactive, computed, nextTick, onMounted, onBeforeUnmount } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  Plus, Promotion, ChatLineRound, MagicStick, CloseBold, Close, CopyDocument, RefreshRight,
  Tools, Connection, Reading, ArrowDown, Cpu, Loading, WarningFilled, InfoFilled, User,
  MoreFilled, Delete, Expand, Fold, Refresh, Search, Document
} from '@element-plus/icons-vue'
import { renderMarkdown, decodeCode } from '../utils/markdown'
import {
  apiAgentSessions, apiAgentSession, apiAgentDeleteSession, apiAgentRenameSession,
  apiAgentTools, apiAgentSkills, apiAgentAddMcp, apiAgentRemoveMcp, streamAgent
} from '../api/agent'

const sessions = ref([])
const currentSessionId = ref('')
const messages = ref([])
const input = ref('')
const sending = ref(false)
const loadingSession = ref(false)
const atBottom = ref(true)
const inputFocused = ref(false)
const messagesRef = ref(null)

const panelOpen = ref(window.innerWidth >= 1280)
const activeTab = ref('tools')
const tools = ref([])
const mcpServers = ref([])
const skills = ref([])
const showMcpDialog = ref(false)
const mcpAdding = ref(false)
const mcpForm = reactive({ name: '', transport: 'stdio', command: '', argsText: '', url: '' })

let controller = null
let seq = 0

const tabs = computed(() => [
  { key: 'tools', label: '工具', count: tools.value.length },
  { key: 'mcp', label: 'MCP', count: mcpServers.value.length },
  { key: 'skills', label: '技能', count: skills.value.length }
])

const suggestions = [
  { title: '研究一个话题', desc: '联网搜索并整理结论', icon: Search, prompt: '帮我搜索一下最近半年 AI Agent 领域的重要进展，整理成要点并说明趋势' },
  { title: '基于知识库回答', desc: '先查资料再作答', icon: Document, prompt: '在知识库里检索项目相关文档，总结一下核心设计和关键流程' },
  { title: '写点代码', desc: '生成并验证脚本', icon: Cpu, prompt: '写一个 Python 脚本，统计当前目录下各类文件的数量和总大小，并运行验证' },
  { title: '梳理项目架构', desc: '读代码后给说明', icon: MagicStick, prompt: '阅读当前项目的代码结构，说明前后端模块划分和关键调用链路' }
]

const mdCache = new Map()

onMounted(() => {
  loadSessions()
  loadTools()
  loadSkills()
})

onBeforeUnmount(() => {
  if (controller) controller.abort()
})

/* ---------------- 会话 ---------------- */

async function loadSessions() {
  try {
    const res = await apiAgentSessions()
    sessions.value = res.sessions || []
  } catch (e) {
    /* 未登录时静默失败 */
  }
}

function newChat() {
  if (sending.value) stop()
  currentSessionId.value = ''
  messages.value = []
  mdCache.clear()
  thinkingPinned.clear()
  input.value = ''
  nextTick(() => scrollToBottom(true))
}

async function openSession(id) {
  if (id === currentSessionId.value) return
  if (sending.value) stop()
  loadingSession.value = true
  messages.value = []
  mdCache.clear()
  thinkingPinned.clear()
  try {
    const detail = await apiAgentSession(id)
    const session = detail.session || {}
    currentSessionId.value = id
    messages.value = (session.messages || []).map((m) => ({
      id: uid(),
      role: String(m.role || '').toUpperCase() === 'USER' ? 'user' : 'assistant',
      content: m.content || '',
      thinking: m.thinking || '',
      tools: (m.tools || []).map((t) => ({ ...t, open: false })),
      at: m.at,
      streaming: false,
      error: m.error ? '上一轮执行中断，内容可能不完整' : '',
      notice: '',
      thinkingOpen: false,
      stepsOpen: false,
      startedAt: m.at,
      elapsedMs: 0
    }))
    mdCache.clear()
    nextTick(() => scrollToBottom(true))
  } catch (e) {
    ElMessage.error('加载会话失败')
  } finally {
    loadingSession.value = false
  }
}

async function onSessionCommand(command, session) {
  if (command === 'rename') {
    try {
      const { value } = await ElMessageBox.prompt('输入新的会话标题', '重命名', {
        inputValue: session.title,
        inputValidator: (val) => (val && val.trim() ? true : '标题不能为空'),
        confirmButtonText: '保存',
        cancelButtonText: '取消'
      })
      await apiAgentRenameSession(session.id, value.trim())
      await loadSessions()
    } catch (e) {
      /* 取消 */
    }
    return
  }
  if (command === 'delete') {
    try {
      await ElMessageBox.confirm('删除后会话记录不可恢复，确定删除吗？', '删除会话', {
        type: 'warning',
        confirmButtonText: '删除',
        cancelButtonText: '取消'
      })
      await apiAgentDeleteSession(session.id)
      if (currentSessionId.value === session.id) newChat()
      await loadSessions()
      ElMessage.success('已删除')
    } catch (e) {
      /* 取消 */
    }
  }
}

/* ---------------- 对话 ---------------- */

function uid() {
  seq += 1
  return `m${Date.now()}_${seq}`
}

function findTool(answer, id) {
  return answer.tools.find((t) => t.id === id)
}

/** 事件乱序（args/result 先于 call 到达）时按 id 补建工具条目 */
function ensureTool(answer, payload) {
  if (!payload || !payload.id) return null
  let tool = findTool(answer, payload.id)
  if (!tool) {
    tool = {
      id: payload.id,
      name: payload.name || 'tool',
      args: '',
      result: '',
      state: 'RUNNING',
      elapsedMs: 0,
      startedAt: Date.now(),
      open: false
    }
    answer.tools.push(tool)
  }
  return tool
}

async function send(text) {
  const content = (text ?? input.value).trim()
  if (!content || sending.value) return

  const sessionId = currentSessionId.value || crypto.randomUUID()
  currentSessionId.value = sessionId
  input.value = ''

  messages.value.push({ id: uid(), role: 'user', content, at: Date.now() })
  const answer = reactive({
    id: uid(),
    role: 'assistant',
    content: '',
    thinking: '',
    tools: [],
    notice: '',
    error: '',
    streaming: true,
    thinkingOpen: true,
    stepsOpen: true,
    at: Date.now(),
    startedAt: Date.now(),
    elapsedMs: 0
  })
  messages.value.push(answer)

  sending.value = true
  scrollToBottom(true)
  controller = new AbortController()

  try {
    await streamAgent(
      { message: content, sessionId },
      {
        signal: controller.signal,
        onStart: (d) => {
          if (d && d.sessionId) currentSessionId.value = d.sessionId
        },
        onThinking: (d) => {
          answer.thinking += d.content || ''
          scrollThinking(answer.id)
          scrollToBottom()
        },
        onDelta: (d) => {
          // 正文开始输出，思考过程自动收起（只收一次）
          if (!answer.content && answer.thinking) answer.thinkingOpen = false
          answer.content += d.content || ''
          scrollToBottom()
        },
        onToolCall: (d) => {
          answer.stepsOpen = true
          ensureTool(answer, d)
          scrollToBottom()
        },
        onToolArgs: (d) => {
          const t = ensureTool(answer, d)
          if (t) {
            t.args += d.content || ''
            scrollToBottom()
          }
        },
        onToolResult: (d) => {
          const t = ensureTool(answer, d)
          if (t) {
            if (t.result.length < 20000) t.result += d.content || ''
            scrollToBottom()
          }
        },
        onToolEnd: (d) => {
          const t = findTool(answer, d.id)
          if (t) {
            t.state = d.state || 'SUCCESS'
            t.elapsedMs = Date.now() - (t.startedAt || Date.now())
          }
        },
        onNotice: (d) => {
          answer.notice = d.content || ''
        },
        onDone: (d) => {
          answer.elapsedMs = d && d.elapsedMs ? d.elapsedMs : Date.now() - answer.startedAt
        },
        onError: (message) => {
          answer.error = message || '执行失败'
        }
      }
    )
  } catch (e) {
    if (e.name === 'AbortError') {
      answer.notice = '已停止生成'
    } else {
      answer.error = e.message || '请求失败'
    }
  } finally {
    answer.streaming = false
    if (answer.thinking) {
      answer.thinkingOpen = false
      resetThinking(answer.id)
    }
    if (answer.tools.length && answer.content) answer.stepsOpen = false
    sending.value = false
    controller = null
    scrollToBottom()
    loadSessions()
  }
}

function stop() {
  if (controller) controller.abort()
}

function regenerate() {
  if (sending.value) return
  const list = messages.value
  let lastUser = -1
  for (let i = list.length - 1; i >= 0; i -= 1) {
    if (list[i].role === 'user') { lastUser = i; break }
  }
  if (lastUser < 0) return
  const question = list[lastUser].content
  list.splice(lastUser)
  send(question)
}

function onKeydown(event) {
  if (event.key === 'Enter' && !event.shiftKey) {
    event.preventDefault()
    send()
  }
}

async function copyMessage(m) {
  try {
    await navigator.clipboard.writeText(m.content)
    ElMessage.success('已复制')
  } catch (e) {
    ElMessage.error('复制失败')
  }
}

function isLastAnswer(m) {
  for (let i = messages.value.length - 1; i >= 0; i -= 1) {
    if (messages.value[i].role === 'assistant') return messages.value[i].id === m.id
  }
  return false
}

/* ---------------- 展示辅助 ---------------- */

function renderMessage(m) {
  const cached = mdCache.get(m.id)
  if (cached && cached.content === m.content) return cached.html
  const html = renderMarkdown(m.content)
  // 流式过程中内容不断变化，缓存只保留最新一份，避免无限增长
  mdCache.set(m.id, { content: m.content, html })
  return html
}

function onMessagesClick(event) {
  const btn = event.target.closest('.md-copy')
  if (!btn) return
  const code = decodeCode(btn.dataset.code || '')
  navigator.clipboard.writeText(code).then(() => {
    const original = btn.textContent
    btn.textContent = '已复制'
    setTimeout(() => { btn.textContent = original }, 1500)
  }).catch(() => ElMessage.error('复制失败'))
}

function prettyArgs(raw) {
  if (!raw) return ''
  try {
    return JSON.stringify(JSON.parse(raw), null, 2)
  } catch (e) {
    return raw
  }
}

function truncate(text, max) {
  if (!text) return ''
  return text.length > max ? `${text.slice(0, max)}\n…（已截断，共 ${text.length} 字）` : text
}

function stateLabel(state) {
  switch (String(state || 'RUNNING')) {
    case 'SUCCESS': return '完成'
    case 'ERROR': return '失败'
    case 'DENIED': return '已拒绝'
    case 'INTERRUPTED': return '中断'
    default: return '执行中'
  }
}

function hasRunning(m) {
  return !!m.streaming && (m.tools || []).some((t) => String(t.state || 'RUNNING') === 'RUNNING')
}

function stepsSummary(m) {
  const total = (m.tools || []).length
  const running = (m.tools || []).filter((t) => String(t.state || 'RUNNING') === 'RUNNING').length
  if (running) return `正在执行 ${running} 个工具…`
  return `执行了 ${total} 个工具`
}

function relativeTime(ts) {
  if (!ts) return ''
  const diff = Date.now() - ts
  if (diff < 60 * 1000) return '刚刚'
  if (diff < 60 * 60 * 1000) return `${Math.floor(diff / 60000)} 分钟前`
  if (diff < 24 * 60 * 60 * 1000) return `${Math.floor(diff / 3600000)} 小时前`
  const d = new Date(ts)
  return `${d.getMonth() + 1}月${d.getDate()}日`
}

function clock(ts) {
  if (!ts) return ''
  const d = new Date(ts)
  return `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`
}

/* ---------------- 滚动 ---------------- */

function onScroll() {
  const el = messagesRef.value
  if (!el) return
  atBottom.value = el.scrollHeight - el.scrollTop - el.clientHeight < 80
}

function scrollToBottom(force = false) {
  if (!force && !atBottom.value) return
  nextTick(() => {
    const el = messagesRef.value
    if (!el) return
    el.scrollTop = el.scrollHeight
    atBottom.value = true
  })
}

/* 思考过程是自带滚动的固定高度框：流式追加时让它自己吸底，否则文字涨满后
   只有滚动条变短、内容停在顶部。用户手动上滑阅读时暂停跟随，滑回底部自动恢复。 */
const thinkingPinned = new Map() // messageId -> 是否贴底（默认贴底）

function thinkingEl(id) {
  const root = messagesRef.value
  if (!root) return null
  return root.querySelector(`[data-thinking-id="${id}"]`)
}

function onThinkingScroll(id, event) {
  const el = event.target
  if (!el) return
  const gap = el.scrollHeight - el.scrollTop - el.clientHeight
  if (gap < 24) thinkingPinned.set(id, true)
  else if (gap > 120) thinkingPinned.set(id, false)
}

function scrollThinking(id) {
  if (thinkingPinned.get(id) === false) return
  nextTick(() => {
    const el = thinkingEl(id)
    if (!el) return
    el.scrollTop = el.scrollHeight
  })
}

function resetThinking(id) {
  thinkingPinned.delete(id)
  nextTick(() => {
    const el = thinkingEl(id)
    if (el) el.scrollTop = 0
  })
}

/** 展开/收起思考过程：流式中的展开跟随最新文字，已结束的展开从头看起 */
function toggleThinking(m) {
  m.thinkingOpen = !m.thinkingOpen
  if (!m.thinkingOpen) return
  nextTick(() => {
    const el = thinkingEl(m.id)
    if (!el) return
    if (m.streaming) {
      thinkingPinned.set(m.id, true)
      el.scrollTop = el.scrollHeight
    } else {
      el.scrollTop = 0
    }
  })
}

/* ---------------- 工具 / MCP / 技能 ---------------- */

function openPanel(tab) {
  activeTab.value = tab
  panelOpen.value = true
}

async function loadTools() {
  try {
    const res = await apiAgentTools()
    tools.value = (res.tools || []).map((t) => (typeof t === 'string' ? { name: t, description: '' } : t))
    mcpServers.value = res.mcpServers || []
  } catch (e) {
    /* 忽略 */
  }
}

async function loadSkills() {
  try {
    const res = await apiAgentSkills()
    skills.value = res.skills || []
  } catch (e) {
    /* 忽略 */
  }
}

async function addMcp() {
  if (!mcpForm.name.trim()) {
    ElMessage.warning('请填写名称')
    return
  }
  const payload = { name: mcpForm.name.trim(), transport: mcpForm.transport }
  if (mcpForm.transport === 'stdio') {
    if (!mcpForm.command.trim()) {
      ElMessage.warning('请填写启动命令')
      return
    }
    payload.command = mcpForm.command.trim()
    payload.args = mcpForm.argsText.split(/\s+/).filter(Boolean)
  } else {
    if (!mcpForm.url.trim()) {
      ElMessage.warning('请填写 URL')
      return
    }
    payload.url = mcpForm.url.trim()
  }

  mcpAdding.value = true
  try {
    const res = await apiAgentAddMcp(payload)
    if (res.success) {
      ElMessage.success(res.message || '已添加')
      showMcpDialog.value = false
      Object.assign(mcpForm, { name: '', transport: 'stdio', command: '', argsText: '', url: '' })
      await Promise.all([loadTools(), loadSkills()])
      loadSessions()
    } else {
      ElMessage.error(res.message || '添加失败')
    }
  } catch (e) {
    ElMessage.error(e.message || '添加失败')
  } finally {
    mcpAdding.value = false
  }
}

async function removeMcp(name) {
  try {
    await ElMessageBox.confirm(`确定移除 MCP 服务器「${name}」吗？`, '移除', { type: 'warning' })
    const res = await apiAgentRemoveMcp(name)
    if (res.success) {
      ElMessage.success('已移除')
      loadTools()
    } else {
      ElMessage.error(res.message || '移除失败')
    }
  } catch (e) {
    /* 取消 */
  }
}
</script>

<style scoped>
.agent-page {
  display: flex;
  height: 100%;
  background: var(--rag-bg);
  overflow: hidden;
}

/* ==================== 会话栏 ==================== */
.agent-sidebar {
  width: 252px;
  flex-shrink: 0;
  background: #fff;
  border-right: 1px solid var(--rag-border);
  display: flex;
  flex-direction: column;
}
.side-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 18px 16px 14px;
}
.side-brand { display: flex; align-items: center; gap: 10px; min-width: 0; }
.brand-mark {
  width: 34px; height: 34px; border-radius: 10px; flex-shrink: 0;
  display: flex; align-items: center; justify-content: center;
  background: linear-gradient(135deg, #409eff, #7c6cff);
  color: #fff; font-size: 18px;
  box-shadow: 0 4px 12px rgba(64, 158, 255, 0.28);
}
.brand-text { min-width: 0; }
.brand-title { font-size: 15px; font-weight: 700; color: #1f2d3d; line-height: 1.2; }
.brand-sub { font-size: 11px; color: #a8abb2; margin-top: 2px; }
.new-btn { color: var(--rag-primary); border-color: #d9ecff; background: #ecf5ff; }
.new-btn:hover { background: var(--rag-primary); color: #fff; border-color: var(--rag-primary); }

.session-list { flex: 1; overflow-y: auto; padding: 4px 8px 8px; }
.session-item {
  position: relative;
  display: flex; align-items: center; gap: 9px;
  padding: 9px 10px; border-radius: 10px; cursor: pointer;
  margin-bottom: 2px; transition: background 0.15s;
}
.session-item:hover { background: #f5f7fa; }
.session-item.active { background: #eaf3ff; }
.session-icon { font-size: 15px; color: #b1b3b8; flex-shrink: 0; }
.session-item.active .session-icon { color: var(--rag-primary); }
.session-info { flex: 1; min-width: 0; }
.session-title {
  font-size: 13px; font-weight: 500; color: #303133;
  white-space: nowrap; overflow: hidden; text-overflow: ellipsis;
  padding-right: 16px;
}
.session-meta { font-size: 11px; color: #b1b3b8; margin-top: 3px; }
.session-more {
  position: absolute; right: 6px; top: 8px;
  width: 24px; height: 24px; border: none; border-radius: 6px;
  background: transparent; color: #a8abb2; cursor: pointer;
  display: flex; align-items: center; justify-content: center;
  opacity: 0; transition: opacity 0.15s, background 0.15s;
}
.session-item:hover .session-more,
.session-item.active .session-more { opacity: 1; }
.session-more:hover { background: #e6f0ff; color: var(--rag-primary); }
.side-empty {
  padding: 28px 16px; text-align: center;
  font-size: 12px; color: #c0c4cc; line-height: 1.9;
}
.session-loading {
  height: 100%; display: flex; align-items: center; justify-content: center;
  gap: 8px; font-size: 13px; color: #909399;
}
.side-foot {
  display: flex; gap: 4px; padding: 10px 10px 12px;
  border-top: 1px solid var(--rag-border);
}
.foot-btn {
  flex: 1; display: flex; flex-direction: column; align-items: center; gap: 3px;
  padding: 7px 2px; border: none; border-radius: 9px; background: transparent;
  color: #909399; font-size: 11px; cursor: pointer; transition: all 0.15s;
}
.foot-btn .el-icon { font-size: 16px; }
.foot-btn em { font-style: normal; font-size: 10px; color: #c0c4cc; }
.foot-btn:hover { background: #f5f7fa; color: var(--rag-primary); }
.foot-btn.active { background: #eaf3ff; color: var(--rag-primary); }
.foot-btn.active em { color: var(--rag-primary); }

/* ==================== 主区 ==================== */
.agent-main { flex: 1; min-width: 0; display: flex; flex-direction: column; position: relative; }
.agent-header {
  flex-shrink: 0; height: 62px; padding: 0 20px;
  background: #fff; border-bottom: 1px solid var(--rag-border);
  display: flex; align-items: center; justify-content: space-between; gap: 16px;
}
.header-left { display: flex; align-items: center; gap: 11px; min-width: 0; }
.agent-avatar {
  width: 36px; height: 36px; border-radius: 11px; flex-shrink: 0;
  display: flex; align-items: center; justify-content: center;
  background: linear-gradient(135deg, #409eff, #7c6cff);
  color: #fff; font-size: 18px;
}
.agent-id { min-width: 0; }
.agent-name {
  font-size: 15px; font-weight: 600; color: #1f2d3d;
  display: flex; align-items: center; gap: 8px;
}
.agent-badge {
  font-size: 10px; font-weight: 500; color: #7c6cff;
  background: #f0eeff; border-radius: 20px; padding: 1px 8px;
}
.agent-desc {
  font-size: 12px; color: #909399; margin-top: 2px;
  white-space: nowrap; overflow: hidden; text-overflow: ellipsis;
}
.header-right { display: flex; align-items: center; gap: 12px; flex-shrink: 0; }
.status {
  display: inline-flex; align-items: center; gap: 6px;
  font-size: 12px; color: #67c23a;
}
.status i {
  width: 7px; height: 7px; border-radius: 50%; background: currentColor;
  box-shadow: 0 0 0 3px rgba(103, 194, 58, 0.12);
}
.status.busy { color: #e6a23c; }
.status.busy i { animation: pulse 1.2s infinite; }
@keyframes pulse {
  0%, 100% { box-shadow: 0 0 0 0 rgba(230, 162, 60, 0.45); }
  50% { box-shadow: 0 0 0 5px rgba(230, 162, 60, 0); }
}
.icon-btn {
  width: 30px; height: 30px; border: none; border-radius: 8px;
  background: transparent; color: #909399; cursor: pointer;
  display: inline-flex; align-items: center; justify-content: center;
  transition: background 0.15s, color 0.15s;
}
.icon-btn:hover { background: #f2f3f5; color: var(--rag-primary); }
.icon-btn.danger:hover { background: #fef0f0; color: #f56c6c; }

/* 消息区 */
.agent-messages { flex: 1; overflow-y: auto; padding: 26px 20px 8px; }
.messages-inner { max-width: 900px; margin: 0 auto; }
.msg-row { display: flex; gap: 12px; align-items: flex-start; margin-bottom: 26px; }
.msg-row.user { flex-direction: row-reverse; }
.msg-avatar {
  width: 34px; height: 34px; border-radius: 10px; flex-shrink: 0;
  display: flex; align-items: center; justify-content: center;
  background: linear-gradient(135deg, #409eff, #7c6cff);
  color: #fff; font-size: 17px;
}
.msg-row.user .msg-avatar {
  background: linear-gradient(135deg, #409eff, #66b1ff);
}
.msg-body { max-width: min(780px, calc(100% - 56px)); min-width: 0; }
.msg-head {
  display: flex; align-items: center; gap: 8px;
  margin: 0 0 6px 2px; font-size: 12px; color: #909399;
}
.msg-row.user .msg-head { flex-direction: row-reverse; }
.msg-author { font-weight: 600; color: #606266; }
.msg-time { color: #c0c4cc; font-size: 11px; }

.bubble {
  background: #fff; border: 1px solid var(--rag-border);
  border-radius: 4px 14px 14px 14px; padding: 13px 16px;
  font-size: 14px; line-height: 1.75; color: #303133;
  word-break: break-word; box-shadow: 0 2px 10px rgba(0, 0, 0, 0.03);
}
.msg-row.user .bubble {
  background: linear-gradient(135deg, #409eff, #66b1ff);
  border-color: transparent; color: #fff;
  border-radius: 14px 4px 14px 14px;
  white-space: pre-wrap;
}
.typing { display: flex; gap: 5px; align-items: center; height: 22px; }
.typing span {
  width: 7px; height: 7px; border-radius: 50%; background: #c8d3e0;
  animation: typing 1.2s infinite ease-in-out;
}
.typing span:nth-child(2) { animation-delay: 0.15s; }
.typing span:nth-child(3) { animation-delay: 0.3s; }
@keyframes typing {
  0%, 60%, 100% { transform: translateY(0); opacity: 0.55; }
  30% { transform: translateY(-5px); opacity: 1; }
}
.caret {
  display: inline-block; width: 2px; height: 14px; margin-left: 2px;
  background: var(--rag-primary); vertical-align: text-bottom;
  animation: blink 1s steps(2) infinite;
}
@keyframes blink { 50% { opacity: 0; } }

/* 思考 */
.thinking-box {
  background: #f8f9fc; border: 1px dashed #dde3ee;
  border-radius: 4px 12px 12px 12px; margin-bottom: 8px; overflow: hidden;
}
.thinking-head {
  width: 100%; display: flex; align-items: center; gap: 6px;
  padding: 8px 12px; border: none; background: transparent; cursor: pointer;
  font-size: 12px; color: #8a94a6; text-align: left;
}
.thinking-head:hover { color: var(--rag-primary); }
.thinking-icon { font-size: 13px; }
.thinking-text {
  padding: 0 12px 10px; font-size: 13px; line-height: 1.7;
  color: #77808f; white-space: pre-wrap; word-break: break-word;
  max-height: 260px; overflow-y: auto; overscroll-behavior: contain;
  scrollbar-width: thin; scrollbar-color: #d3dae6 transparent;
}
.thinking-text::-webkit-scrollbar { width: 6px; }
.thinking-text::-webkit-scrollbar-thumb { background: #d3dae6; border-radius: 3px; }
.thinking-text::-webkit-scrollbar-thumb:hover { background: #bcc6d6; }
.thinking-text::-webkit-scrollbar-track { background: transparent; }
.chev { margin-left: auto; transition: transform 0.2s; transform: rotate(-90deg); flex-shrink: 0; }
.chev.open { transform: rotate(0deg); }

/* 工具步骤 */
.steps {
  background: #fbfcff; border: 1px solid #e7edf7;
  border-radius: 4px 12px 12px 12px; margin-bottom: 8px; overflow: hidden;
}
.steps-head {
  width: 100%; display: flex; align-items: center; gap: 8px;
  padding: 9px 12px; border: none; background: transparent; cursor: pointer;
  font-size: 12px; color: #5c6b82; text-align: left;
}
.steps-head:hover { background: #f3f7ff; }
.steps-pulse {
  width: 8px; height: 8px; border-radius: 50%;
  background: #67c23a; box-shadow: 0 0 0 3px rgba(103, 194, 58, 0.14);
  flex-shrink: 0;
}
.steps-pulse.running {
  background: #e6a23c; box-shadow: 0 0 0 3px rgba(230, 162, 60, 0.16);
  animation: pulse 1.2s infinite;
}
.steps-title { font-weight: 500; }
.steps-body { padding: 0 8px 8px; }
.step {
  border-radius: 9px; background: #fff; border: 1px solid #eef2f9;
  margin-bottom: 5px; overflow: hidden;
}
.step:last-child { margin-bottom: 0; }
.step-head {
  display: flex; align-items: center; gap: 8px;
  padding: 7px 10px; cursor: pointer; font-size: 12px;
}
.step-head:hover { background: #f8faff; }
.step-dot {
  width: 6px; height: 6px; border-radius: 50%; background: #909399; flex-shrink: 0;
}
.state-running .step-dot { background: #e6a23c; animation: pulse 1.2s infinite; }
.state-success .step-dot { background: #67c23a; }
.state-error .step-dot,
.state-denied .step-dot { background: #f56c6c; }
.step-name {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px; color: #3b4a60; background: #f2f5fa;
  padding: 1px 6px; border-radius: 5px;
}
.step-state { font-size: 11px; color: #a8abb2; }
.state-running .step-state { color: #e6a23c; }
.state-success .step-state { color: #67c23a; }
.state-error .step-state { color: #f56c6c; }
.step-time { font-size: 11px; color: #c0c4cc; }
.step-detail { padding: 0 10px 9px; }
.step-block { margin-top: 6px; }
.step-label {
  display: inline-block; font-size: 11px; color: #9aa4b2;
  margin-bottom: 3px;
}
.step-detail pre {
  margin: 0; padding: 8px 10px; max-height: 220px; overflow: auto;
  background: #f7f9fc; border: 1px solid #eef2f9; border-radius: 7px;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 11.5px; line-height: 1.6; color: #4a5568;
  white-space: pre-wrap; word-break: break-all;
}
.step-empty { font-size: 11.5px; color: #b6bdc9; }

/* 提示 / 错误 / 操作 */
.notice {
  display: flex; align-items: center; gap: 6px; margin-top: 8px;
  padding: 7px 11px; border-radius: 8px;
  background: #fdf6ec; color: #b88230; font-size: 12px;
}
.msg-error {
  display: flex; align-items: flex-start; gap: 6px; margin-top: 8px;
  padding: 8px 11px; border-radius: 8px;
  background: #fef0f0; color: #d9534f; font-size: 12.5px; line-height: 1.6;
}
.msg-actions { display: flex; align-items: center; gap: 4px; margin-top: 8px; }
.act {
  display: inline-flex; align-items: center; gap: 4px;
  padding: 3px 8px; border: none; border-radius: 6px;
  background: transparent; color: #909399; font-size: 12px; cursor: pointer;
  transition: background 0.15s, color 0.15s;
}
.act:hover { background: #f2f3f5; color: var(--rag-primary); }
.act-time { font-size: 11px; color: #c0c4cc; margin-left: 4px; }

/* 空状态 */
.empty-state {
  height: 100%; max-width: 720px; margin: 0 auto;
  display: flex; flex-direction: column; align-items: center; justify-content: center;
  text-align: center; padding-bottom: 30px;
}
.empty-logo {
  width: 58px; height: 58px; border-radius: 18px;
  display: flex; align-items: center; justify-content: center;
  background: linear-gradient(135deg, #409eff, #7c6cff);
  color: #fff; font-size: 28px; margin-bottom: 18px;
  box-shadow: 0 10px 26px rgba(88, 120, 255, 0.28);
}
.empty-state h2 { margin: 0 0 8px; font-size: 21px; font-weight: 600; color: #1f2d3d; }
.empty-state > p { margin: 0; font-size: 13px; color: #909399; }
.suggestions {
  display: grid; grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px; width: 100%; margin-top: 26px;
}
.suggestion {
  display: flex; align-items: flex-start; gap: 10px; text-align: left;
  padding: 13px 14px; border: 1px solid var(--rag-border); border-radius: 12px;
  background: #fff; cursor: pointer;
  transition: border-color 0.15s, box-shadow 0.15s, transform 0.15s;
}
.suggestion:hover {
  border-color: #b9d9ff; box-shadow: 0 6px 18px rgba(64, 158, 255, 0.12);
  transform: translateY(-1px);
}
.suggestion-icon {
  width: 30px; height: 30px; border-radius: 9px; flex-shrink: 0;
  display: flex; align-items: center; justify-content: center;
  background: #eff5ff; color: var(--rag-primary); font-size: 16px;
}
.suggestion-text { display: flex; flex-direction: column; gap: 3px; min-width: 0; }
.suggestion-text strong { font-size: 13px; font-weight: 600; color: #303133; }
.suggestion-text em { font-style: normal; font-size: 11.5px; color: #a0a6b1; }

/* 回到最新 */
.to-bottom {
  position: absolute; left: 50%; bottom: 132px; transform: translateX(-50%);
  width: 34px; height: 34px; border-radius: 50%;
  border: 1px solid var(--rag-border); background: #fff;
  color: #606266; cursor: pointer; display: flex; align-items: center; justify-content: center;
  box-shadow: 0 6px 16px rgba(0, 0, 0, 0.1); z-index: 3;
  transition: color 0.15s, border-color 0.15s;
}
.to-bottom:hover { color: var(--rag-primary); border-color: #b9d9ff; }

/* 输入区 */
.composer { flex-shrink: 0; padding: 10px 20px 16px; }
.composer-inner { max-width: 900px; margin: 0 auto; }
.composer-box {
  background: #fff; border: 1px solid var(--rag-border);
  border-radius: 14px; padding: 8px 10px 8px 12px;
  box-shadow: 0 4px 16px rgba(0, 0, 0, 0.04);
  transition: border-color 0.15s, box-shadow 0.15s;
}
.composer-box.focus { border-color: #a6cfff; box-shadow: 0 6px 20px rgba(64, 158, 255, 0.14); }
.composer-box :deep(.el-textarea__inner) {
  border: none; box-shadow: none; padding: 4px 2px;
  font-size: 14px; line-height: 1.7; background: transparent;
}
.composer-foot {
  display: flex; align-items: center; justify-content: space-between;
  gap: 10px; margin-top: 4px;
}
.composer-hint { font-size: 11.5px; color: #b1b3b8; }
.send-btn { width: 34px; height: 34px; }
.send-btn.stop { background: #f56c6c; border-color: #f56c6c; color: #fff; }
.send-btn.stop:hover { background: #f78989; border-color: #f78989; }

/* ==================== 能力面板 ==================== */
.agent-panel {
  width: 316px; flex-shrink: 0; background: #fff;
  border-left: 1px solid var(--rag-border);
  display: flex; flex-direction: column;
}
.panel-head {
  height: 62px; flex-shrink: 0; padding: 0 14px 0 18px;
  display: flex; align-items: center; justify-content: space-between;
  border-bottom: 1px solid var(--rag-border);
  font-size: 14px; font-weight: 600; color: #303133;
}
.panel-tabs {
  display: flex; gap: 4px; padding: 10px 12px;
  border-bottom: 1px solid var(--rag-border);
}
.panel-tab {
  flex: 1; padding: 7px 0; border: none; border-radius: 8px;
  background: transparent; color: #909399; font-size: 12.5px; cursor: pointer;
  display: inline-flex; align-items: center; justify-content: center; gap: 5px;
  transition: background 0.15s, color 0.15s;
}
.panel-tab em {
  font-style: normal; font-size: 10.5px; padding: 0 5px;
  border-radius: 20px; background: #f0f2f5; color: #909399;
}
.panel-tab:hover { background: #f5f7fa; }
.panel-tab.active { background: #eaf3ff; color: var(--rag-primary); font-weight: 600; }
.panel-tab.active em { background: #d9ecff; color: var(--rag-primary); }
.panel-body { flex: 1; overflow-y: auto; padding: 14px; }
.panel-tip {
  margin: 0 0 12px; font-size: 11.5px; line-height: 1.7;
  color: #9aa4b2; background: #f7f9fc; border-radius: 8px; padding: 8px 10px;
}
.panel-btn { width: 100%; margin-bottom: 12px; }
.panel-empty { padding: 22px 0; text-align: center; font-size: 12px; color: #c0c4cc; }

.tool-card {
  border: 1px solid #eef2f9; border-radius: 10px; padding: 10px 12px;
  margin-bottom: 8px; background: #fcfdff;
}
.tool-name {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px; color: #3b6fd4; background: #eff5ff;
  padding: 1px 6px; border-radius: 5px;
}
.tool-desc { margin: 7px 0 0; font-size: 12px; line-height: 1.65; color: #6b7280; }
.tool-source { display: inline-block; margin-top: 6px; font-size: 10.5px; color: #b6bdc9; }

.mcp-card {
  display: flex; align-items: center; justify-content: space-between;
  border: 1px solid #eef2f9; border-radius: 10px;
  padding: 10px 10px 10px 12px; margin-bottom: 8px;
}
.mcp-main { display: flex; align-items: center; gap: 10px; min-width: 0; }
.mcp-dot {
  width: 8px; height: 8px; border-radius: 50%; background: #67c23a;
  box-shadow: 0 0 0 3px rgba(103, 194, 58, 0.14); flex-shrink: 0;
}
.mcp-name { font-size: 13px; font-weight: 500; color: #303133; }
.mcp-meta { font-size: 11px; color: #a8abb2; margin-top: 2px; }

.skill-card {
  border: 1px solid #eef2f9; border-radius: 10px; padding: 10px 12px;
  margin-bottom: 8px; background: #fcfdff;
}
.skill-name { font-size: 13px; font-weight: 600; color: #303133; }
.skill-desc { margin: 5px 0 0; font-size: 11.5px; line-height: 1.6; color: #6b7280; }
.skill-file {
  display: inline-block; margin-top: 6px; font-size: 10.5px;
  color: #a8abb2; font-family: ui-monospace, Menlo, Consolas, monospace;
}

.panel-enter-active, .panel-leave-active { transition: width 0.22s ease, opacity 0.18s ease; }
.panel-enter-from, .panel-leave-to { width: 0; opacity: 0; }

/* ==================== Markdown ==================== */
.markdown-body :deep(.md-p) { margin: 0 0 10px; }
.markdown-body :deep(.md-p:last-child) { margin-bottom: 0; }
.markdown-body :deep(.md-h) {
  margin: 16px 0 8px; font-weight: 600; line-height: 1.4; color: #1f2d3d;
}
.markdown-body :deep(.md-h:first-child) { margin-top: 0; }
.markdown-body :deep(.md-h1) { font-size: 19px; }
.markdown-body :deep(.md-h2) { font-size: 17px; }
.markdown-body :deep(.md-h3) { font-size: 15px; }
.markdown-body :deep(.md-h4),
.markdown-body :deep(.md-h5),
.markdown-body :deep(.md-h6) { font-size: 14px; }
.markdown-body :deep(.md-list) { margin: 6px 0 10px; padding-left: 20px; }
.markdown-body :deep(.md-li) { margin: 3px 0; line-height: 1.7; }
.markdown-body :deep(.md-quote) {
  margin: 8px 0; padding: 6px 12px;
  border-left: 3px solid #d9e6f7; background: #f8fbff;
  color: #6b7280; font-size: 13px;
}
.markdown-body :deep(.md-hr) { border: none; border-top: 1px solid #eef2f9; margin: 14px 0; }
.markdown-body :deep(.md-link) { color: #3b82f6; text-decoration: none; border-bottom: 1px solid rgba(59, 130, 246, 0.3); }
.markdown-body :deep(.md-link:hover) { border-bottom-color: #3b82f6; }
.markdown-body :deep(.md-inline-code) {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12.5px; background: #f2f5fa; color: #c7254e;
  padding: 1px 5px; border-radius: 5px;
}
.markdown-body :deep(.md-code) {
  margin: 10px 0; border: 1px solid #e7ecf5;
  border-radius: 10px; overflow: hidden; background: #f8fafd;
}
.markdown-body :deep(.md-code-head) {
  display: flex; align-items: center; justify-content: space-between;
  padding: 6px 10px; background: #f1f5fb; border-bottom: 1px solid #e7ecf5;
}
.markdown-body :deep(.md-code-lang) {
  font-size: 11px; color: #8a94a6; text-transform: uppercase;
  letter-spacing: 0.4px;
}
.markdown-body :deep(.md-copy) {
  border: none; background: transparent; color: #8a94a6;
  font-size: 11px; cursor: pointer; padding: 2px 6px; border-radius: 5px;
}
.markdown-body :deep(.md-copy:hover) { background: #e6eefb; color: #3b6fd4; }
.markdown-body :deep(.md-pre) {
  margin: 0; padding: 11px 13px; overflow-x: auto;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12.5px; line-height: 1.65; color: #33415c;
}
.markdown-body :deep(.md-pre code) { background: none; padding: 0; color: inherit; }
.markdown-body :deep(.md-table-wrap) { margin: 10px 0; overflow-x: auto; }
.markdown-body :deep(.md-table) {
  border-collapse: collapse; width: 100%; font-size: 13px;
}
.markdown-body :deep(.md-table th),
.markdown-body :deep(.md-table td) {
  border: 1px solid #e7ecf5; padding: 6px 10px; text-align: left;
}
.markdown-body :deep(.md-table th) { background: #f6f9ff; font-weight: 600; }
.markdown-body :deep(.md-table tr:nth-child(even) td) { background: #fbfcfe; }

/* ==================== 响应式 ==================== */
@media (max-width: 1280px) {
  .agent-panel {
    position: absolute; right: 0; top: 0; bottom: 0; z-index: 20;
    box-shadow: -8px 0 24px rgba(0, 0, 0, 0.08);
  }
}
@media (max-width: 900px) {
  .agent-sidebar { width: 210px; }
  .suggestions { grid-template-columns: 1fr; }
  .agent-desc { display: none; }
}
@media (max-width: 720px) {
  .agent-sidebar { display: none; }
  .agent-header { height: 56px; padding: 0 12px; }
  .agent-messages { padding: 16px 12px 8px; }
  .composer { padding: 8px 12px 12px; }
  .msg-body { max-width: calc(100% - 46px); }
}
</style>
