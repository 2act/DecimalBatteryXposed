# Changelog

## 3.1.1

- 修复 GitHub Actions 中 `de.robv.android.xposed` 全部类缺失导致的 Java 编译失败。
- 移除错误的第三方 AAR 依赖，改用仓库内 `compileOnly` Xposed API 82 声明 JAR。
- 增加 CI 检查，确保 Xposed API 类不会被打包进 APK。

## 3.1.1

- 修复 HyperOS `PhoneWindow.getInsetsController()` 启动空指针。
- 为状态栏、显示挖孔和导航栏加入 Insets 安全区。
- 重写界面文案和顶部布局。
- 增加应用进程 LSPosed 自检，推荐作用域包含本应用与 SystemUI。
- 新增 ContentProvider + 显式广播双状态通道。
- 移除广播接收端不可靠的发送方 UID 硬拦截。
- 使用 `AndroidAppHelper.currentApplication()` 与 Application 回调多路径获取 SystemUI Context。
- 增加电池刷新方法安全动态扫描。
- Xposed API 编译依赖迁移到 Maven Central。
- Gradle 8.9 下载增加三源回退和超时。

## 3.0.1

- 修复旧设置类型与启动恢复页问题。

## 3.0.0

- 增加 MIUIX 风格控制中心、SystemUI 诊断、电量曲线和小米 Hook 适配。
