# 一日（YiRi）· Android 工程源码

任务清单 + 日程时间轴 App（v3.16.0 起并入「屏幕控制」，即原自律锁）。Kotlin + 传统 XML 布局，单 Activity 结构，无第三方网络依赖。

## 目录

```
YiRi/
├── settings.gradle / build.gradle / gradle.properties / local.properties
└── app/
    ├── build.gradle
    └── src/main/
        ├── AndroidManifest.xml
        ├── java/com/yiri/days/
        │   ├── MainActivity.kt      # 主界面：2:1 分区、拖动、菜单
        │   ├── ReviewActivity.kt    # 一日回看
        │   ├── TimelineView.kt      # 自绘 24 小时时间轴
        │   ├── FloatingTimer.kt     # 计时悬浮窗
        │   ├── TimerMan.kt          # 计时状态（跨进程存活）
        │   ├── TaskDialog.kt        # 新建/修改弹窗
        │   ├── TodoAdapter.kt / ReviewAdapter.kt
        │   ├── Store.kt             # 数据访问 + JSON 备份
        │   ├── Db.kt                # SQLiteOpenHelper，升级补列
        │   ├── T.kt                 # 时间工具
        │   ├── Pickers.kt / Ui.kt / Models.kt
        │   └── control/             # 屏幕控制（原「自律锁」并入）：
        │       ├── ScGuard.kt       # 常驻监控前台服务（使用统计 + 锁机判定）
        │       ├── ScLockOverlay.kt / AskOverlay.kt  # 全屏锁机浮层 / 询问时长浮层
        │       ├── ScStore.kt / Model.kt / Engine.kt / ScTime.kt / ScUsage.kt  # 配置 / 运行时 / 规则引擎 / 统计
        │       ├── ScShell.kt + Sc*Tab.kt / Sc*Page.kt  # 监督 / 睡眠 / 使用 / 设置 四页签与编辑页
        │       └── ScFloat.kt       # 屏幕控制在一日悬浮窗里的那一行（原悬浮球并入）
        └── res/                     # 布局、颜色（含 values-night）、图标
```

## 编译

环境：JDK 17、Android SDK（platform 34、build-tools 34.0.0）、Gradle 8.2。

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
gradle assembleRelease
```

产物：`app/build/outputs/apk/release/app-release.apk`

release 目前用 debug 签名（`signingConfigs.debug`），可直接安装；上架应用商店前请换成自己的正式签名。

## 数据结构

- `tasks`：任务（`start_ms` 为空 = 在待办区；非空 = 排在时间轴上；`dur_min` 为预计时长）
- `sessions`：计时区间（`start_ms` / `end_ms` / `paused_ms`）
- `records`：动态流水（kind: create / schedule / edit / done / undone / delete / copy）

升级时 `Db.onUpgrade` 会逐列比对并 `ALTER TABLE` 补列，不清库。

## 备份格式

导出的 JSON 含 `tasks` / `sessions` / `records` 三个数组，导入为覆盖式恢复。
