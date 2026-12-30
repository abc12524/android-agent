# Changelog

## Unreleased

- 设置页 UI 终端化：与主界面/侧边栏统一为浅色终端风格（等宽字体、LocalTerminalPalette 配色、1dp 细描边面板、终端顶栏/表单/开关/按钮/标签/弹窗），设置项与自动保存逻辑不变
- 流式输出优化（解决「刷新一大段 / 停顿很久」）：
  - `ChatViewModel.sendMessage` 重新启用流式引擎 `engine.sendMessageStream`（此前为「休眠代码」，
    实际走非流式 `engine.sendMessage`，整段回复才一次性出现）
  - 流式发布节拍 + 打字机平滑：onDelta 只在 IO 线程追回缓冲，主线程每 40ms 发布一次快照，
    并且每次只多露出少量字符（`nextShown` 自适应追赶，落后过多时按比例加速），
    不再每个 token 触发整页重组，也不会整块蹦出
  - 流式 SSE 专用 OkHttp 客户端读超时 120s → 300s（思考模型长时间无字节不再被误判超时）
  - `ChatEngine.sendMessageStream` 新增 `onRoundStart` / `onRoundCommitted` 回调：
    轮开始与回合落库后清空流式缓冲，多轮不串接、工具执行期间不重复展示
  - 工具执行期间占位提示：`runningTool()` 从未得结果的 tool_call 推断当前工具名（Shell / Python / SSH / Script…），
    流式占位区显示「正在执行 xxx… 12s」并每秒计时，不再只是「正在思考…」
  - 记忆抓取/提交（`captureRound` / `commitTurn`）改为后台串行执行，不再拖在回合结束前（去掉「字已出完但还在思考」）
  - 流式推理文本只展示尾部若干行（`streamingTailLines`），并去掉流式区域 `animateContentSize` 动画
- 修复工具调用轮报 `JsonNull`（`UnsupportedOperationException: JsonNull`）：非流式 `chat()` 响应解析
  改为空值安全取值（`optStr` / `optInt` / `optObj` / `optArr`），工具调用轮的 assistant 消息里
  `content: null`、`reasoning_content: null`、`function` 缺字段等不再因 `.asString` 崩溃；
  `listModels` / 上传文件 / 流式 chunk / 余额查询同步加固
- 修复缓存命中统计：usage 解析统一为 `parseUsage`，兼容原生 `prompt_cache_hit_tokens` /
  `prompt_cache_miss_tokens` 与 OpenAI 标准 `prompt_tokens_details.cached_tokens`
  （miss = prompt - cached）；会话累计取「会话总计」与「消息累加」的较大值，修复命中/未命中恒为 0
- 底部状态栏改展示缓存命中率与模型名（去掉与用量卡重复的上下文水位条和 ↑/↓ token）；
  用量卡模型名展示完整模型（`modelName`），空值回退模型家族
- UI 细节优化：ok/warn 语义色调深到 700 档（白底对比度 ≥4.5:1），占位符与次要文案统一用 muted，
  `faint` 仅保留给装饰图形；用户气泡改为 accent 同色系浅青底 + 描边并去阴影
- 底部状态栏改为紧凑排版：上下文水位条 + 百分比 + k/M 缩写 token，窄屏不再整行被省略号截断；
  顶栏加 1dp 分隔线、生成中状态点呼吸；错误提示改为终端红框条
- 输入区发送键常驻（不可用时置灰，避免布局跳动），放大 `+`/发送/详情/展开/取消等点击热区；
  抽屉收起时不再组合内容，底部设置入口加分隔线；代码块/表格圆角统一到 AppRadii，diff 加描边
- 修复固定浅色主题下导航栏图标未强制深色（系统深色模式时图标发白不可见）
- 修复多轮对话前缀缓存命中率低（<50%）：
  - 非流式 `chat()` 不再把 `reasoning_content` 塞进 `ChatMessage.name` 回传，改为仅本地字段
    `@Transient reasoningContent`；回写上下文的 assistant 消息与从 DB 重建的 `toApiMessage()`
    完全一致，不再每轮在上一轮首条 assistant 处断前缀（同时不再把思维链当 `name` 重复发送）
  - 带图用户消息重建历史时按 `imageFileId` 还原 text + file parts，不再退化成纯文本
  - `MessageDao` 消息排序加 `id` 兜底（`ORDER BY timestamp ASC, id ASC`），同毫秒写入顺序不再抖动
  - 硬水位裁剪超长工具结果后同步回写 DB（`updateToolResultContent`），避免下一轮重建未裁剪历史导致前缀抖动
  - 思考熔断提示「请不要过度思考」改为落库 `inject_user` 重放，不再在下一轮历史里消失
- `system_tool.python` 内部兼容（工具 schema/usage 不变）：`mode` 缺省默认 `code`；
  `cmd` / `command` / `exec` / `execute` / `run` / `eval` / `python` / `py` 等别名同样按 `code` 执行；
  `code` 参数缺失时兼容 `cmd` / `command` / `source` / `content`；带 code 类参数的未知 mode 也按 `code` 执行

- 去除深色主题：应用固定浅色终端配色（移除深色色板与系统明暗切换），状态栏图标恒为深色
- 恢复用户消息气泡：右对齐、自适应宽度浅蓝底圆角气泡（#E8EEFC），图片与 Markdown 文本内嵌
- 优化工具参数/结果展示：参数为 pretty JSON 并按「参数」「结果」分区展示，两区各自超过 20 行时截断并
  提示「… 还有 N 行（点击展开）」，点击原地展开/收起；详情弹层展示完整参数与结果；旧聊天工具卡片同步
- 精简工具 schema 描述：压缩 7 个工具的 description、参数 description 与子工具 usage/manifest 提示，
  去掉重复与动态路径，保持工具名、参数结构、枚举与行为不变
- 新增原生工具 `ask_user`（静态 schema，原生参数）：支持单问题 `question` + `options`、多问题
  `questions` 数组（同层最多 12 个、整棵树最多 40 个、分支 `next` 最多 4 层、每问题最多 20 个选项）、
  `answer` / `answers` 回填答案不弹 UI；App 内以终端风格弹窗展示（header / 问题正文 / 选项与
  `description` / 默认项标记 / 自定义输入 / 取消返回 `cancelled`）
- SYSTEM_PROMPT 增加静态指引：需要选择或补充信息时调用 `ask_user`，todo/摘要用 `work_state`，上下文过长用 `compress_context`
- 本地确定性摘要兜底压缩改为落库固定：写 `summary_versions` 新版本（`source=local`）、把 `<history>`
  落库为 `inject_user` 并更新会话固定摘要版本，再注入 `<context_auto_compressed>` 告警；下一轮从 DB
  重建历史不再丢失压缩效果
- 工具集扩展为 6 个大工具：新增 `work_state`（`todo_list` / `todo_add` / `todo_update` /
  `summary_get` / `summary_edit`，todo 短编号 `#N`、乐观锁 `base_version`、不可变摘要版本）与
  `compress_context`（交接摘要保存并请求压缩当前上下文）；`skill_hub` 新增 `update` 子工具
- 最大工具调用轮次支持 `0` = 不限制（不注入轮次上限告警；思考熔断仍只触发一次）
- 上下文压缩：以最近一次 API 响应 `promptTokens + completionTokens` 估算水位，软提醒
  `<context_budget>`（阈值/重复步长可配）、硬水位先裁剪超长工具结果再注入
  `<context_hard_watermark>`，模型未配合时本地确定性摘要兜底一次；压缩重建保留
  `system` + `<history>` 摘要 + 最近完整消息单元，不拆 `tool_calls` 与 tool 结果，
  固定摘要落库并支持重开恢复；todo 变更后自动落库 `<todo version="N">` 快照块
- 大工具输出落盘：超限完整原文写入 `filesDir/tool_outputs/<UTC日期>/cmd_<hash>.txt`，
  返回截断结果 + sed 提示，JSON 结果附 `overflow_path`，自动清理超期日期目录
- AGENT.md 每会话注入一次（`<agent_md>` 块，标签转义/截断），设置页新增编辑区
- skill_hub 安装写 `.hub.json`（version / repo / branch / 文件 blob SHA），`update` 仅下载
  SHA 变化或本地改动的文件并保留本地 `config.json`、继承标记
- 设置页新增「上下文压缩」「工具输出落盘」「AGENT.md」配置分组；聊天界面状态暴露
  `contextUsed` / `contextLimit`
- Room v8：新增 `todo_items`、`summary_versions` 表，`sessions` 新增
  `todoVersion` / `pinnedSummaryVersion` / `pinnedSummaryMessageId` / `summaryVersion`

- CI 拆分为两套互不干扰的工作流：GitHub（`.github/workflows/android-build.yml`，官方源，
  `1.1.<GitHub run_number>`，发布 GitHub Release，仍是客户端更新通道）与
  Gitea（`.gitea/workflows/build.yml`，腾讯 Gradle 发行包 + 阿里云 Maven 镜像，
  `1.1.<Gitea run_number>`，发布 Gitea Release）
- Gitea 发版对齐 GitHub 格式：tag `v1.1.<n>`、正式版（非 prerelease）、
  产物 `android-agent_v1.1.<n>.apk`，发布说明取最近提交；API 调用改为失败即退出 +
  上传后回读校验，不再静默失败

- 聊天消息与工具结果支持媒体展示：Markdown 图片、`[image:路径]`、`[audio:路径]` 与音频链接；
  图片支持 http/data/file/应用沙盒路径，音频内联播放（点击才播放）
- skill 注册取消扁平单文件布局：只识别文件夹式 `skills/<名>/skill.py`；`skills/<名>.py` 不再注册（runner、扫描、删除逻辑同步收紧）
- 移除内置 `script` 技能：技能不再随应用打包，统一从 skill 仓库安装，便于独立更新；旧版本已部署到设备上的副本不会自动删除，可在「设置 → Skill 仓库」手动删除
- 工具集精简为 4 个大工具；`system_tool` 保留 `shell` / `python` / `ssh`，SSH 恢复为原生 JSch 并合并 SCP
  （`params.action=exec|upload|download`）；`wait` / `objstore` / `ov` 改由 skill 提供
- 移除 `phone_tool` 的 `sensor` 子工具（原 `get_sensor_data`）：传感器读取统一由 `sensor` skill
  走 libandroid.so 完成，可枚举全部传感器、按名称读值，不再受固定 9 种类型与白名单限制
- OpenViking 改为内构自动记忆：`ov_recall_question` / `ov_recall_step` / `ov_commit` 三个开关；
  同一会话强制去重，按历史重建、换会话清空
- 注入消息统一 role=`inject_user`（skill 名单 / OV 召回），默认不在 UI 展示；
  设置「显示注入信息」可在历史会话查看
- 每轮上下文注入合并为单条 `<system-reminder>`：`user_turn`（第 N 轮）→ skill 名单 →
  OV 召回（`<available_openviking>`）→ `user_tips`；设置新增「用户提示」`user_tips`
  （每会话注入一次）
- 工具轮耗尽提示改为 `<user_warning>` 并入库重放；OV 召回去掉边界说明，标记改为 `## 相关记忆`
- 移除设置中的系统提示词配置，固定为内置提示（android-agent 应用助手、可读写
  `/data/user/0/com.androidagent/files/`、中文回答）；每次请求统一置顶，历史旧 system 消息忽略
- 工具 schema 改为完全静态（移除 skill 名单与仓库地址），保护前缀缓存
- Room v7：新增 `sessions.ovSessionId`，用于恢复 OV session
- 新增 `skill_hub` 工具：从远程技能仓库（GitHub / Gitea）查看 / 下载 / 卸载 skill（list / install / remove）
- 新增 `disable` / `enable` 子工具；「设置 → Skill 仓库」可直接列出已安装 skill、开关启用状态（对 LLM 隐藏）、删除，并从远程仓库拉取列表手动下载
- `remove` 直接删除技能文件（卸载）；仅需临时隐藏时用 `disable`（保留文件，可 `enable` 恢复）
- 远程技能安装到 `skills/<名>/` 后自动注册；同名技能为覆盖安装（保留本地 `config.json`）
- 设置新增「Skill 仓库」页：可配置远程仓库（owner/repo）与分支（默认 `abc12524/shell-skills@main`）
- skill_hub 支持 **Gitea** 源：新增类型（`github`/`gitea`，留空按 Gitea 基址自动推断）、Gitea 基址与私有仓库访问令牌配置

## v1.0.0 (2024-xx-xx)

- 初始版本
- AI 对话功能（DeepSeek API + Function Calling）
- 百度搜索/百科查询
- OpenViking 外置记忆系统
- GPS 定位获取
- 传感器数据读取（陀螺仪、加速度计、磁力计等）
- Shell 命令执行
- 系统信息查询
- 聊天记录持久化（Room 数据库）
- 设置页面（API Key 配置）
