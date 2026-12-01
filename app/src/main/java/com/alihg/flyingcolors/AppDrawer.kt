package com.alihg.flyingcolors

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.AccountBox
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DrawerState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** The pages of the app. [DETAIL] is one account's page. */
enum class Screen { HOME, ACCOUNTS, TRANSACTIONS, CHANGE_LOG, SETTINGS, DETAIL }

/** Only pages that exist are listed; more are added as they're built. */
private val menuEntries: kotlin.collections.List<Triple<Screen, String, ImageVector>>
    get() = listOf(
        Triple(Screen.HOME, "Main screen", Icons.Filled.Home),
        Triple(Screen.ACCOUNTS, "Accounts", Icons.Filled.AccountBox),
        Triple(Screen.TRANSACTIONS, "Transactions", Icons.AutoMirrored.Filled.List),
        Triple(Screen.CHANGE_LOG, "Change log", Icons.Filled.Refresh),
        Triple(Screen.SETTINGS, "Settings", Icons.Filled.Settings),
    )

/**
 * The side menu around [content]. It opens only from the menu button: dragging from the edge would fight
 * with swiping a row to edit it, and with the system Back gesture. Swiping or Back closes it.
 */
@Composable
fun AppDrawer(state: DrawerState, current: Screen, onSelect: (Screen) -> Unit, content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    ModalNavigationDrawer(
        drawerState = state,
        gesturesEnabled = state.isOpen,
        drawerContent = {
            ModalDrawerSheet {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                    Text(
                        "Menu",
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 20.dp),
                    )
                    menuEntries.forEach { (screen, label, icon) ->
                        NavigationDrawerItem(
                            icon = { Icon(icon, contentDescription = null) },
                            label = { Text(label) },
                            selected = screen == current,
                            onClick = {
                                scope.launch { state.close() }
                                onSelect(screen)
                            },
                            modifier = Modifier.testTag("menu_${screen.name.lowercase()}"),
                        )
                    }
                }
            }
        },
        content = content,
    )
    // Registered after the page's own Back handling, so it wins while the menu is open.
    BackHandler(enabled = state.isOpen) { scope.launch { state.close() } }
}
