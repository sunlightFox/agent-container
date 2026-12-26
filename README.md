# agent-container

手机容器式 Agent App：自带 Agent 的容器，控制容器内所有 App 自动化，不靠识屏。

- 打开像手机桌面，初始只有 Agent 图标，装入的 App 才加图标
- Agent 为完整多会话 App（Koog harness），用户在 App 内配置 LLM API
- 容器取全部权限：控件树、任意页面、数据目录、Intent/Provider、虚拟权限授予
- 远程控制通道（令牌认证）

代码在 `dev` 分支迭代，`main` 为稳定版。
