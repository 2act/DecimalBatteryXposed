# DecimalBatteryXposed

面向小米 / HyperOS 的轻量 LSPosed 状态栏小数电量模块。

## v3.3.0 修复内容
- 作用域只保留 `com.android.systemui`，模块状态完全以 SystemUI 心跳为准。
- 新增自建小数显示目标：命中 BatteryMeterView 后向容器插入模块自己的 TextView，绕开小米图标内部绘制的整数。
- 目标测试按钮仍保留，事件日志可区分系统原有目标和 `synthetic-overlay` 自建目标。
- SystemUI 配置重载间隔降到 2 秒，方便调试开关快速生效。


- 修复 HyperOS 上启动时 `PhoneWindow.getInsetsController()` 空指针崩溃。
- 使用系统栏 Insets 安全区，标题和内容不再顶到状态栏、挖孔或灵动岛区域。
- 重写界面文案，采用正式、简洁的产品化表述。
- 模块状态以 SystemUI 心跳为准，不再要求把模块 App 自身加入作用域。
- SystemUI 状态通过 ContentProvider 与显式广播双通道回传，规避部分 HyperOS 广播发送方 UID 识别异常。
- 继续精确适配 `com.android.systemui.statusbar.views.MiuiBatteryMeterView#updateAll$1`。
- 自动扫描 BatteryMeterView 层级中与 battery/percent 更新有关的方法，增强系统更新后的兼容性。
- GitHub Actions 的 Gradle 下载加入官方双源与腾讯镜像回退，每个源均设置连接和总超时。
- Xposed 编译 API 改为 Maven Central 依赖，不再依赖不稳定的旧 Xposed Maven 仓库。

## LSPosed 作用域

v3.3.0 只需要勾选用户 0 的系统界面作用域：

```text
系统界面
com.android.systemui
```

- `com.android.systemui`：实际修改状态栏电量，必须勾选；应用内模块状态也以 SystemUI 心跳为准。

无需勾选用户 999、PowerKeeper、设置、微信或其他应用。

## 使用步骤

1. 安装 Actions 生成的 `DecimalBattery-v3.3.0-debug.apk`。
2. 在 LSPosed 中启用模块并勾选上述作用域。
3. 在应用中点击“重启系统界面”。
4. 等待约 10 秒，查看“模块连接”“电池类与方法”“状态栏文字视图”和“计算链路”。

## 目标测试

如果首页显示已写入小数但状态栏仍是整数，点击“测试下一个目标 100%”。每点一次会切换到下一个候选目标，等待约 2 秒后观察状态栏是否变成 100%。命中的序号会显示在“状态栏文字视图”行，也会写入“查看事件”。测试完成后点击“关闭目标测试”。


## Hook 适配

主要目标：

```text
com.android.systemui.statusbar.views.MiuiBatteryMeterView
updateAll$1
mBatteryPercentView
mBatteryTextDigitView
mBatteryPercentMarkView
```

同时兼容其他常见 Miui/AOSP BatteryMeterView 类名，并对类层级中名称明确关联 battery/percent 更新的方法进行安全扫描。

## 安全设计

- Hook 回调不读 sysfs、不运行 Root 命令、不重载设置。
- 文件读取、配置同步和状态回传只在低优先级后台线程执行。
- 精确 Hook 失败时保持系统原始整数电量。
- 全局 `TextView#setText` 回退默认关闭。
- 连续异常或慢回调会触发熔断，停止修改 SystemUI。
- 状态栏目标使用弱引用，避免持有已销毁视图。

## GitHub Actions

仅以下情况构建：

- 手动执行 `Run workflow`；
- 推送名称包含 `dev` 的分支；
- 推送 `v*` 或 `build-*` 标签。

普通 `main`、`private` 等分支推送不会构建。

Gradle 8.9 下载依次尝试：

1. `downloads.gradle.org`
2. `services.gradle.org`
3. 腾讯 Gradle 镜像

每个地址都有限时，不会长时间卡在单个失效链接。

## 说明

显示的小数值以 Android 整数 SOC 为锚点，利用 `charge_counter` 在当前 1% 区间内估算。它不是小米公开的原生小数 SOC。

## License

MIT

## Xposed 编译依赖

项目在 `app/libs/xposed-api-82-stubs.jar` 中内置了仅用于编译的 Xposed API 声明，并通过 `compileOnly` 引用。该 JAR 不会进入 APK；GitHub Actions 会在构建后检查 APK，若发现 `de/robv/android/xposed` 被打包则立即失败。这样构建不再依赖已失效或内容不正确的第三方 Xposed AAR。
