# DecimalBatteryXposed

一个面向小米 MIUI / 澎湃 OS SystemUI 的轻量 LSPosed 模块，在状态栏显示可配置的小数电量，例如 `38.7%`。

> 小数值是估算值：模块以系统整数 SOC 为锚点，并结合 `charge_counter` 在当前 1% 区间内插值。它不是小米公开的原生小数 SOC。

## v2.1.0 修复内容

- 新增小米状态栏类 `com.android.systemui.MiuiBatteryMeterView` 及多个 HyperOS 候选路径。
- 同时 Hook 候选类及其 SystemUI 父类，避免更新方法定义在父类时漏掉。
- 增加低频 `TextView.onAttachedToWindow()` 目标发现：即使字段名被混淆，也能按资源名和父视图识别电量 TextView。
- 找到目标后注册轻量 `TextWatcher`，SystemUI 覆盖文字时会重新应用小数。
- 后台每两秒更新一次传感器缓存，并主动刷新已注册目标；旧版只更新缓存、没有主动刷新视图。
- 兼容回退 `TextView#setText()` 仍默认关闭，只有手动开启并重启 SystemUI 后才安装。
- 新增明确的 `[DBX 2.1.0]` LSPosed 持久日志。
- 应用内日志页新增运行诊断、配置文件权限检查和一键重启 SystemUI。

## 安全设计

- Hook 回调不读取 sysfs、不读取配置文件，也不执行 Root 命令。
- sysfs 和偏好设置读取全部位于单一低优先级后台线程。
- 常规更新只对已经确认的电量 TextView 投递 UI 任务，并且文字不变时不调用 `setText()`。
- 低频发现只 Hook TextView 的附着事件，不是持续扫描 View 树。
- 高频 `TextView#setText()` 回退默认关闭。
- 60 秒内连续出现 3 次异常，或 3 次超过 50 ms 的 Hook 回调，会触发熔断；当前 SystemUI 进程内停止修改并保留系统原始行为。
- 所有 Hook 和日志调用均由 `try/catch` 包裹，异常不会继续抛给 SystemUI。

## 安装

1. 从 GitHub Actions 下载 `DecimalBattery-v2.1-debug.apk`。
2. 正常安装 APK；从旧版升级时保持相同签名。
3. 在 LSPosed 中启用“小数电量”。
4. 作用域只勾选用户 0 下的 `系统界面 / com.android.systemui`。
5. 打开模块应用保存一次设置。
6. 点击应用中的“重启 SystemUI”，或者重启手机。
7. 在系统设置中启用状态栏电量百分比，建议选择电池图标外显示。

## GitHub Actions 触发规则

普通分支推送不会构建。仅以下情况触发：

- Actions 页面手动运行 `Build APK`；
- 推送到名称中包含 `dev` 的分支，例如 `dev`、`feature-dev`、`feature/dev-test`；
- 推送 `v*` 或 `build-*` 标签，例如 `v2.1.0`、`build-test-01`。

标签构建会自动创建 GitHub Release。

```bash
git tag v2.1.0
git push origin v2.1.0
```

## 本地构建

安装 JDK 17 和 Gradle 8.9 后执行：

```bash
gradle :app:assembleDebug
```

APK 输出：

```text
app/build/outputs/apk/debug/app-debug.apk
```

## 排错

应用内点击“刷新日志”，应至少看到：

```text
DecimalBattery [DBX 2.1.0] entry loaded
DecimalBattery [DBX 2.1.0] candidate class found: com.android.systemui.MiuiBatteryMeterView
DecimalBattery [DBX 2.1.0] hooks ready
```

如果完全没有 `entry loaded`：

- 模块没有在 LSPosed 启用；
- 作用域没有勾选用户 0 下的 SystemUI；
- 安装新 APK 后没有重启 SystemUI；
- 使用了不同签名覆盖失败，实际运行的仍是旧 APK。

如果出现 `hooks ready` 但没有 `target registered`：

1. 确认系统已开启状态栏电量百分比；
2. 尝试展开控制中心再收起；
3. 在应用里开启“TextView 兼容回退 Hook”；
4. 重启 SystemUI 后再次读取日志。

小米日志中的 `PackageSettings: Missing permission state`、`CloudUpdater` 和 `PermissionUtil` 通常只是系统权限管理器扫描新安装包，不是本模块 Hook 成功或失败的日志。真正的模块日志以 `DecimalBattery` 或 `[DBX` 开头。

## License

MIT
