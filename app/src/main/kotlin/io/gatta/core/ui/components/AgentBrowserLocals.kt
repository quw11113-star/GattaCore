package io.gatta.core.ui.components

import androidx.compose.runtime.staticCompositionLocalOf
import io.gatta.core.agent.browser.AgentBrowserSession

internal val LocalAgentBrowserSession = staticCompositionLocalOf<AgentBrowserSession?> { null }
