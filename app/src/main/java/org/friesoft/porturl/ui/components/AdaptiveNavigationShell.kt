package org.friesoft.porturl.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import org.friesoft.porturl.R
import org.friesoft.porturl.client.model.User
import org.friesoft.porturl.ui.navigation.Routes
import androidx.activity.compose.BackHandler

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import kotlinx.coroutines.launch

import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.focus.focusTarget

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.platform.LocalFocusManager
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import org.friesoft.porturl.data.repository.BrandingInfo

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdaptiveNavigationShell(
    windowSizeClass: WindowWidthSizeClass,
    currentRoute: NavKey,
    onNavigate: (NavKey) -> Unit,
    currentUser: User?,
    isAdmin: Boolean,
    backendUrl: String,
    branding: BrandingInfo? = null,
    searchQuery: String,
    onSearchQueryChanged: (String) -> Unit,
    layoutMode: org.friesoft.porturl.data.model.LayoutMode = org.friesoft.porturl.data.model.LayoutMode.GRID,
    onLayoutModeChanged: (org.friesoft.porturl.data.model.LayoutMode) -> Unit = {},
    onProfileClick: () -> Unit, // Opens menu or profile screen
    onRefresh: () -> Unit = {},
    onAddApp: () -> Unit,
    onAddCategory: () -> Unit,
    isModalOpen: Boolean = false,
    onAppListInteraction: () -> Unit = {},
    backendStatus: org.friesoft.porturl.data.network.BackendStatus = org.friesoft.porturl.data.network.BackendStatus(),
    onBackendStatusClick: () -> Unit = {},
    isDemoMode: Boolean = false,
    onExitDemoMode: () -> Unit = {},
    content: @Composable (() -> Unit) -> Unit
) {
    val showNavigation = currentRoute != Routes.Login

    if (!showNavigation) {
        content {}
        return
    }

    val destinations = mutableListOf(
        NavigationItem(
            route = Routes.AppList,
            labelRes = R.string.app_list_title, // Assuming "Home" or "Apps"
            selectedIcon = Icons.Filled.Home,
            unselectedIcon = Icons.Outlined.Home
        )
    )

    if (isAdmin) {
        destinations.add(
            NavigationItem(
                route = Routes.UserList,
                labelRes = R.string.manage_users_title,
                selectedIcon = Icons.Filled.Person,
                unselectedIcon = Icons.Outlined.Person
            )
        )
    }

    destinations.add(
        NavigationItem(
            route = Routes.Settings,
            labelRes = R.string.settings_description,
            selectedIcon = Icons.Filled.Settings,
            unselectedIcon = Icons.Outlined.Settings
        )
    )

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val searchFocusRequester = remember { FocusRequester() }
    val rootFocusRequester = remember { FocusRequester() }
    var shouldFocusSearch by remember { mutableStateOf(false) }
    var isSearchFocused by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current

    val internalOnAppListInteraction = {
        focusManager.clearFocus()
        rootFocusRequester.requestFocus()
        onAppListInteraction()
    }

    LaunchedEffect(shouldFocusSearch, currentRoute) {
        if (shouldFocusSearch && currentRoute == Routes.AppList) {
            searchFocusRequester.requestFocus()
            shouldFocusSearch = false
        }
    }

    // Ensure the root can receive key events
    LaunchedEffect(Unit) {
        rootFocusRequester.requestFocus()
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        modifier = Modifier,
        drawerContent = {
            ModalDrawerSheet(
                modifier = Modifier.width(260.dp),
                drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                drawerContentColor = MaterialTheme.colorScheme.onSurface
            ) {
                val navItemColors = androidx.compose.material3.NavigationDrawerItemDefaults.colors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    selectedTextColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    unselectedContainerColor = Color.Transparent,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurface
                )
                Column(Modifier.fillMaxSize()) {
                    // Branding header
                    DrawerBrandingHeader(
                        branding = branding,
                        backendUrl = backendUrl,
                        onClick = {
                            scope.launch { drawerState.close() }
                            onNavigate(Routes.AppList)
                        }
                    )

                    androidx.compose.material3.HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
                    )

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 12.dp, vertical = 12.dp)
                    ) {
                        destinations.forEach { item ->
                            val selected = isRouteSelected(currentRoute, item.route)
                            NavigationDrawerItem(
                                selected = selected,
                                onClick = {
                                    scope.launch { drawerState.close() }
                                    onNavigate(item.route)
                                },
                                icon = {
                                    Icon(
                                        if (selected) item.selectedIcon else item.unselectedIcon,
                                        contentDescription = stringResource(item.labelRes)
                                    )
                                },
                                label = { Text(stringResource(item.labelRes)) },
                                colors = navItemColors,
                                modifier = Modifier.padding(vertical = 2.dp)
                            )
                        }
                    }

                    androidx.compose.material3.HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
                    )

                    // Footer (Profile)
                    NavigationDrawerItem(
                        selected = currentRoute == Routes.Profile,
                        onClick = {
                            scope.launch { drawerState.close() }
                            onProfileClick()
                        },
                        icon = {
                            UserAvatar(currentUser = currentUser, backendUrl = backendUrl, size = 36.dp)
                        },
                        label = { Text(stringResource(R.string.user_profile)) },
                        colors = navItemColors,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
        }
    ) {
        Scaffold(
            modifier = Modifier
                .imePadding()
                .focusRequester(rootFocusRequester)
                .focusTarget()
                .onPreviewKeyEvent { event ->
                    if (!isModalOpen && event.isCtrlPressed && event.key == Key.F && event.type == KeyEventType.KeyDown) {
                        if (currentRoute != Routes.AppList) {
                            onNavigate(Routes.AppList)
                            shouldFocusSearch = true
                        } else {
                            searchFocusRequester.requestFocus()
                        }
                        true
                    } else if (!isModalOpen && event.key == Key.F5 && event.type == KeyEventType.KeyDown) {
                        onRefresh()
                        true
                    } else false
                },
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            bottomBar = {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding()) {
                        if (isDemoMode) {
                            Surface(
                                color = MaterialTheme.colorScheme.tertiaryContainer,
                                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Science,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Text(
                                            text = stringResource(R.string.demo_banner_label),
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    androidx.compose.material3.TextButton(
                                        onClick = onExitDemoMode,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                        modifier = Modifier.height(28.dp)
                                    ) {
                                        Text(
                                            text = stringResource(R.string.demo_exit_button),
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onTertiaryContainer
                                        )
                                    }
                                }
                            }
                        }
                        androidx.compose.material3.HorizontalDivider(
                            thickness = 1.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(68.dp)
                                .padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Menu
                            Box(modifier = Modifier.width(48.dp), contentAlignment = Alignment.Center) {
                                IconButton(
                                    onClick = { scope.launch { drawerState.open() } },
                                    enabled = !isModalOpen
                                ) {
                                    Icon(
                                        Icons.Default.Menu,
                                        contentDescription = stringResource(R.string.menu_description),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            // Search Bar
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(vertical = 6.dp, horizontal = 4.dp)
                            ) {
                                if (currentRoute == Routes.AppList) {
                                    OutlinedTextField(
                                        value = searchQuery,
                                        onValueChange = onSearchQueryChanged,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .focusRequester(searchFocusRequester)
                                            .onFocusChanged { isSearchFocused = it.isFocused },
                                        enabled = !isModalOpen,
                                        placeholder = {
                                            Text(
                                                stringResource(R.string.search_placeholder),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        },
                                        singleLine = true,
                                        leadingIcon = {
                                            Icon(
                                                Icons.Default.Search,
                                                contentDescription = stringResource(R.string.search_description),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        },
                                        trailingIcon = {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                if (windowSizeClass != WindowWidthSizeClass.Compact) {
                                                    IconButton(
                                                        onClick = onRefresh,
                                                        enabled = !isModalOpen
                                                    ) {
                                                        Icon(
                                                            Icons.Default.Refresh,
                                                            contentDescription = stringResource(R.string.refresh_description),
                                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                                        )
                                                    }
                                                }
                                                if (searchQuery.isNotEmpty()) {
                                                    IconButton(
                                                        onClick = { onSearchQueryChanged("") },
                                                        enabled = !isModalOpen
                                                    ) {
                                                        Icon(
                                                            Icons.Default.Close,
                                                            contentDescription = stringResource(R.string.clear_search_description),
                                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                                        )
                                                    }
                                                }
                                                IconButton(
                                                    onClick = {
                                                        val nextMode = if (layoutMode == org.friesoft.porturl.data.model.LayoutMode.GRID)
                                                            org.friesoft.porturl.data.model.LayoutMode.LIST
                                                        else
                                                            org.friesoft.porturl.data.model.LayoutMode.GRID
                                                        onLayoutModeChanged(nextMode)
                                                    },
                                                    enabled = !isModalOpen
                                                ) {
                                                    Icon(
                                                        imageVector = if (layoutMode == org.friesoft.porturl.data.model.LayoutMode.GRID)
                                                            Icons.AutoMirrored.Filled.ViewList
                                                        else
                                                            Icons.Filled.GridView,
                                                        contentDescription = stringResource(R.string.toggle_layout_description),
                                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                        },
                                        shape = CircleShape,
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f),
                                            unfocusedBorderColor = Color.Transparent,
                                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                            disabledBorderColor = Color.Transparent,
                                            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.5f)
                                        )
                                    )
                                }
                            }

                            // Backend Reachability Status Indicator
                            BackendStatusIndicatorButton(
                                status = backendStatus,
                                onClick = onBackendStatusClick,
                                enabled = !isModalOpen,
                                modifier = Modifier.width(44.dp)
                            )

                            // Home
                            Box(modifier = Modifier.width(48.dp), contentAlignment = Alignment.Center) {
                                destinations.find { it.route == Routes.AppList }?.let { item ->
                                    val selected = isRouteSelected(currentRoute, item.route)
                                    IconButton(
                                        onClick = { onNavigate(item.route) },
                                        enabled = !isModalOpen
                                    ) {
                                        Icon(
                                            if (selected) item.selectedIcon else item.unselectedIcon,
                                            contentDescription = stringResource(item.labelRes),
                                            tint = if (selected) {
                                                if (isModalOpen) MaterialTheme.colorScheme.primary.copy(alpha = 0.38f)
                                                else MaterialTheme.colorScheme.primary
                                            } else {
                                                if (isModalOpen) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                                                else MaterialTheme.colorScheme.onSurfaceVariant
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            floatingActionButton = {
                if (currentRoute == Routes.AppList && !isModalOpen) {
                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        androidx.compose.material3.SmallFloatingActionButton(
                            onClick = onAddCategory,
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        ) {
                            Icon(
                                Icons.Default.CreateNewFolder,
                                contentDescription = stringResource(R.string.add_category_description)
                            )
                        }

                        FloatingActionButton(
                            onClick = onAddApp,
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ) {
                            Icon(
                                Icons.Default.Add,
                                contentDescription = stringResource(R.string.add_application_description)
                            )
                        }
                    }
                }
            }
        ) { padding ->
            val layoutDirection = LocalLayoutDirection.current
            val effectivePadding = PaddingValues(
                start = padding.calculateStartPadding(layoutDirection),
                top = 0.dp,
                end = padding.calculateEndPadding(layoutDirection),
                bottom = padding.calculateBottomPadding()
            )
            Box(
                modifier = Modifier
                    .padding(effectivePadding)
            ) {
                content(internalOnAppListInteraction)

                BackHandler(enabled = (searchQuery.isNotEmpty() || isSearchFocused) && currentRoute == Routes.AppList) {
                    if (searchQuery.isNotEmpty()) {
                        onSearchQueryChanged("")
                    } else {
                        focusManager.clearFocus()
                        rootFocusRequester.requestFocus()
                    }
                }

                BackHandler(enabled = drawerState.isOpen) {
                    scope.launch { drawerState.close() }
                }
            }
        }
    }
}

data class NavigationItem(
    val route: NavKey,
    val labelRes: Int,
    val selectedIcon: androidx.compose.ui.graphics.vector.ImageVector,
    val unselectedIcon: androidx.compose.ui.graphics.vector.ImageVector
)

private fun isRouteSelected(currentRoute: NavKey, itemRoute: NavKey): Boolean {
    if (currentRoute == itemRoute) return true
    
    if (itemRoute == Routes.AppList && (currentRoute is Routes.AppDetail || currentRoute is Routes.CategoryDetail)) {
        return true
    }
    
    if (itemRoute == Routes.UserList && currentRoute is Routes.UserDetail) {
        return true
    }

    return false
}

@Composable
private fun DrawerBrandingHeader(
    branding: BrandingInfo?,
    backendUrl: String,
    onClick: () -> Unit
) {
    val brandName = branding?.name?.takeIf { it.isNotBlank() } ?: "porturl"
    val rawLogo = branding?.logoUrl?.takeIf { it.isNotBlank() }
        ?: branding?.logo?.takeIf { it.isNotBlank() }
    val resolvedLogoUrl = when {
        rawLogo == null -> null
        rawLogo.startsWith("http://") || rawLogo.startsWith("https://") -> rawLogo
        rawLogo.startsWith("/") -> "${backendUrl.trimEnd('/')}$rawLogo"
        else -> "${backendUrl.trimEnd('/')}/api/images/$rawLogo"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (resolvedLogoUrl != null) {
            SubcomposeAsyncImage(
                model = ImageRequest.Builder(LocalContext.current)
                    .data(resolvedLogoUrl)
                    .crossfade(true)
                    .build(),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(8.dp)),
                loading = { DefaultPortUrlLogo(size = 34.dp) },
                error = { DefaultPortUrlLogo(size = 34.dp) }
            )
        } else {
            DefaultPortUrlLogo(size = 34.dp)
        }

        Text(
            text = brandName,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun DefaultPortUrlLogo(size: androidx.compose.ui.unit.Dp) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(8.dp)),
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = painterResource(id = R.drawable.ic_launcher_background),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        Image(
            painter = painterResource(id = R.drawable.ic_launcher_foreground),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .scale(1.4f)
        )
    }
}

