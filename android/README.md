# 一日（YiRi）· Android 工程源码

任务清单 + 日程时间轴 App（v3.16.0 起并入「屏幕控制」，即原自律锁；当前 v3.29.0）。Kotlin + 传统 XML 布局，单 Activity 结构，无第三方网络依赖。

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

## 自启动与后台保活（v3.28.0）

- `SyncService`：统一前台常驻服务（specialUse），负责「后台保活」与「WiFi 同步保活」。通知栏常驻「一日 · 后台运行中」；`START_STICKY`，被划掉最近任务后由 `KeepAlive.scheduleRestart` 的短闹钟补拉一次。
- `AutoStartReceiver`：监听 `BOOT_COMPLETED` / `QUICKBOOT_POWERON` / `MY_PACKAGE_REPLACED`，受设置项「开机自启动」控制；开机后补排到点提醒、拉起常驻服务，服务再恢复悬浮窗与「现在该做什么」通知。
- 设置页「自启动与保活」：后台保活开关、开机自启动开关、电池优化白名单申请、各品牌自启动管理入口（ColorOS 等，找不到会退回应用详情）、常驻服务状态。
- 两个开关（后台保活、自动同步）都关闭时服务自动退出，不占通知与电量；只开后台保活时不持有 WiFi / CPU 唤醒锁。

## 同步版本检测（v3.29.0）

- 新增 `SyncCompat.kt`：导出同步 JSON 时写入 `app_version`、`sync_version`、`sync_min`、`sync_features`、`sync_requires`；当前同步协议 `1`、最低兼容 `1`、支持能力 `base / app_usage / note_files / tombstones`、本机无强制要求。
- WiFi 同步：服务端新增 `GET /version`；`/sync` 合并前校验请求头或 JSON 中的版本信息，不兼容返回 `409` + `sync_error: update_required`，不写库也不回传；客户端先请求 `/version` 再决定是否发送数据，并处理 `409/426` 与响应中的 `sync_error`。
- 蓝牙同步：交换的 JSON 自带版本字段；服务端在合并前校验，不兼容回发错误对象并停止；客户端读取错误对象并提示原因。
- 手动「合并另一台的数据（JSON）」与调试 `merge_path` 也走 `Store.mergeJson`，版本不兼容会抛出 `VersionBlockedException` 并提示。
- 提醒：界面状态栏显示「版本不兼容 · 需先更新后再同步」，同时 Toast + 弹窗「无法同步 · 请先更新版本」，同一提示 10 分钟内不重复弹窗；同步成功后清除。
- 兼容旧版：v3.28.1 及更早版本没有版本字段，按协议 1 处理，当前仍可同步。以后有影响同步的新功能时，提高 `PROTOCOL_VERSION / MIN_PEER_VERSION` 或在 `REQUIRES` 登记能力即可自动拦截旧版。
- 测试：`SyncCompatTest` 覆盖导出元信息、旧版放行、新版拦截且不写库、过旧版本提示、对方新增要求能力时提示更新本机。
