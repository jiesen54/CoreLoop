# CoreLoop 安卓项目开工方案文档（Pre-Kickoff Design Plan）

> 生成时间：2026-12-20  
> 文档说明：本文档汇总了项目开工前双方全部需求讨论、技术选型结论与架构规范，作为 CoreLoop 开发、测试与后续迭代的基线方案。

---

## 一、 双方初始需求与讨论汇总

### 1.1 用户原始需求
- **项目名称**：`CoreLoop`（Android 应用）
- **UI 参考**：参考 **PocketPal**、**ChatterUI** 等本地大模型客户端的交互与参数设置体验。
- **双轨模型能力**：
  1. **本地离线模型**：支持导入本地 `.gguf` 格式模型文件，实现完全离线的端侧大模型推理与 AI 对话交互（主力验证目标：`gemma-4-E4B-it-Q4_0.gguf`）。
  2. **云端模型**：与本地模型独立分类，内置热门厂商与自定义节点预设，支持自定义 Base URL 和 API Key 接入。
- **工具能力**：
  1. 为本地/云端模型提供联网搜索、网页抓取、信息清洗汇总与汇报能力（**重点做免 Key 方案**，简洁保留可选 API Key 渠道）。
  2. 通过 **SAF（Storage Access Framework）** 引导用户授权指定项目文件夹，将其作为外部持久化数据库/工作区，赋予模型读写与循环优化策略的能力；同时**识别并拒绝危险的手机系统/根目录**（后续按需细化规则）。
- **核心关注点**：不同本地大小模型在工具调用（Tool Calling）时语法各不相同（如 Gemma 4 E4B），需要尽可能稳定兼容。
- **Loop 运行形态**：**两种形态均支持**，在设置中提供切换开关：
  1. 对话内按需多步自动循环（ReAct Agent Loop）；
  2. 后台定时/自主巡检与策略迭代循环（WorkManager + Foreground Service 通知与急停）。
- **工程纪律**：依赖版本选定后非必要不再升级；完成编码后执行本地单元测试并编译打包验证。

### 1.2 架构评估与最终采纳方案
| 讨论议题 | 评估要点 | 最终采纳方案 |
| :--- | :--- | :--- |
| 本地推理引擎 | 需支持 `arm64-v8a` 主流 GGUF 与 `gemma-4-E4B-it-Q4_0.gguf`（要求 2026 年 4 月后的 `llama.cpp`） | 接入 Maven Central 预编译 AAR：`dev.ffmpegkit-maintained:llama-android:0.1.1`（封装 `llama.cpp b9878`），无须 NDK 从头编译；抽象 `LlmEngine` 接口方便未来切换/升级 |
| 工具调用语法差异 | Gemma 4 使用原生特殊标签 `<|tool>declaration:...<tool|>` 与 `<|tool_call>call:...<|/tool_call>`；小模型易漏括号/参数类型错 | **三层统一工具引擎**（详见第三节） |
| 联网与抓取 | 手机端不宜跑无头浏览器；E4B 上下文有限，整页 HTML 会爆内存 | 免 Key 搜索（DuckDuckGo HTML/Lite + Wikipedia 搜索兜底）+ `OkHttp + Jsoup` 正文去噪/截断/分块摘要；保留 Tavily / Brave 可选 Key 接口 |
| 外部工作区授权 | 遵循 Android 作用域存储与最小权限原则 | **SAF (`OpenDocumentTree` + 持久化 URI 权限)** + **危险目录识别拒绝** + 路径沙盒 + 覆写前快照回滚 + 权限档位控制 |
| 密钥与数据存储 | 云端 API Key 不能明文落盘；对话与设置属于纯本地数据 | Room 持久化会话/消息/模型/日志/预设；DataStore 存应用与 Loop 设置；Android Keystore AES-GCM 加密存储云端 API Key |
| Loop 双形态 | 手机后台易被系统回收，长循环必须可控 | 设置页提供模式开关（对话内 ReAct / 后台自主巡检 / 两者开启），并配硬预算（最大步数、超时、联网上限、急停） |

---

## 二、 系统分层架构

```
app/src/main/java/com/example/
├── CoreLoopApp.kt                    // Application 容器（手动依赖注入 AppContainer）
├── MainActivity.kt                   // Edge-to-edge + 导航宿主 + 主题切换
├── data/
│   ├── local/
│   │   ├── CoreLoopDatabase.kt       // Room 数据库（Session / Message / LocalModel / CloudProvider / Persona / ToolLog / LoopRun）
│   │   ├── CoreLoopDaos.kt           // Flow + suspend DAO
│   │   ├── Entities.kt               // 数据库实体定义
│   │   ├── SettingsStore.kt          // DataStore Preferences（全局/模型/工具/Loop 设置）
│   │   └── KeystoreCrypto.kt         // Android Keystore AES-GCM 密钥加解密
│   ├── repository/
│   │   └── CoreLoopRepository.kt     // 统一仓库层（封装 DB / 密钥 / SAF 元信息）
│   └── workspace/
│       ├── WorkspacePathGuard.kt     // 危险目录识别与拒绝规则 + ../ 越权防护
│       └── SafWorkspaceManager.kt    // SAF 文档树初始化、读写、按行读取、局部替换 patch、检索、快照回滚
├── engine/
│   ├── LlmEngine.kt                  // 统一推理接口、ChatMessage、StreamEvent、GenerationConfig
│   ├── GgufMetadataReader.kt         // 轻量 GGUF 文件头解析（魔数、版本、架构检测、Gemma 4 识别、RAM 估算）
│   ├── LocalLlamaEngine.kt           // 封装 dev.ffmpegkit-maintained:llama-android（含架构/ABI 异常兜底）
│   ├── CloudOpenAiEngine.kt          // OkHttp SSE 流式 OpenAI Compatible 客户端（支持预设厂商 & 自定义 URL/Key）
│   └── tool/
│       ├── ToolModels.kt             // ToolDefinition、ToolCall、ToolResult、ToolDialect
│       ├── ToolCallAdapter.kt        // 三层统一工具引擎总控（路由/解析/校验/修复重试）
│       ├── PromptBuilder.kt          // Layer 1 原生模板（Gemma 4 / Qwen / Llama）+ Layer 2 统一 JSON 协议提示词
│       ├── DialectParsers.kt         // Layer 3 可插拔方言解析器（Gemma 4 Native / Qwen XML / JSON / ReAct）
│       └── ToolExecutor.kt           // 工具执行器（联网、抓取、工作区读写、时间/计算辅助）
├── tools/
│   ├── WebSearchService.kt           // 免 Key 搜索（DuckDuckGo HTML + Lite + Wikipedia）+ 可选 Tavily/Brave Key 搜索
│   └── WebFetchService.kt            // OkHttp + Jsoup 正文去噪提取、段落分块与防上下文溢出摘要截断
├── loop/
│   ├── AgentLoopRunner.kt            // 对话内多步 ReAct 循环引擎 + 预算与急停控制
│   ├── LoopScheduler.kt              // WorkManager 后台周期巡检调度器
│   └── AutonomousLoopWorker.kt       // 后台执行巡检、读取策略、联网汇总、写回报告与日志
└── ui/
    ├── theme/                        // CoreLoop 专属深/浅色板 + Space Grotesk / Inter / JetBrains Mono
    ├── components/                   // 聊天气泡、可折叠 Tool/Thinking 卡片、性能徽章、参数滑块等
    ├── screens/
    │   ├── ChatScreen.kt             // 对话主界面（参考 PocketPal：模型切换条、流式回复、TTFT/tok/s、工具卡片）
    │   ├── ModelsScreen.kt           // 双 Tab 模型中心（本地 GGUF 导入/预检/参数 vs 云端厂商预设/URL/Key）
    │   ├── WorkspaceScreen.kt        // SAF 授权、危险目录提示、标准目录浏览、快照回滚、工具日志
    │   ├── SettingsScreen.kt         // 参考 PocketPal/ChatterUI：推理参数、Loop 双模式开关、联网源、Pals 人设、主题
    │   └── LoopMonitorScreen.kt      // 巡检任务历史、策略迭代记录、手动触发/急停
    └── CoreLoopViewModel.kt          // 统一状态管理与 UI 事件调度
```

---

## 三、 三层统一工具引擎详细设计

为解决 **Gemma 4 E4B** 与其他本地模型工具调用语法不一致、量化模型偶发格式漂移的问题：

1. **Layer 1：原生模板与方言适配（Native Prompt / Chat Template Layer）**
   - 自动根据 GGUF 文件名/元数据识别模型方言：
     - **Gemma 4**：生成 `<|tool>declaration:name{...}<tool|>` 工具声明与 `<|tool_call>call:name{...}<|/tool_call>` 协议引导；
     - **Qwen / Hermes**：使用 `<tools>` 与 `<tool_call>{JSON}</tool_call>` 约定；
     - **Llama / DeepSeek / 通用**：使用标准 JSON Function Call 约定；
     - **云端 OpenAI Compatible**：直接透传标准 `tools` JSON Schema 字段，解析 `delta.tool_calls`。
2. **Layer 2：统一严格 JSON 协议（Strict JSON Envelope Fallback）**
   - 在设置中可选择「自动适配 / Gemma 4 原生 / 通用 JSON / 禁用工具」。
   - 当模板缺失或连续解析失败时自动降级到统一的 `{"tool_call": {"name": "...", "arguments": {...}}}` 约束格式，并为原生库保留 GBNF 语法字段接口。
3. **Layer 3：可插拔 Parser 注册表 + Schema 校验 + 自动重试（Self-Healing Layer）**
   - 按优先级依次尝试：`Gemma4NativeParser`（同时兼容 `<|/tool_call>` 与 `<tool_call|>` 闭合变体及无引号 key 参数）→ `XmlToolCallParser` → `JsonBlockParser` → `RawJsonObjectParser`。
   - 解析后校验必填参数与基础类型；若失败或参数缺失，不崩溃、不泄漏乱码到正文，而是构造结构化错误提示回填给模型，触发**最多 2 次自愈重试**。

---

## 四、 工作区 SAF 规范与危险目录防护

### 4.1 危险文件夹拒绝规则（`WorkspacePathGuard`）
用户在 SAF 选择目录后立即校验 `treeUri` 与解析后的相对路径，命中以下情形直接拒绝授权并提示原因：
1. 存储卷根目录（如 `primary:`、`primary:/`、`home:` 或无有效子路径）；
2. Android 系统与受保护目录：`Android`、`Android/data`、`Android/obb`、`Android/media`；
3. 高敏感系统/媒体根目录：`DCIM`、`Pictures`、`Movies`、`Music`、`Notifications`、`Alarms`、`Ringtones`、`Podcasts`、`Audiobooks`；
4. `Download` / `Downloads` 根目录本身（允许其下专用子目录如 `Download/CoreLoop`）；
5. `Documents` 根目录本身（允许其下专用子目录如 `Documents/CoreLoop`）；
6. 隐藏或系统命名目录（`.` 开头，如 `.android_secure`、`.Trash`、`system`、`data` 等）。

> 后续可按需在 `WorkspacePathGuard` 中调整白名单/黑名单策略或增加“用户自定义严格度”。

### 4.2 标准工作区目录骨架
首次授权合法目录后自动初始化：
- `memory/` — 长期记忆与用户偏好（Markdown）
- `knowledge/` — 联网抓取并提炼的知识卡片
- `strategies/` — 可循环迭代优化的策略规则文件
- `reports/` — 汇总汇报输出文档
- `logs/` — JSONL 工具调用与 Loop 轨迹日志
- `.coreloop_history/` — 覆写/删除前自动备份的历史快照

### 4.3 权限档位与工具集
- 权限档位：**只读** / **自动新建与追加** / **全权读写（删除需确认）**
- 原子工具：`list_dir`、`read_file`、`read_file_range`、`search_workspace`、`write_file`、`patch_file`、`delete_file`、`web_search`、`web_fetch`、`get_datetime`、`calculate`

---

## 五、 依赖基线与打包约束

为遵守「依赖非必要不动」原则，全部依赖固定版本：
- 沿用项目模板已有版本：AGP `9.1.1`、Kotlin `2.4.21`、Compose BOM `2026.06.01`、Room `2.7.0`、OkHttp `4.10.0`、Moshi `1.15.2`、DataStore `1.1.7`、Navigation Compose `2.8.9`、Robolectric `4.16.1`。
- 新增严格必需依赖（最小集）：
  - `dev.ffmpegkit-maintained:llama-android:0.1.1`（`llama.cpp b9878` 预编译 AAR）
  - `org.jsoup:jsoup:1.24.1`（HTML 去噪与免 Key 搜索解析）
  - `androidx.work:work-runtime-ktx:2.12.0`（后台 Loop 周期调度）
  - `androidx.documentfile:documentfile:1.1.0`（SAF 目录操作）
- 测试与打包：通过 Robolectric 本地 JVM 测试覆盖核心逻辑（危险目录拦截、三层工具解析、GGUF 文件头解析、计算与分块工具），并通过 `compile_applet` 完成 Debug 构建验证。

---

## 六、 已知环境说明与后续真机验证清单

- 当前云端构建环境无实体 ARM64 手机与模拟器 ADB，因此无法在容器内实际加载 2.5GB+ 的 `gemma-4-E4B-it-Q4_0.gguf` 进行推理压测。
- 导出 APK 到真机（建议 **8GB～12GB RAM 以上 `arm64-v8a` 设备**）后，建议重点核验：
  1. 导入 `gemma-4-E4B-it-Q4_0.gguf` 后的预检识别（架构/量化/RAM 估算）与流式推理速度（tok/s）；
  2. 原生 Gemma 4 `<|tool_call>` 解析卡片展示及自动重试成功率；
  3. 免 Key 搜索（DuckDuckGo HTML / Wikipedia）在不同网络环境下的连通性（若受网络限制可在设置中一键切到 Tavily/Brave Key 通道）；
  4. SAF 危险目录拦截及 `patch_file` / 快照回滚在目标机型文件管理器下的表现。
