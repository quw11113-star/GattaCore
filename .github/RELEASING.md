# GattaCore 发布流程

仓库包含两套发布工作流，按需选用：

1. **`publish-release.yml`（当前主用）**：在本地或手机构建并提交预打包 APK 到 `release-assets/GattaCore-v<版本>.apk`（以及同步 `pc-agent/GattaCore-PCAgent-Setup.exe` 与 `pc-agent/SHA256SUMS`），推送 `v<版本>` 标签后自动创建正式 Release 并挂载同名 APK。
2. **`android-release.yml`（CI 构建与签名草稿）**：在 GitHub Actions 配置签名 Secrets 后，推送 `main` / `v*` 标签或手动触发时并行执行 Lint/单测并构建已签名 Release APK，推送标签时生成 Release 草稿。

---

## 一、主用发版流程（`publish-release.yml`）

1. 在 `app/build.gradle.kts` 中递增 `versionCode`（`yyyyMMdd` + 当日两位序号）与 `versionName`（例如 `3.11.230`）。
2. 构建 APK 与 Windows PC Agent 安装程序（详见 [BUILD_GUIDE.md](../BUILD_GUIDE.md)），并放入对应目录：
   - `release-assets/GattaCore-v3.11.230.apk`（文件名必须与标签完全一致）
   - `pc-agent/GattaCore-PCAgent-Setup.exe`
   - `pc-agent/SHA256SUMS`（格式：`<小写 SHA-256>  pc-agent/GattaCore-PCAgent-Setup.exe`）
3. 提交（二进制文件被 `.gitignore` 忽略，需 `git add -f`）、打附注标签并推送：

```bash
git add -A
git add -f release-assets/GattaCore-v3.11.230.apk pc-agent/GattaCore-PCAgent-Setup.exe pc-agent/SHA256SUMS
git commit -m "release: v3.11.230"
git tag -a v3.11.230 -m "Gatta Core v3.11.230"
git push origin main
git push origin v3.11.230
```

4. 推送标签后，`Publish Release` 工作流校验 `release-assets/GattaCore-<tag>.apk` 存在并创建正式 Release。

---

## 二、CI 签名构建与草稿流程（`android-release.yml`）

### 配置签名 Secrets

发布证书和密码不得提交到 Git。在仓库的 `Settings > Secrets and variables > Actions` 中添加：

- `GATTA_RELEASE_KEYSTORE_BASE64`：发布证书的 Base64 文本
- `GATTA_RELEASE_STORE_PASSWORD`：KeyStore 密码
- `GATTA_RELEASE_KEY_ALIAS`：Key alias
- `GATTA_RELEASE_KEY_PASSWORD`：Key 密码

也可以使用 GitHub CLI 配置：

```bash
base64 < /path/to/gatta-release.jks | gh secret set GATTA_RELEASE_KEYSTORE_BASE64
gh secret set GATTA_RELEASE_STORE_PASSWORD
gh secret set GATTA_RELEASE_KEY_ALIAS
gh secret set GATTA_RELEASE_KEY_PASSWORD
```

### PR 检查

指向 `main` 的 Pull Request 会触发 `PR Check`，依次执行 Lint、单元测试和 Debug 构建，失败时上传检查报告。该工作流不读取任何 Secrets，来自 fork 的 PR 需维护者批准后才会运行。

`main` 分支规则集要求 `Lint / Test / Debug Build` 检查通过后才能合并；修改该 job 名称时需同步更新规则集。

### 自动构建与草稿核对

向 `main` 推送提交、推送 `v*` 标签或手动运行 `Actions > GattaCore Build` 时，会并行执行 Lint/单测并产出 Debug 与已签名 Release APK（作为 Artifact 保存 14 天）。

- 非标签构建在版本名后追加 `+<短提交号>`（例如 `GattaCore-v3.11.230+a1b2c3d.apk`）；仅标签构建产出纯净版本名。
- 推送 `v*` 标签时校验标签等于 `v<versionName>`，检查通过后创建 Release 草稿，待维护者改写说明并手动发布。
