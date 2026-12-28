package com.taran.app.ui.navigation

import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.toRoute
import com.taran.app.ui.screens.cascade.CascadeScreen
import androidx.navigation.compose.composable
import androidx.navigation.compose.navigation
import com.taran.app.ui.screens.home.HomeScreen
import com.taran.app.viewmodel.proxy.ProxyViewModel
import com.taran.app.viewmodel.proxy.VkAuthViewModel
import com.taran.app.viewmodel.server.ServerConfigViewModel
import com.taran.app.viewmodel.settings.SettingsViewModel

/** Вкладка "Главная". Логи - отдельная вкладка нижнего меню (см. [logsGraph]). */
internal fun NavGraphBuilder.homeGraph(
    navController: NavHostController,
    settingsViewModel: SettingsViewModel,
    serverConfigViewModel: ServerConfigViewModel,
    proxyViewModel: ProxyViewModel,
    vkAuthViewModel: VkAuthViewModel
) {
    navigation<HomeGraph>(startDestination = Home) {
        composable<HomeCascade> { entry ->
            CascadeScreen(entry.toRoute<HomeCascade>().serverId, onBack = { navController.popBackStack() })
        }
        composable<Home> { entry ->
            HomeScreen(
                settingsViewModel = settingsViewModel,
                serverConfigViewModel = serverConfigViewModel,
                proxyViewModel = proxyViewModel,
                vkAuthViewModel = vkAuthViewModel,
                onCascade = { id ->
                    if (entry.isResumed()) navController.navigate(HomeCascade(id))
                },
                // Хаб живёт в графе настроек. Прямой navigate отсюда пушил бы settings-экраны
                // в стек вкладки "Главная" - save/restore вкладок портится. Поэтому сперва
                // честно переключаем вкладку, затем пушим хаб в её стек.
                onOpenServerSettings = { id ->
                    if (entry.isResumed()) {
                        navController.navigateToTab(SettingsGraph)
                        // singleTop: восстановленный стек настроек мог уже держать этот хаб
                        // сверху - без него destination задваивается.
                        navController.navigate(ServerDetail(id)) { launchSingleTop = true }
                    }
                },
                // CTA пустого состояния - вкладка добавления сервера (tab-переход, не push:
                // иначе бар перестаёт возвращать на главную).
                onAddServer = { if (entry.isResumed()) navController.navigateToTab(AddGraph) }
            )
        }
    }
}
