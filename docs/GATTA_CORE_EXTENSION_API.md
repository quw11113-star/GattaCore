# Gatta Core Extension API（第一阶段）

第一阶段扩展是声明式、受限的输入资料，不是可执行插件。支持 `manifest.json`、`skill.md`，以及由核心未来适配的 MCP/HTTP JSON-RPC；当前 runtime 不执行 `entry`、脚本或不可信 dex。

## manifest.json

```json
{
  "id": "example.weather",
  "version": "1.0.0",
  "entry": null,
  "runtime": "declarative",
  "contributes": ["weather.current"],
  "permissions": ["NETWORK"],
  "minCoreApi": 1
}
```

`id` 与 `version` 是稳定标识；`contributes` 仅请求能力注册；`permissions` 是声明，不是授权。共享目录扩展始终 untrusted，第一阶段不会把声明转换成 Root、网络、Accessibility 或敏感 Android 权限。

## 能力与事件

能力由核心注册为稳定 id、版本、来源、权限声明及 JSON Schema。扩展只能通过核心能力边界访问，不能直接调用系统服务。事件形如：

```json
{"name":"extension.loaded","timestampMs":1700000000000,"source":"gatta-core","jsonPayload":"{\"trusted\":false}"}
```

订阅者异常会被隔离；事件不是权限授予。权限请求必须经过 `PermissionBroker`，并可审计、撤销；候选扩展不能越权。

## User Model

只能提交结构化候选证据：`key`、`delta`、`source`、`explicitCorrection`、`at`。`UserModelStore` 只存偏好 key/score/confidence/evidenceCount/source/lastSeen，不写整段对话，不自动推断敏感属性。时间衰减降低旧证据影响；显式用户纠正优先，但仍由核心校验。`proposeEvidence` 不等于授权，只有核心合并才会更新 profile。

## 后续阶段（未实现）

WASM、JS、Python、companion APK、完整 MCP/HTTP 执行器、签名扩展仓库和 daemon JSON-RPC 服务均是后续阶段；不得把它们描述为当前已支持能力。
