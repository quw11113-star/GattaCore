package io.gatta.core.agent.tool

/**
 * 设备域：结构化设备查询与操作（闹钟、计时、应用检查、系统开关、个人数据检索）。
 *
 * 声明在 [AgentDeviceToolCatalog]（已从 `agent/model/` 移入本包）；执行体是
 * [StructuredDeviceToolExecution]，它本身已是 BoundToolProvider。本文件把
 * 「这个域有哪些工具、怎么声明、绑定到哪个执行体」收在一处，不再散落在注册表与 catalog 之间。
 *
 * 残留：本域的权限元数据仍由 `AgentToolRequirements` 的旧表供给，
 * 新增设备工具仍要在旧表补一行。彻底迁走分配在 P2 的后续批次。
 */
internal val StructuredDeviceToolProvider: AgentToolProvider = DomainToolProvider(
    ToolCatalogSlot.DEVICE,
    { tools, options ->
        AgentDeviceToolCatalog.appendTo(
            tools,
            options.deviceDirectTools,
            options.deviceSensitiveReadTools,
            options.deviceSensitiveActionTools,
        )
    },
    { environment -> environment.device },
)
