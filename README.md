# RAG Bot v2 —— 多用户企业知识库问答系统

基于 **Spring Boot 3.5.16 + Spring AI 1.1.8 + PostgreSQL(pgvector) + Vue 3 / Element Plus** 的完整 RAG 系统。相比 v1，v2 补齐了**多用户认证、按用户维度的多模型配置、知识库层级、问答历史、两类文档（文本/QA）与切片管理**。

> 本次重构按需求**丢弃了旧数据并重建全部表结构**（`backend/src/main/resources/db/schema.sql`）。

---

## 0. 版本与栈

| 组件 | 版本 | 说明 |
|------|------|------|
| Spring Boot | 3.5.16 | 你要求的 3.x 系列 |
| Spring AI | 1.1.8 | 兼容 Boot 3.x 的最新稳定线（2.x 需 Boot 4） |
| Java | 21 | - |
| PostgreSQL / pgvector | 实测 18.7，兼容 15+ | HNSW 索引需 pgvector ≥ 0.5 |
| Vue / Vite / Element Plus | 3.5 / 6 / 2.9 | Composition API + `<script setup>` |
| JWT | jjwt 0.12.6 | 无状态认证 |
| JavaMail | Spring Boot Mail Starter | 密码重置邮件 |
| AgentScope | Harness 2.0.4 | Agent 智能体运行时（工具编排 / 记忆 / 压缩 / Plan Mode） |

---

## 1. 核心能力（v2 新增）

1. **认证体系**：默认管理员 `admin/admin`，**首次登录强制改密**；其他用户需注册（用户名 + 邮箱 + 密码）；邮箱用于**忘记密码重置**（SMTP 发信，未配置时链接打印到后端日志）。
2. **按用户维度的模型配置**：生成模型（CHAT）与向量模型（EMBEDDING）**完全分离**，各自可设 URL / API Key / 模型名；**无向量模型不能创建知识库、不能上传文件**。管理员首次启动时自动把配置文件默认模型入库，之后页面修改即存库。
3. **知识库层级**：用户可建多个知识库，每个库**必须绑定一个向量模型**，并可配分块策略/大小/重叠。
4. **两类文档**：
   - **文本文件**（txt/md/doc/docx/pdf）：Tika 解析 → 可配置分块策略（固定长度带重叠 / 语义段落句子）。
   - **QA 文件**（csv/tsv）：每行「问题,答案」= 1 个 QA 切片；提供模板下载。
   - 一个知识库内 **TEXT 与 QA 切片互斥**（不允许混用）。
5. **切片管理**：文档列表的切片数可点击跳转；支持**手动创建** TEXT / QA 切片、编辑、删除。
6. **问答历史**：左侧会话列表，点开历史**继续多轮对话**；每个会话绑定知识库。
7. **知识库绑定召回**：问答与检索**必须先选知识库**，只用该库的数据召回；引用片段支持**跳转到知识库对应切片**并高亮。
8. **Agent 智能体**：基于 AgentScope Harness 的自主执行体，能自己决定调用工具（RAG 检索 / 联网搜索 / 抓网页 / 读写文件 / 跑 Python / 执行命令 / MCP），页面上能看到**思考过程、每一次工具调用的参数与结果**，会话历史落盘可重开续聊。详见第 7 节。

---

## 2. 系统架构图

```mermaid
flowchart TB
    subgraph FE[前端 Vue 3]
        Login[登录/注册/改密/找回密码]
        Chat[ChatView<br/>会话列表+知识库选择+流式问答]
        KB[KnowledgeView<br/>知识库/文档/切片]
        Model[ModelView<br/>CHAT/EMBEDDING 配置]
        Debug[DebugView<br/>检索调试]
        Agent[AgentView<br/>智能体：工具时间线+思考过程]
    end

    subgraph API[API 层 + Spring Security/JWT]
        Auth[AuthController]
        KBC[KnowledgeBaseController]
        DocC[DocumentControllerV2]
        ModelC[ModelController]
        ChatC[ChatControllerV2<br/>SSE]
        AgentC[AgentController<br/>SSE + 会话存档]
    end

    subgraph SVC[服务层]
        MRF[ModelClientFactory<br/>按配置动态构建模型客户端]
        Ing[IngestionWorkerV2<br/>解析→分块→向量化]
        Retr[RetrievalServiceV2<br/>向量+BM25+RRF]
        Rag[RagServiceV2<br/>Prompt+流式生成+引用]
        Ag[AgentScopeEngine<br/>HarnessAgent + Toolkit]
    end

    subgraph DB[PostgreSQL + pgvector]
        Users[users / ai_models]
        KBDB[knowledge_bases / documents]
        Chunks["chunks vector(1024) + tsvector"]
        Sessions[chat_sessions / chat_messages]
    end

    LLM[OpenAI 兼容 LLM / Embedding<br/>每个用户可不同服务商]

    Login --> Auth --> Users
    Model --> ModelC --> MRF
    KB --> KBC --> KBDB
    KB --> DocC --> Ing --> Chunks
    Chat --> ChatC --> Retr --> Chunks
    ChatC --> Rag --> LLM
    Retr --> MRF --> LLM
    MRF --> Users
    Debug --> ChatC
    Agent --> AgentC --> Ag --> LLM
    Ag --> Retr
```

---

## 3. 数据库设计（完整 DDL 见 `backend/src/main/resources/db/schema.sql`）

| 表 | 用途 | 关键字段 |
|----|------|---------|
| `users` | 用户 | username/email/password_hash/role/must_change_password |
| `password_reset_tokens` | 密码重置令牌 | token(SHA256)/expires_at/used |
| `app_settings` | 管理员默认配置存库 | key/value(jsonb) |
| `ai_models` | 用户模型配置 | user_id/model_type(CHAT\|EMBEDDING)/base_url/api_key/model_name/dimensions/is_default |
| `knowledge_bases` | 知识库 | user_id/embedding_model_id/chunk_strategy/size/overlap |
| `documents` | 文档 | knowledge_base_id/file_kind(TEXT\|QA)/status/chunk_count |
| `chunks` | 切片 | chunk_type(TEXT\|QA)/content/answer/embedding vector(1024)/content_tsv |
| `chat_sessions` | 问答会话 | user_id/knowledge_base_id/title |
| `chat_messages` | 会话消息 | session_id/role/content/citations(jsonb) |
| `query_cache` | 语义缓存 | kb_id/embedding/answer |

> [!NOTE] **为什么向量维度固定 1024？**
> pgvector 的 HNSW 索引要求列维度固定，不能每行不同。因此系统统一用 `vector(1024)`，所有用户绑定的向量模型必须输出 1024 维（模型配置保存时会校验）。更换维度需同步改所有 `vector(1024)` 并重建表。管理员/用户可换**不同服务商**的模型，只要维度一致。

> [!NOTE] **为什么每个用户每种模型只能有一个默认（局部唯一索引）？**
> `CREATE UNIQUE INDEX uq_ai_model_default ON ai_models(user_id, model_type) WHERE is_default` 保证「每个用户的每种类型恰好一个默认」，避免解析默认模型时出现歧义。

---

## 4. 关键设计决策

> [!NOTE] **动态模型客户端（ModelClientFactory）**
> v1 的 ChatClient/EmbeddingModel 由 application.yml 全局注入，无法按用户切换。v2 用 `OpenAiApi.builder().baseUrl(...).apiKey(...)` 在运行时按用户配置构建客户端，并以「配置指纹」为 key 做缓存；模型配置变更后清空缓存自动重建。这样两个用户可以各用不同厂商的模型。

> [!NOTE] **base-url 不要带 `/v1`**
> Spring AI 会自动拼接 `/v1/embeddings`、`/v1/chat/completions`。若 base-url 写成 `.../compatible-mode/v1`，实际请求会变成 `/v1/v1/embeddings` → 404。模型配置保存时会拒绝以 `/v1` 结尾的地址。

> [!NOTE] **BM25 中文分词**
> 标准 pgvector 镜像无中文分词插件，写入时把中文按二元切分（bigram）展开进 `search_text`，查询时同样处理，用 `to_tsquery('simple', OR 表达式)` 召回，无需 zhparser。SQL 用 `CROSS JOIN (SELECT to_tsquery('simple', ?) AS query) q` 显式命名列（直接写 `to_tsquery(...) q` 会导致 `q.query does not exist`）。

> [!NOTE] **多轮对话历史**
> 消息持久化在 `chat_messages`，续聊时用 `ChatSessionService.history()` 从库里重建最近 20 条作为 ChatClient 的 history，因此刷新页面/重开会话都能继续多轮。

---

## 5. 配置与启动

配置文件：`backend/src/main/resources/application.yml`；环境变量模板见 `.env.example`。

关键新增项：
- `security.jwt.secret` / `expiration-hours`：JWT 密钥与有效期（生产必须改）
- `security.default-admin.*`：默认管理员账号（首次登录强制改密）
- `spring.mail.*` + `security.reset-password-url`：密码重置邮件
- `OPENAI_BASE_URL` / `EMBEDDING_DIMENSIONS`：默认模型（admin 初始化入库）
- `agent.*`：智能体的工作区 / 状态 / 会话目录、迭代上限、压缩阈值（见 7.5）
- `TAVILY_API_KEY`：Agent 联网搜索密钥；不配回退 DuckDuckGo，配了但连续 3 次不通/额度耗尽也会降级到 DuckDuckGo（`agent.web-search.*` 可调，见 7.4）

启动：
```bash
cp .env.example .env      # 按需修改
docker compose up -d --build
# 前端 http://localhost:5173  后端 http://localhost:8090
```
首次用 `admin / admin` 登录 → 强制改密 → 到「模型配置」确认/修改模型 → 到「知识库管理」新建知识库（绑定向量模型）→ 上传文本或 QA 文件 → 到「智能问答」选择知识库提问 → 想让它自己搜网页/查库/写文件/跑代码，就到「Agent 智能体」直接提需求（可在右侧面板查看工具与 MCP）。

---

## 6. API 一览

| 模块 | 端点 |
|------|------|
| 认证 | `POST /api/auth/login` `/register` `/change-password` `/forgot-password` `/reset-password`，`GET /me` |
| 模型 | `GET/POST/PUT/DELETE /api/models`，`POST /{id}/default` `/{id}/test` |
| 知识库 | `GET/POST/PUT/DELETE /api/kb` |
| 文档 | `GET/POST/DELETE /api/kb/{kbId}/documents`，`POST /{docId}/reprocess` |
| 切片 | `GET/POST/PUT/DELETE /api/kb/{kbId}/documents/chunks` |
| 模板 | `GET /api/templates/qa` |
| 问答 | `POST /api/chat/stream`(SSE)，`POST /api/chat/retrieve`，`GET/POST/DELETE /api/chat/sessions` |
| 智能体 | `POST /api/agent/chat/stream`(SSE)，`GET/PATCH/DELETE /api/agent/sessions[/{id}]`，`GET /api/agent/tools` `/skills`，`POST /api/agent/mcp/add`，`DELETE /api/agent/mcp/{name}` |

SSE 事件：`references`（引用卡片）→ `delta`（逐 token）→ `done`（含 sessionId/耗时）/ `error`。

---

## 7. Agent 智能体（AgentScope Harness 2.0.4）

前端页面 `/agent`（`AgentView.vue`），后端 `/api/agent/**`。与第 6 节的「智能问答」是**两条独立链路**：智能问答走固定的 检索→拼 Prompt→生成；Agent 则把工具交给模型自己调度，能查知识库、搜网页、读写文件、跑代码、调 MCP，并支持多轮自主迭代（默认上限 30 轮）。

### 7.1 能力

1. **工具自主调用**：模型按需选择工具，循环执行直到给出答案或触达 `max-iters`。
2. **过程可见**：思考增量（thinking）、工具调用（名称/参数/结果/状态/耗时）都通过 SSE 实时推给前端，不再是长时间空白后突然冒出一整段。
3. **会话持久化**：每轮问答（含思考与工具步骤）落盘，左侧列表可重命名/删除，重开历史会话可继续。
4. **记忆与技能**：工作区内有长期记忆 `memory/*.md`；`agent-workspace/skills/` 下的 Markdown 技能会被扫描并注入。
5. **Plan Mode / 任务清单 / 元工具**：复杂任务先出计划再执行，可用内置任务清单跟踪进度。
6. **上下文压缩**：消息数超过阈值自动压缩（保留最近 N 条），避免长会话撑爆上下文。
7. **MCP 动态接入**：运行时添加 stdio / SSE / streamableHttp 的 MCP Server，工具即时可用（新增/删除会刷新缓存的 Agent 实例）。
8. **联网搜索**：配了 `TAVILY_API_KEY` 走 Tavily（带 AI 摘要），没配自动回退 DuckDuckGo HTML；配了但连续 3 次失败（超时、5xx、鉴权失败、额度用尽 429/432）同样降级到 DuckDuckGo，5 分钟后自动探测恢复。

### 7.2 结构

```mermaid
flowchart LR
    FE[AgentView.vue<br/>会话列表 + 工具时间线 + Markdown]
    C[AgentController<br/>SSE + 会话 CRUD]
    E[AgentScopeEngine<br/>事件映射 / LRU Agent 缓存]
    F[ToolKitFactory<br/>扫描 @Tool Bean + MCP]
    H[HarnessAgent<br/>Workspace + 记忆 + 压缩 + Plan]
    S[AgentSessionStore<br/>JSON 会话存档]
    K[AgentSkillService<br/>技能目录扫描]

    FE -- POST /chat/stream --> C --> E --> H
    H --> F
    C --> S
    C --> K
    FE -- GET/PATCH/DELETE /sessions --> C
```

| 类 | 职责 |
|----|------|
| `agent/controller/AgentController` | SSE 输出（具名事件 + ObjectMapper 序列化）、会话 CRUD、工具/技能/MCP 管理接口 |
| `agent/engine/AgentScopeEngine` | 构建 `HarnessAgent`、把 AgentScope 原生事件映射成统一事件、按 `userId:sessionId` 做 LRU 缓存（上限 `max-cached-agents`） |
| `agent/engine/ToolKitFactory` | 启动时扫描容器内所有带 `@Tool` 的 Bean 注册进 `Toolkit`，并合并 MCP 客户端 |
| `agent/session/AgentSessionStore` | 会话文件读写（原子写）、首句自动生成标题、重命名/删除 |
| `agent/skill/AgentSkillService` | 扫描 `skills-path` 下的 `*.md` 与 `<skill>/SKILL.md`，解析 front matter |
| `agent/tools/*` | 自研工具集（见 7.3），全部走 Spring 配置，能读到 `.env` |

### 7.3 内置工具

| 工具名 | 作用 |
|--------|------|
| `rag_query` / `list_knowledge_bases` | 直接调用 `RetrievalServiceV2` / `KnowledgeBaseService` 检索与列举，**按当前登录用户过滤**（等价于「知识库管理」里能看到的那批） |
| `web_search` | 联网搜索（Tavily，缺 Key 或连续 3 次失败后降级 DuckDuckGo） |
| `web_fetch`（别名 `fetch_webpage`） | 抓取 URL 正文（去标签、限长） |
| `read_file` / `write_file` / `list_directory` / `search_files` / `delete_file` | 工作区文件读写与检索 |
| `run_python` / `run_ipython` | 沙箱执行 Python，返回 stdout+stderr |
| `run_command` | 本地 shell 命令（受超时限制） |
| `get_current_time` / `calculate` / `base64_encode` / `base64_decode` / `hash_text` | 时间、计算、编解码、哈希等小工具 |

> [!WARNING] `run_command` 与文件工具直接操作宿主机，属于**高危能力**。生产部署建议只对可信用户开放，或改为容器内执行。

> [!IMPORTANT] **RAG 工具带用户态，不是单例 Bean**
> `rag_query` / `list_knowledge_bases` 早先通过 HttpClient 自调 `/api/kb` 与 `/api/kb/{id}/search`，但前者在 `anyRequest().authenticated()` 之后（内部请求无 JWT → 401），后者根本不存在（→ 404），所以永远拿不到知识库。现在改为直接调用 `KnowledgeBaseService.list(userId)` 与 `RetrievalServiceV2.retrieve()`，`userId` 在构建 agent 时由 `ToolKitFactory.createToolkit(userId)` 注入，权限边界与「知识库管理」页面完全一致。

### 7.4 SSE 协议

`POST /api/agent/chat/stream`，请求体 `{ "message": "...", "sessionId": "可选，不传则新建" }`：

| 事件 | data | 说明 |
|------|------|------|
| `start` | `{sessionId}` | 流开始，回传会话 ID |
| `thinking` | `{content}` | 思考增量 |
| `delta` | `{content}` | 正文增量 |
| `tool_call` | `{id,name}` | 开始调用工具 |
| `tool_args` | `{id,content}` | 参数增量（流式 JSON） |
| `tool_result` | `{id,content}` | 工具返回增量 |
| `tool_end` | `{id,state,elapsedMs}` | 调用结束、状态与耗时 |
| `notice` | `{content}` | 提示（如触达最大轮次） |
| `done` | `{sessionId,title,elapsedMs}` | 正常结束 |
| `error` | `{message}` | 失败 |

> [!NOTE] **回答不再重复两遍**
> AgentScope 既会推 `TextBlockDeltaEvent`（逐字增量），也会在 `AgentResultEvent` 里给完整结果。引擎用 `textStreamed` 标记判断：已经流式输出过正文就不再补发完整结果。

### 7.5 配置

`application.yml`：

```yaml
agent:
  workspace-path: ./agent-workspace      # 工作区：文件沙箱 + memory + skills
  state-store-path: ./agent-state        # AgentScope 运行时状态（模型上下文）
  sessions-path: ./agent-sessions        # 前端会话列表读的存档
  skills-path: ./agent-workspace/skills
  max-iters: 30                          # 单轮最多迭代次数
  max-cached-agents: 50                  # Agent 实例 LRU 上限
  compaction-trigger-messages: 40        # 超过多少条消息触发压缩
  compaction-keep-messages: 15           # 压缩后保留最近多少条
  enable-plan-mode: true
  enable-meta-tool: true
  enable-task-list: true
  rag-backend-url: http://localhost:8090
```

`.env`：

```bash
TAVILY_API_KEY=tvly-xxx   # 不配则 web_search 回退 DuckDuckGo，配了但连续失败 3 次也会降级
```

> [!IMPORTANT] **`.env` 只进 Spring Environment，不进 `System.getenv()`**
> 项目用 `DotenvEnvironmentPostProcessor` 把 `.env` 解析成 PropertySource，因此 `@Value("${TAVILY_API_KEY:}")` 能读到，但 `System.getenv("TAVILY_API_KEY")` 读不到。Harness 内置的 `web_search` 正是用 `getenv`，会恒定报 `TAVILY_API_KEY is not set`，且会覆盖同名的自研工具。所以 `AgentScopeEngine` 显式调用 `.disableWebTools()`，web 能力统一由 `agent/tools/WebSearchTools`、`WebFetchTools` 提供（它们走 `@Value`）。

> [!NOTE] **Tavily 通道的降级规则**（`WebSearchTools`）
> - 计入失败的：连接/读取超时、DNS 或连接异常、HTTP 5xx、401/403（Key 失效）、429/432（限流或额度用尽）。
> - 不计入的：其他 4xx（属于请求参数问题，通道本身是通的）。
> - 连续失败达到 `agent.web-search.fail-threshold`（默认 3）后进入降级窗口，窗口内直接走 DuckDuckGo，不再白等 Tavily 的超时；触发降级的那一次请求会当场补一次 DuckDuckGo，避免这一轮没有结果。
> - 窗口时长 `agent.web-search.probe-interval-seconds`（默认 300 秒），到期后放一次请求探测；成功即恢复 Tavily 并清零计数，失败则重开窗口。
> - 任何一次成功都会清零「连续失败」计数，所以偶发抖动不会误降级。当前状态可从 `GET /api/agent/tools` 的 `webSearch.tavilySuspended` 看到。
> - `agent.web-search.tavily-url` / `duckduckgo-url` 可覆盖，便于指向自建代理或在测试里用本地桩。

### 7.6 会话与记忆存储

**全部是本地文件，没有进 PostgreSQL**：

| 层 | 路径 | 内容 |
|----|------|------|
| 业务会话存档 | `agent-sessions/{userId}/{sessionId}.json` | 标题、时间、`messages[]`（role/content/thinking/tools/at/error），前端列表与历史回放读它 |
| Agent 状态 | `agent-state/{userId}/{sessionId}/agent_state.json` | 模型上下文、Plan、待办，决定「它还记不记得上一轮」 |
| 工作区 | `agent-workspace/{userId}/` | `memory/*.md` 长期记忆、事件日志 `agents/*/sessions/*.jsonl`、文件沙箱 |

> [!WARNING] 三个目录都是**相对路径**，跟启动时的工作目录绑定（从 `backend/` 启动就落在 `backend/` 下）。Docker 部署需为它们挂卷，否则容器重建即丢；多实例部署时文件不共享，会话无法互通。删除会话只清理 `agent-sessions` 下的存档，`agent-state` 与工作区日志会残留，需要定期清理。

### 7.7 已知限制 / 待办

- ~~`agent/` 目录是早期独立模块，与 `backend/.../agent` 重复且已过时，建议删除。~~ 已删除：该模块的代码、`pom.xml` 与 `application.yml` 全部移除，Agent 能力只保留 `backend/.../agent` 一份实现（原独立服务的 `/tools/register`、`/mcp/list` 两个接口前端未使用，未迁回）。
- MCP Server 目前是运行时状态，重启后需重新添加（持久化可写入 `agent.mcp-servers`）。
- 会话存文件，暂不支持全文检索与跨设备同步；如要上库，建议只迁 `agent-sessions`（`agent_session` / `agent_message` 两张表），`agent-state` 保留为运行时缓存。

---

## 8. 最佳实践（沿用 v1）

- **Chunk**：默认 800 字符 / overlap 120，`chunk size < 上下文窗口 1/10`；语义分块优先，用评测集调参。
- **Embedding 选型**：中文优先中文强化模型（qwen/bge-m3），同一知识库内所有 chunk 与 query 必须同模型；换模型需全量重嵌。
- **Rerank**：可选 Cross-Encoder（`/v1/rerank` 兼容接口），失败自动降级为原融合结果。
- **语义缓存**：`rag.cache.enabled=true` 开启，按 kb 隔离，相似度 ≥0.97 命中。
- **评测指标**：Faithfulness（忠实度）、Answer Relevance、Context Recall、MRR/NDCG（检索质量）。

---

## 9. 验证状态

- 后端：`mvn -o compile` **BUILD SUCCESS**（83 个 Java 源文件，其中 `agent/` 包 13 个类）
- 前端：`npm run build` **通过**（14 个 Vue 文件，lazy-loaded 路由）
- 数据库：新 schema 已在实测环境（PostgreSQL 18.7）完整执行，10 张表创建成功；旧数据已按需求清空
- Agent：`AgentSessionStore` 写入 → 列表 → 追加 → 重命名 → 删除链路已单独跑通；`web_search` 的 Tavily Key 已实测可用（HTTP 200）
- 说明：本次为工程实现，未做浏览器端 E2E 交互测试；首次启动请按第 5 节流程走通一遍。
