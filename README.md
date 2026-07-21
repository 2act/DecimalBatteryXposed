# DecimalBatteryXposed

一个面向小米/澎湃 OS SystemUI 的小型 LSPosed 模块，在状态栏显示一位小数电量，例如 `38.7%`。

> 小数值是估算值：模块以系统整数 SOC 为锚点，并结合 `charge_counter` 在当前 1% 区间内插值。它不是小米公开的原生小数 SOC。

## 为什么不是纯 Magisk 模块

纯 Magisk 模块擅长挂载文件、修改属性和启动脚本，但状态栏文字由 SystemUI Java/Kotlin 代码在运行时生成。直接覆盖 SystemUI APK 或资源会强依赖 ROM 版本，并可能导致 SystemUI 循环崩溃。LSPosed 只在内存中 Hook，停用模块并重启即可恢复。

## 安装

1. 从 GitHub Actions 下载 APK，或下载 Release APK。
2. 正常安装 APK。
3. 打开 LSPosed，启用“小数电量”。
4. 作用域只勾选 `系统界面 / com.android.systemui`。
5. 重启手机；也可用 Root 强制停止 SystemUI，但会短暂黑屏。
6. 在系统设置中启用“状态栏显示电量百分比”，建议选择图标外显示。

## 构建

### GitHub Actions

推送到 `main` 或 `private` 分支后自动构建；也可以在 Actions 页面手动运行 **Build APK**。

打 `v*` 标签（例如 `v1.0.0`）后会同时创建 GitHub Release：

```bash
git tag v1.0.0
git push origin v1.0.0
```

### 本地构建

先安装 JDK 17 和 Gradle 8.9，然后执行：

```bash
gradle :app:assembleDebug
```

APK 输出目录：

```text
app/build/outputs/apk/debug/app-debug.apk
```

## 兼容与排错

- 推荐 Android 11–16、LSPosed/兼容 Xposed 框架。
- 模块先尝试 Hook AOSP `BatteryMeterView.updatePercentText()`，然后用严格限定的 `TextView.setText()` 作为小米 SystemUI 兼容回退。
- 回退 Hook 只处理资源名或父视图明确属于电池百分比的 TextView，不会修改普通的百分比文本。
- 若没有变化，在 LSPosed 日志中搜索 `DecimalBattery`。
- 若 SystemUI 异常：在 LSPosed 中停用模块并重启。

## 算法

- 放电时：整数 `38%` 对应显示区间约 `38.9% → 38.0%`。
- 充电时：整数 `38%` 对应显示区间约 `38.0% → 38.9%`。
- 每当整数 SOC 改变、充放电方向改变或计数器异常跳变时，重新锚定。
- 无法读取 `charge_counter` 或 `charge_full` 时，安全回退为 `38.0%`。

## License

MIT
