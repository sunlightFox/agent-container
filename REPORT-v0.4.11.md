# v0.4.11 报告（Chrome 爬虫 skill + 克隆引用 + 外观跟随/勾选多选）

基线 v0.4.10（deliverables-v051）。本版只交最终，未经物理机复测项如实标注。

## 1. Chrome 爬虫 skill（第 13 目标）

- 新增 `BrowserSkill` 纯逻辑 + Chrome 专属适配（适配表第 7 条）+ 内置技能「浏览器爬虫」。
- 通用动作目录：`open_url / web_search / extract / snapshot / scroll / back /
  forward / reload / tabs / click_link / fill_form / download / find`，不写死单站。
- 打开网址判定：深链接限定目标包打开 → 轮询 snapshot 分类
  （WELCOME/SIGNIN/NTP/WEB/ERROR/PERMISSION/DOWNLOAD/MENU/TAB_SWITCHER）
  → omnibox 域名吻合为打开证据；欢迎页自动点不登录跳过（Use without an
  account/不使用账号/No thanks/不用了/Skip/跳过），禁止自动点
  Sign in/登录/Turn on sync/开启同步，最多 3 轮；错误页如实失败。
- 搜索：google/bing/duckduckgo/baidu 拼 URL 同判定；网址判定区分域名/IP/localhost/搜索词。
- 提取：标题/meta 描述/h1–h3/链接锚文本+href（相对链接绝对化、去重、
  过滤 `#`/`javascript:`/`data:`）/正文（剥 script/style），结构化输出带来源；
  抓取失败降级控件树提取。
- 本地命令：`/浏览器 <网址或搜索词>`、`/提取 [网址]`、`/前进`、`/刷新`。
- 专属适配覆盖（写明）：Chrome omnibox/工具栏/菜单/标签切换的 id 与
  contentDescription 候选、欢迎/登录墙中英特征、下载/权限弹窗特征。
  通用控件树不到之处：网页内容合成器自绘、不在原生控件树、非 WebView
  无 innerText——正文/链接走宿主公开抓取并标注来源，JS 渲染/登录态/
  反爬可能与 Chrome 所见不同，不冒充 Chrome DOM；不绕登录/验证码/风控。

## 2. 克隆引用真机包不复制（取消自动镜像全部）

- 此前：引擎 FLAG_SYSTEM 本就不复制 APK，但应用层 `saveGuestCopy`
  额外复制一份到 `files/guests/<pkg>.apk`。现克隆走 `installCloneRef`：
  引用宿主 `sourceDir`/`splitSourceDirs` 全部路径，静态读宿主不保存副本，
  旧副本删除；结果文案与日志写明引用路径与 split 数（无副本证据）。
- 勾选多选才克隆：桌面与 Agent 两处克隆对话框改多选，已在容器预勾并标注，
  只装新勾选的；未选不进；未勾选提示「未克隆任何 App」。
  初始桌面只有 Agent（常驻），不自动镜像手机全部 App。文件装入不变。
- 独立数据：guest 数据目录与宿主隔离；从容器移除只删容器数据+引用记录，
  绝不删宿主包（卸载路径已改 `removeGuestLocal`，不再删 apkFileFor 路径）。
- 宿主更新同步：`syncCloneRefs` 在桌面刷新/启动前核对
  versionCode/lastUpdateTime/sourceDir，变化则刷新引用重装、数据不动、日志记录。
- 宿主卸载失效：包不存在/路径消失 → `HOST_GONE`「宿主已卸载 ∅」角标，
  启动如实报失效不硬启，容器数据保留；宿主重装后自动清角标（需重新克隆刷新引用）。
- split 全引用不行回退复制：任一 split 缺失/不可读 → 回退复制装入 base，
  结果与引用记录标注原因与不可读 split 路径，split 内容可能缺失。
  已知限制：引擎组件解析只读 base manifest，split 内组件/资源依赖
  applicationInfo.splitSourceDirs 引用，代码 split 场景待真机验证。

## 3. 外观跟随本机

- 壁纸：WallpaperManager 取本机壁纸，回桌面（onResume）刷新；拿不到降级渐变。
- 深浅色：uiMode night 跟随，遮罩/Dock/搜索栏/文字配色切换（DesktopLook 纯逻辑）。
- 图标网格：列数按屏宽 dp（<480→4，480+→5，720+→6）。
- Dock：用户布局持久化，配色随深浅色；搜索栏过滤容器内应用（名称/包名）。
- 状态/导航栏：透明 + 布局延伸，图标明暗随配色；手势条保留。
- Agent 常驻桌面第一位，搜索过滤不影响其常驻（渲染恒加）。

## 4. 构建与证据（本环境实测）

- 单测 376/376 PASS，0 FAIL：AgentCore 30、AppAdapters 45、GuestHeal 21、
  Harness 55、Remote 52、V047 32、V048 32、V049 23、V050 26、V051 60
  （含 BrowserSkill 45 + CloneRef 11 + DesktopLook 4）。KoogSmoke 本次未跑
  （需 Koog classpath；Koog 代码未改，dex 审计见下）。
- Gradle `:app:assembleDebug --offline` BUILD SUCCESSFUL（70 tasks）；
  本环境 Java TCP 被拦，须 GRADLE_OPTS 与 gradle.properties jvmargs 对齐
  避免 fork daemon + `-I../nofork.init.gradle`。
- APK：13,861,443 B，SHA-256
  `de9867fcd3f4452735aff102258babad8d0075950b49d0255e540b31099674e8`；
  badging versionCode 15 / 0.4.11 / minSdk 26 / targetSdk 28；
  证书 SHA-256 `14b1fcc3…739ee` 与 v0.4.10 一致可覆盖；730 条目、23 dex；
  四架构 `libblackbox.so`（arm64/armeabi-v7a/x86/x86_64）齐；
  dex 审计 Koog referenced-not-defined 0，BrowserSkill/CloneRef/DesktopLook 在 dex 内。
- 源码 zip 957 文件，无 keystore/jks；签名环境变量化（AGENT_KEYSTORE 等）。

## 5. 物理机验证清单（待复测，未冒充已通）

外观/勾选：
- [ ] 物理机壁纸显示为本机壁纸；换壁纸回桌面即更新
- [ ] 系统深色开/关：桌面遮罩/Dock/搜索栏/状态栏配色跟随
- [ ] 网格列数、Dock、搜索栏过滤、状态/导航栏观感
- [ ] 初始桌面只有 Agent，未勾选 App 不出现
- [ ] 勾选 2–3 个克隆：只进所选；未选不出现；重复打开对话框已在容器标注

克隆引用/隔离/同步：
- [ ] 克隆后容器 files/guests/ 无该包 APK 副本（无副本证据）；日志含引用路径/split 数
- [ ] 勾选引用启动：snapshot 控件正常；容器内登录/数据与手机原 App 互不影响（隔离）
- [ ] split 应用（如 Chrome）克隆启动与功能完整性
- [ ] 宿主 App 更新后回桌面：引用自动同步、容器数据保留、版本后缀更新
- [ ] 宿主 App 卸载：∅ 角标、启动报失效、容器数据保留；重装后重新克隆恢复
- [ ] 从容器移除：只删容器数据，手机原 App 不受影响
- [ ] split 不可读场景回退复制标注（构造困难，可只核代码路径）

Chrome 爬虫：
- [ ] Chrome 勾选克隆装入、启动、欢迎页不登录跳过
- [ ] `/浏览器 example.com` 打开判定（omnibox 域名证据）
- [ ] `/浏览器 搜索词` 搜索结果页判定
- [ ] `/提取` 标题/正文/链接 href 结构化与来源标注；点链接跳转
- [ ] 滚动/返回/前进/刷新/标签切换/表单填写/下载确认/定位（find）
- [ ] 错误网址如实报 ERROR_PAGE；登录墙不自动登录

回归：12 App 装入/UI/snapshot/远程、淘宝搜索闭环、主进程无 ANR（v0.4.10 五项）。
