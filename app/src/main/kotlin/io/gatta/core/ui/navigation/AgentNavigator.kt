package io.gatta.core.ui.navigation

import top.yukonga.miuix.kmp.nav.core.NavBackStack
import top.yukonga.miuix.kmp.nav.core.NavKey

class AgentNavigator(
    val backStack: NavBackStack,
) {
    fun push(route: AppRoute) {
        android.util.Log.d(TAG, "push $route stackBefore=${backStack.toList()}")
        if (route !in backStack) {
            backStack.add(route)
            android.util.Log.d(TAG, "added stackAfter=${backStack.toList()}")
        } else {
            android.util.Log.d(TAG, "SKIPPED already-in-stack")
        }
    }

    fun replace(route: AppRoute) {
        val existingIndex = backStack.indexOf(route)
        if (existingIndex >= 0) {
            while (backStack.lastIndex > existingIndex) {
                backStack.removeLastOrNull()
            }
            return
        }

        if (backStack.isNotEmpty()) {
            backStack[backStack.lastIndex] = route
        } else {
            backStack.add(route)
        }
    }

    fun pop(): Boolean {
        if (backStack.size <= 1) return false
        backStack.removeLastOrNull()
        android.util.Log.d(TAG, "pop stackAfter=${backStack.toList()}")
        return true
    }

    companion object {
        private const val TAG = "AgentNav"
    }

    fun popToHome() {
        while (backStack.size > 1) {
            backStack.removeLastOrNull()
        }
        backStack.firstOrNull()?.let { first ->
            if (first !is AppRoute.Home) {
                backStack.clear()
                backStack.add(AppRoute.Home)
            }
        }
    }

    fun current(): NavKey? = backStack.lastOrNull()
}
