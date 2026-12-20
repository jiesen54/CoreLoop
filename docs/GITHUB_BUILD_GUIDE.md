# GitHub 自动打包 APK 使用说明

项目已内置两套 GitHub Actions 工作流：

## 1. Debug APK（零配置，直接可用）
文件：`.github/workflows/build-apk.yml`

- 上传到 GitHub 的 `main` / `master` 分支会自动触发（也可进入 **Actions → Build CoreLoop Debug APK → Run workflow** 手动触发）。
- 流程会自动：
  1. 配置 JDK 21 + Android SDK（API 37）+ Gradle 缓存；
  2. 解码 `debug.keystore.base64`（若缺失则自动生成标准 `debug.keystore`）；
  3. 执行 Robolectric 单元测试（`:app:testDebugUnitTest`）；
  4. 打包 `:app:assembleDebug` 并输出 `CoreLoop-debug-<sha>.apk`。
- 下载方式：**GitHub 仓库 → Actions → 点击最新一次成功记录 → Artifacts → `CoreLoop-debug-apk`**。

## 2. 签名 Release APK（可选，推送 `v*` 标签或手动触发）
文件：`.github/workflows/release-apk.yml`

在 **GitHub 仓库 → Settings → Secrets and variables → Actions** 中添加以下 3 个 Secret（`keyAlias` 必须为 `upload`，与 `app/build.gradle.kts` 保持一致）：
- `RELEASE_KEYSTORE_BASE64`：签名 `.jks` 文件经 Base64 编码后的单行字符串
- `STORE_PASSWORD`：Keystore 密码
- `KEY_PASSWORD`：私钥密码

配置后推送如 `v1.0.0` 标签，会自动打包并发布到 GitHub Releases。
