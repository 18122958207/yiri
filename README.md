# 一日（YiRi）

「一日」是个人任务、日程时间轴与屏幕控制 App，包含 Android 手机端和 Windows 电脑版。本仓库同时保存两端源码及全部可追溯的历史源码快照。

## 目录

- `android/`：Android 手机端工程（Kotlin + XML），当前版本 **v3.31.0**，包名 `com.yiri.days`。
- `desktop/`：Windows 电脑版工程（Electron），当前版本 **v1.6.0**，包名 `com.yiri.days`。

## 版本历史

每个历史版本都有对应的 Git 提交和标签：

- 手机端：`android-v1.2` 到 `android-v3.31.0`，共 78 个版本标签。
- 电脑版：`desktop-v1.0.0` 到 `desktop-v1.6.0`，共 8 个版本标签。

查看全部版本：

```bash
git tag -l 'android-v*' --sort=v:refname
git tag -l 'desktop-v*' --sort=v:refname
```

切换到某个历史版本查看：

```bash
git switch --detach android-v3.31.0
# 或
git switch --detach desktop-v1.6.0
```

说明：历史源码快照来自各版本导出的源码 ZIP；同名版本存在多份导出时采用较晚导出的内容。签名密钥、`local.properties`、`node_modules`、构建产物和打包暂存目录未纳入仓库。

## 安装包下载

GitHub Releases 中提供历史 APK 与 Windows 电脑版压缩包；安装包不直接提交进 Git 历史。

## 继续开发与版本控制

日常修改在 `main` 分支进行，仓库当前目录即工作区：

```bash
git switch main
git pull
# 修改、构建、测试
git add -A
git commit -m "android: v3.32.0 说明本次改动"
git tag -a android-v3.32.0 -m "一日 Android v3.32.0"
git push origin main
git push origin android-v3.32.0
```

电脑版同理，提交信息用 `desktop: v1.7.0 ...`，标签用 `desktop-v1.7.0`。

发布安装包（示例）：

```bash
gh release create android-v3.32.0 一日-v3.32.0.apk --title "一日 Android v3.32.0" --notes "更新说明"
```

Android 构建需要 JDK 17 与 Android SDK，具体见 `android/README.md`；电脑版使用 `npm install` 后运行或打包，具体见 `desktop/README.md`。
