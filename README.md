# DecimalBatteryXposed

面向小米 17 / HyperOS 的轻量 LSPosed 状态栏小数电量模块。

v3.0.1 不再只靠日志猜测是否生效：SystemUI 会向应用发送显式诊断心跳，首页直接显示模块是否被 LSPosed 加载、类与方法是否命中、TextView 是否找到、电池节点是否可读、计算是否有效，以及最终写入的状态栏文字。

## v3.0.1 重点修复

- 精确适配 `com.android.systemui.statusbar.views.MiuiBatteryMeterView`。
- 新增当前 HyperOS 关键刷新方法 `updateAll$1`。
- 精确读取小米字段：
  - `mBatteryPercentView`
  - `mBatteryTextDigitView`
  - 自动识别 `mBatteryPercentMarkView`，避免出现两个 `%`。
- 目标作用域仍为 `com.android.systemui`，不需要勾选 PowerKeeper、设置或用户 999。
- SystemUI → 应用显式心跳，直接确认 LSPosed 作用域是否真正生效。
- MIUIX 风格控制中心，支持浅色/深色模式。
- 首页显示 SystemUI 估算值和应用独立 Root 估算值。
- 最近两小时小数电量曲线，最多保留 720 个采样点。
- 分阶段诊断：载入、类命中、方法 Hook、视图命中、sysfs、计算、写入。
- 精简事件记录替代整页 logcat，同时保留最近 200 条 `[DBX]` 原始日志入口。
- 异常/慢调用熔断，失败时保持原始 SystemUI 行为。

## 安装

1. 在 GitHub Actions 手动构建，或推送到名称包含 `dev` 的分支。
2. 安装 `DecimalBattery-v3-debug.apk`。
3. 打开 LSPosed，启用“小数电量”。
4. 作用域只勾选用户 0 的：

```text
系统界面
com.android.systemui
```

5. 打开模块应用，点击“重启系统界面并重新加载 Hook”。
6. 等待 10 秒，首页应显示“LSPosed 已启用”和明确诊断结论。

不要把模块安装到小米双开用户 999，也不要给微信、QQ、设置等应用添加作用域。

## 首页诊断结论

- **未收到 SystemUI 心跳**：模块未在 LSPosed 启用、作用域未勾选 `com.android.systemui`，或 SystemUI 尚未重启。
- **已载入但未找到类**：当前 ROM 更改了 `MiuiBatteryMeterView` 类名。
- **找到类但方法未 Hook**：`updateAll$1` 被更名/混淆。
- **方法 Hook 成功但没有目标视图**：电池布局字段发生变化，可尝试兼容回退 Hook。
- **视图已找到但计算无效**：SystemUI 无法读取 `charge_counter` / `charge_full`，模块安全回退整数。
- **运行正常**：显示最后写入文字、目标数量和实时估算值。

应用还会独立通过 Root 读取：

```text
/sys/class/power_supply/battery/capacity
/sys/class/power_supply/battery/charge_counter
/sys/class/power_supply/battery/charge_full
/sys/class/power_supply/battery/status
```

因此即使 LSPosed Hook 没成功，也能分辨“计算链路正常、只是 Hook 没命中”还是“电池节点本身不可读”。

## 设置

- 总开关
- 0～3 位小数
- 70%～140% 字体大小
- 系统、常规、Medium、粗体、等宽字体
- 显示/隐藏 `%`
- 兼容回退 Hook（默认关闭，修改后需重启 SystemUI）
- 详细调试日志

## 安全设计

- Hook 回调不读取 sysfs、不读取 SharedPreferences、不执行 Root 命令。
- sysfs、配置同步和诊断广播均在单一低优先级后台线程执行。
- 优先精确 Hook `updateAll$1` 和小米字段。
- `TextView#setText` 全局回退默认关闭。
- 60 秒内连续 3 次异常或慢回调会触发熔断。
- 熔断后停止修改 SystemUI，保留系统原始电量显示。
- 目标视图使用弱引用，不持有 SystemUI 页面。

## GitHub Actions 触发规则

普通 `main`、`private` 或其他分支推送不会构建。

会触发构建的情况：

- 在 Actions 页面手动执行 `Run workflow`；
- 推送名称包含 `dev` 的分支，例如 `dev`、`feature-dev`、`dev/ui`；
- 推送 `v*` 标签，例如 `v3.0.1`；
- 推送 `build-*` 标签，例如 `build-test-01`。

```bash
git checkout -b dev
git add .
git commit -m "DecimalBattery v3.0.1"
git push -u origin dev
```

正式标签：

```bash
git tag v3.0.1
git push origin v3.0.1
```

标签构建会自动创建 GitHub Release。

## 构建产物

```text
DecimalBattery-v3-debug.apk
DecimalBattery-v3-release-unsigned.apk
SHA256SUMS.txt
```

Debug APK 使用项目内公开开发密钥签名，便于后续 Actions 构建覆盖升级；不要将该密钥用于应用商店正式发布。

## 说明

小数值是以 Android 整数 SOC 为锚点，并利用 `charge_counter` 在当前 1% 区间内估算，不是小米公开的原生小数 SOC。`charge_counter / charge_full` 的原始比例也会在应用内显示，便于比较和排查。

## License

MIT
