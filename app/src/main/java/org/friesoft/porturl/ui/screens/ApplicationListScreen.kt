@file:OptIn(
    ExperimentalFoundationApi::class,
    ExperimentalMaterial3Api::class,
    ExperimentalMaterial3WindowSizeClassApi::class,
    ExperimentalLayoutApi::class
)

package org.friesoft.porturl.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.friesoft.porturl.R
import org.friesoft.porturl.client.model.Application
import org.friesoft.porturl.client.model.Category
import org.friesoft.porturl.data.auth.IsolatedAuthManager
import org.friesoft.porturl.data.model.LayoutMode
import org.friesoft.porturl.ui.navigation.Navigator
import org.friesoft.porturl.ui.navigation.Routes
import org.friesoft.porturl.ui.theme.PortUrlThemeDefaults
import org.friesoft.porturl.ui.utils.HapticEffect
import org.friesoft.porturl.ui.utils.VibrationHelper
import org.friesoft.porturl.viewmodels.*
import kotlin.math.abs
import kotlin.math.roundToInt

private sealed class DraggingItem {
    abstract val key: String
    abstract val dragPosition: Offset
    abstract val itemOffset: Offset
    abstract val itemSize: IntSize
    abstract val composable: @Composable () -> Unit
    abstract val isVisualDragStarted: Boolean

    data class App(
        val application: Application,
        val fromCategory: Category,
        val dashboardItemKey: String,
        override val dragPosition: Offset,
        override val itemOffset: Offset,
        override val itemSize: IntSize,
        override val composable: @Composable () -> Unit,
        override val isVisualDragStarted: Boolean = false,
        val accumulatedOffset: Offset = Offset.Zero
    ) : DraggingItem() {
        override val key: String = dashboardItemKey
    }

    data class CategoryItem(
        val category: Category,
        override val dragPosition: Offset,
        override val itemOffset: Offset,
        override val itemSize: IntSize,
        override val composable: @Composable () -> Unit
    ) : DraggingItem() {
        override val key: String = "category_${category.id}"
        override val isVisualDragStarted: Boolean = true
    }
}

private data class DropTarget(val categoryId: Long, val index: Int)

private sealed interface CategoryDisplayItem {
    data class App(val application: Application) : CategoryDisplayItem
    data class Placeholder(val size: IntSize) : CategoryDisplayItem
}

@Composable
fun ApplicationListRoute(
    navigator: Navigator,
    sharedViewModel: AppSharedViewModel,
    viewModel: ApplicationListViewModel = hiltViewModel(),
    authViewModel: AuthViewModel = hiltViewModel(),
    settingsViewModel: SettingsViewModel = hiltViewModel(),
    isolatedAuthManager: IsolatedAuthManager,
    onAppListInteraction: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val isAuthenticated by authViewModel.isAuthenticated.collectAsStateWithLifecycle()
    val isRestoringSession by authViewModel.isRestoringSession.collectAsStateWithLifecycle()
    val isAdmin by authViewModel.isAdmin.collectAsStateWithLifecycle()
    val shouldRefresh by sharedViewModel.shouldRefreshAppList.collectAsStateWithLifecycle()
    val userPreferences by settingsViewModel.userPreferences.collectAsStateWithLifecycle()

    val searchQuery by sharedViewModel.searchQuery.collectAsStateWithLifecycle()
    val currentUser by authViewModel.currentUser.collectAsStateWithLifecycle()

    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    LaunchedEffect(searchQuery) {
        viewModel.onSearchQueryChanged(searchQuery)
    }

    LaunchedEffect(isAuthenticated, isRestoringSession, currentUser) {
        if (isAuthenticated) {
            if (currentUser != null) {
                viewModel.refreshData()
            }
        } else if (!isRestoringSession) {
            viewModel.clearData()
            navigator.navigate(Routes.Login)
        }
    }

    LaunchedEffect(shouldRefresh) {
        if (shouldRefresh) {
            viewModel.refreshData()
            sharedViewModel.onAppListRefreshed()
        }
    }

    ApplicationListScreen(
        uiState = uiState,
        isAdmin = isAdmin,
        layoutMode = userPreferences?.layoutMode ?: LayoutMode.GRID,
        onCommitCategoryOrder = viewModel::commitCategoryOrder,
        onMoveApplication = viewModel::moveApplication,
        onSetApplicationCategories = viewModel::setApplicationCategories,
        onLoadPickerCategories = viewModel::loadCategoriesForPicker,
        onToggleCategorySortMode = viewModel::toggleCategorySortMode,
        onResetUserLayout = viewModel::resetUserLayout,
        onSaveLayoutAsGlobalDefault = viewModel::saveLayoutAsGlobalDefault,
        onClearError = viewModel::clearError,
        onClearNotice = viewModel::clearNotice,
        onRefresh = viewModel::refreshData,
        onApplicationClick = { app -> app.id?.let { sharedViewModel.openAppDetail(it) } },
        onCategoryClick = { category -> category.id?.let { sharedViewModel.openCategoryDetail(it) } },
        onDeleteApplication = viewModel::deleteApplication,
        onDeleteCategory = viewModel::deleteCategory,
        translucentBackground = userPreferences?.translucentBackground ?: false,
        onAppListInteraction = onAppListInteraction,
        onOpenAppUrl = { app ->
            val url = app.url
            if (url != null) {
                if (app.isLinked == true) {
                    scope.launch {
                        try {
                            isolatedAuthManager.openIsolatedLink(url)
                        } catch (e: Exception) {
                            Toast.makeText(context, "SSO bridge failed, falling back to normal tab", Toast.LENGTH_SHORT).show()
                            openUrlInCustomTab(url, context = context)
                        }
                    }
                } else {
                    openUrlInCustomTab(url, context = context)
                }
            }
        },
        isolatedAuthManager = isolatedAuthManager
    )
}

@Composable
fun ApplicationListScreen(
    uiState: ApplicationListState,
    isAdmin: Boolean,
    layoutMode: LayoutMode,
    onCommitCategoryOrder: (orderedCategoryIds: List<Long>) -> Unit,
    onMoveApplication: (appId: Long, fromCatId: Long, toCatId: Long, targetIndexInCat: Int) -> Unit,
    onSetApplicationCategories: (appId: Long, categoryIds: List<Long>) -> Unit,
    onLoadPickerCategories: () -> Unit,
    onToggleCategorySortMode: (categoryId: Long, nextMode: Category.ApplicationSortMode) -> Unit,
    onResetUserLayout: () -> Unit,
    onSaveLayoutAsGlobalDefault: () -> Unit,
    onClearError: () -> Unit,
    onClearNotice: () -> Unit,
    onRefresh: () -> Unit,
    onApplicationClick: (Application) -> Unit,
    onCategoryClick: (Category) -> Unit,
    onDeleteApplication: (id: Long) -> Unit,
    onDeleteCategory: (id: Long) -> Unit,
    translucentBackground: Boolean,
    onAppListInteraction: () -> Unit = {},
    onOpenAppUrl: (Application) -> Unit,
    isolatedAuthManager: IsolatedAuthManager
) {
    val snackbarHostState = remember { SnackbarHostState() }
    var itemToDelete by remember { mutableStateOf<Pair<String, Long?>?>(null) }
    var manageCategoriesApp by remember { mutableStateOf<Application?>(null) }
    var showResetLayoutConfirm by remember { mutableStateOf(false) }
    var showSaveDefaultConfirm by remember { mutableStateOf(false) }

    val activity = LocalActivity.current!!
    val context = LocalContext.current
    val density = LocalDensity.current
    val windowWidthSize = calculateWindowSizeClass(activity).widthSizeClass

    // --- Drag and Drop State ---
    var draggingItem by remember { mutableStateOf<DraggingItem?>(null) }
    var dropTargetInfo by remember { mutableStateOf<DropTarget?>(null) }
    var reorderingCategories by remember { mutableStateOf<List<CategoryWithApps>?>(null) }
    var lastCategorySwapAtMs by remember { mutableLongStateOf(0L) }
    var menuOpenAppId by remember { mutableStateOf<String?>(null) }
    var menuOpenOffset by remember { mutableStateOf(Offset.Zero) }

    val categoryBounds = remember { mutableStateMapOf<Long, Rect>() }
    val applicationBounds = remember { mutableStateMapOf<String, Rect>() }
    var frozenAppBounds by remember { mutableStateOf<Map<String, Rect>?>(null) }

    val listState = rememberLazyListState()
    val gridState = rememberLazyStaggeredGridState()
    var listBounds by remember { mutableStateOf<Rect?>(null) }
    var lastPointerType by remember { mutableStateOf(PointerType.Touch) }

    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) onAppListInteraction()
    }
    LaunchedEffect(gridState.isScrollInProgress) {
        if (gridState.isScrollInProgress) onAppListInteraction()
    }

    // Auto-scroll during active drag near top/bottom edges
    LaunchedEffect(draggingItem != null) {
        if (draggingItem != null) {
            while (true) {
                val state = draggingItem
                val isVisualDrag = state?.isVisualDragStarted ?: false
                if (state != null && isVisualDrag) {
                    val bounds = listBounds
                    if (bounds != null) {
                        val topEdge = bounds.top + 150f
                        val bottomEdge = bounds.bottom - 150f
                        val y = state.dragPosition.y
                        val scrollDiff = when {
                            y < topEdge -> -14f
                            y > bottomEdge -> 14f
                            else -> 0f
                        }
                        if (scrollDiff != 0f) {
                            if (windowWidthSize == WindowWidthSizeClass.Compact) {
                                if ((listState.canScrollForward && scrollDiff > 0) ||
                                    (listState.canScrollBackward && scrollDiff < 0)
                                ) {
                                    listState.animateScrollBy(scrollDiff)
                                }
                            } else {
                                if ((gridState.canScrollForward && scrollDiff > 0) ||
                                    (gridState.canScrollBackward && scrollDiff < 0)
                                ) {
                                    gridState.animateScrollBy(scrollDiff)
                                }
                            }
                        }
                    }
                }
                delay(16)
            }
        }
    }

    uiState.error?.let { msg ->
        LaunchedEffect(msg) {
            snackbarHostState.showSnackbar(message = msg)
            onClearError()
        }
    }

    uiState.notice?.let { notice ->
        val message = when (notice) {
            is UiNotice.SortModeSwitchedToCustom ->
                stringResource(R.string.sort_mode_switched_custom, notice.categoryName)
            UiNotice.LayoutResetSuccess ->
                stringResource(R.string.reset_layout_success)
            UiNotice.SavedAsGlobalDefault ->
                stringResource(R.string.save_as_default_success)
            UiNotice.BackendUnreachable ->
                stringResource(R.string.backend_status_unreachable)
        }
        LaunchedEffect(notice) {
            snackbarHostState.showSnackbar(message = message)
            onClearNotice()
        }
    }

    if (itemToDelete != null) {
        val itemType = if (itemToDelete!!.first == "Application") stringResource(id = R.string.item_type_application)
        else stringResource(id = R.string.item_type_category)
        val itemId = itemToDelete!!.second
        if (itemId != null) {
            DeleteConfirmationDialog(
                itemType = itemType,
                onConfirm = {
                    if (itemToDelete!!.first == "Application") onDeleteApplication(itemId)
                    else onDeleteCategory(itemId)
                    itemToDelete = null
                },
                onDismiss = { itemToDelete = null }
            )
        }
    }

    if (showResetLayoutConfirm) {
        AlertDialog(
            onDismissRequest = { showResetLayoutConfirm = false },
            title = { Text(stringResource(id = R.string.reset_layout)) },
            text = { Text(stringResource(id = R.string.reset_layout_confirm)) },
            confirmButton = {
                Button(onClick = {
                    showResetLayoutConfirm = false
                    onResetUserLayout()
                }) { Text(stringResource(id = R.string.ok)) }
            },
            dismissButton = {
                TextButton(onClick = { showResetLayoutConfirm = false }) {
                    Text(stringResource(id = R.string.cancel))
                }
            }
        )
    }

    if (showSaveDefaultConfirm) {
        AlertDialog(
            onDismissRequest = { showSaveDefaultConfirm = false },
            title = { Text(stringResource(id = R.string.save_as_default_layout)) },
            text = { Text(stringResource(id = R.string.save_as_default_confirm)) },
            confirmButton = {
                Button(onClick = {
                    showSaveDefaultConfirm = false
                    onSaveLayoutAsGlobalDefault()
                }) { Text(stringResource(id = R.string.save)) }
            },
            dismissButton = {
                TextButton(onClick = { showSaveDefaultConfirm = false }) {
                    Text(stringResource(id = R.string.cancel))
                }
            }
        )
    }

    manageCategoriesApp?.let { app ->
        val currentIds = remember(app.id, uiState.categories) {
            uiState.categories
                .filter { entry -> entry.applications.any { it.id == app.id } }
                .mapNotNull { it.category.id }
        }
        val availableCategories = remember(uiState.pickerCategories, uiState.categories) {
            if (uiState.pickerCategories.isNotEmpty()) uiState.pickerCategories
            else uiState.categories.map { it.category }
        }
        ManageCategoriesAlertDialog(
            app = app,
            availableCategories = availableCategories,
            initialSelectedIds = currentIds,
            onDismiss = { manageCategoriesApp = null },
            onSave = { selectedIds ->
                app.id?.let { onSetApplicationCategories(it, selectedIds) }
                manageCategoriesApp = null
            }
        )
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { padding ->
        Box(
            modifier = Modifier
                .padding(padding)
                .statusBarsPadding()
                .onGloballyPositioned { listBounds = it.boundsInRoot() }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                            val type = when {
                                event.type == PointerEventType.Scroll -> PointerType.Mouse
                                event.changes.any { it.type == PointerType.Mouse } -> PointerType.Mouse
                                event.changes.any { it.type == PointerType.Touch } -> PointerType.Touch
                                else -> null
                            }
                            if (type != null) {
                                lastPointerType = type
                            }
                        }
                    }
                }
        ) {
            Column(Modifier.fillMaxSize()) {
                val screenContent = @Composable {
                    val displayedCategories = reorderingCategories ?: uiState.filteredCategories

                    when {
                        uiState.isLoading -> FullScreenLoader()
                        displayedCategories.isEmpty() && !uiState.isRefreshing ->
                            EmptyState(uiState.searchQuery.isNotBlank())
                        else -> {
                            val onAppDragStart: (Application, Category, String, Offset, Offset, IntSize, @Composable () -> Unit) -> Unit =
                                { app, cat, key, absPos, relPos, size, composable ->
                                    VibrationHelper.vibrate(context, HapticEffect.LongClick)
                                    menuOpenAppId = null
                                    menuOpenOffset = relPos
                                    frozenAppBounds = applicationBounds.mapNotNull { (appKey, rect) ->
                                        val parts = appKey.split("_")
                                        if (parts.size >= 2) {
                                            val catId = parts[1].toLongOrNull()
                                            val catRect = catId?.let { categoryBounds[it] }
                                            if (catRect != null) appKey to rect.translate(-catRect.topLeft) else null
                                        } else null
                                    }.toMap()
                                    draggingItem = DraggingItem.App(
                                        app, cat, key, absPos, relPos, size, composable
                                    )
                                }

                            val onCategoryDragStart: (Category, Offset, Offset, IntSize, @Composable () -> Unit) -> Unit =
                                { category, absPos, relPos, size, composable ->
                                    if (uiState.isReorderEnabled) {
                                        VibrationHelper.vibrate(context, HapticEffect.DragStarted)
                                        reorderingCategories = uiState.filteredCategories
                                        lastCategorySwapAtMs = 0L
                                        draggingItem = DraggingItem.CategoryItem(category, absPos, relPos, size, composable)
                                    }
                                }

                            val onDrag: (Offset) -> Unit = { dragAmount ->
                                draggingItem?.let { state ->
                                    val nextState = when (state) {
                                        is DraggingItem.App -> {
                                            val newAccumulatedOffset = state.accumulatedOffset + dragAmount
                                            val threshold = with(density) { 20.dp.toPx() }
                                            val isVisualDrag = uiState.isReorderEnabled &&
                                                (state.isVisualDragStarted || newAccumulatedOffset.getDistance() > threshold)

                                            if (isVisualDrag && !state.isVisualDragStarted) {
                                                VibrationHelper.vibrate(context, HapticEffect.DragStarted)
                                            }

                                            state.copy(
                                                dragPosition = state.dragPosition + dragAmount,
                                                accumulatedOffset = newAccumulatedOffset,
                                                isVisualDragStarted = isVisualDrag
                                            )
                                        }
                                        is DraggingItem.CategoryItem -> {
                                            state.copy(dragPosition = state.dragPosition + dragAmount)
                                        }
                                    }
                                    draggingItem = nextState

                                    if (nextState.isVisualDragStarted) {
                                        when (nextState) {
                                            is DraggingItem.App -> {
                                                val targetCatId = categoryBounds.entries.find { (_, rect) ->
                                                    rect.contains(nextState.dragPosition)
                                                }?.key

                                                var newDropTarget: DropTarget? = null
                                                if (targetCatId != null) {
                                                    val appsInTarget = uiState.categories
                                                        .find { it.category.id == targetCatId }
                                                        ?.applications
                                                        .orEmpty()

                                                    val boundsSource = frozenAppBounds ?: applicationBounds
                                                    val targetIndex = if (appsInTarget.isEmpty()) {
                                                        0
                                                    } else {
                                                        val catRect = categoryBounds[targetCatId]
                                                        val relativeDragPos = if (frozenAppBounds != null && catRect != null) {
                                                            nextState.dragPosition - catRect.topLeft
                                                        } else {
                                                            nextState.dragPosition
                                                        }

                                                        val closestApp = appsInTarget.minByOrNull { app ->
                                                            val appKey = "app_${targetCatId}_${app.id}"
                                                            if (appKey == nextState.key) return@minByOrNull Float.MAX_VALUE
                                                            val bounds = boundsSource[appKey] ?: return@minByOrNull Float.MAX_VALUE
                                                            (bounds.center - relativeDragPos).getDistance()
                                                        }

                                                        if (closestApp != null) {
                                                            val closestKey = "app_${targetCatId}_${closestApp.id}"
                                                            val closestBounds = boundsSource[closestKey]
                                                            val closestIndex = appsInTarget.indexOf(closestApp)
                                                            if (closestBounds != null) {
                                                                val insertBefore = if (layoutMode == LayoutMode.LIST) {
                                                                    // Vertical list mode: compare Y axis!
                                                                    relativeDragPos.y < closestBounds.center.y
                                                                } else {
                                                                    // Grid mode: compare row first, then X axis
                                                                    val sameRow = abs(relativeDragPos.y - closestBounds.center.y) <
                                                                        (closestBounds.height * 0.6f).coerceAtLeast(24f)
                                                                    if (sameRow) {
                                                                        relativeDragPos.x < closestBounds.center.x
                                                                    } else {
                                                                        relativeDragPos.y < closestBounds.center.y
                                                                    }
                                                                }
                                                                if (insertBefore) closestIndex else closestIndex + 1
                                                            } else {
                                                                appsInTarget.size
                                                            }
                                                        } else {
                                                            appsInTarget.size
                                                        }
                                                    }
                                                    newDropTarget = DropTarget(targetCatId, targetIndex)
                                                }
                                                if (newDropTarget != dropTargetInfo) {
                                                    VibrationHelper.vibrate(context, HapticEffect.DragCellHover)
                                                }
                                                dropTargetInfo = newDropTarget
                                            }
                                            is DraggingItem.CategoryItem -> {
                                                // Live Android/KDE Plasma widget reflow during category drag!
                                                val draggedCatId = nextState.category.id
                                                val currentList = reorderingCategories
                                                val now = System.currentTimeMillis()
                                                if (draggedCatId != null && currentList != null && now - lastCategorySwapAtMs > 120L) {
                                                    val hoveredCatId = categoryBounds.entries.find { (catId, rect) ->
                                                        catId != draggedCatId && rect.contains(nextState.dragPosition)
                                                    }?.key

                                                    if (hoveredCatId != null) {
                                                        val fromIdx = currentList.indexOfFirst { it.category.id == draggedCatId }
                                                        val toIdx = currentList.indexOfFirst { it.category.id == hoveredCatId }
                                                        if (fromIdx != -1 && toIdx != -1 && fromIdx != toIdx) {
                                                            val mutable = currentList.toMutableList()
                                                            val moved = mutable.removeAt(fromIdx)
                                                            mutable.add(toIdx, moved)
                                                            reorderingCategories = mutable
                                                            lastCategorySwapAtMs = now
                                                            VibrationHelper.vibrate(context, HapticEffect.DragCellHover)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            val onDragEnd: () -> Unit = {
                                draggingItem?.let { state ->
                                    when (state) {
                                        is DraggingItem.App -> {
                                            if (!state.isVisualDragStarted) {
                                                menuOpenAppId = state.key
                                                menuOpenOffset = state.itemOffset
                                            } else {
                                                dropTargetInfo?.let { target ->
                                                    state.application.id?.let { appId ->
                                                        state.fromCategory.id?.let { fromCatId ->
                                                            onMoveApplication(appId, fromCatId, target.categoryId, target.index)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        is DraggingItem.CategoryItem -> {
                                            reorderingCategories?.let { finalOrder ->
                                                val orderedIds = finalOrder.mapNotNull { it.category.id }
                                                if (orderedIds.isNotEmpty()) {
                                                    onCommitCategoryOrder(orderedIds)
                                                }
                                            }
                                        }
                                    }
                                }
                                draggingItem = null
                                dropTargetInfo = null
                                reorderingCategories = null
                                frozenAppBounds = null
                            }

                            val onDragCancel: () -> Unit = {
                                draggingItem = null
                                dropTargetInfo = null
                                reorderingCategories = null
                                frozenAppBounds = null
                            }

                            val renderCategory: @Composable (CategoryWithApps, Modifier, Modifier) -> Unit =
                                { entry, baseModifier, animateModifier ->
                                    val category = entry.category
                                    val applications = entry.applications
                                    CategoryColumn(
                                        category = category,
                                        applications = applications,
                                        layoutMode = layoutMode,
                                        isAdmin = isAdmin,
                                        isReorderEnabled = uiState.isReorderEnabled,
                                        dropTargetInfo = dropTargetInfo,
                                        draggingItem = draggingItem,
                                        menuOpenAppId = menuOpenAppId,
                                        menuOpenOffset = menuOpenOffset,
                                        onMenuDismiss = { menuOpenAppId = null },
                                        onAppMenuOpen = { key, offset ->
                                            menuOpenAppId = key
                                            menuOpenOffset = offset
                                        },
                                        onCategoryClick = onCategoryClick,
                                        onDeleteCategory = { itemToDelete = "Category" to category.id },
                                        onToggleSortMode = { nextMode ->
                                            category.id?.let { onToggleCategorySortMode(it, nextMode) }
                                        },
                                        onResetLayoutClick = { showResetLayoutConfirm = true },
                                        onSaveAsDefaultClick = { showSaveDefaultConfirm = true },
                                        onApplicationClick = onApplicationClick,
                                        onManageAppCategories = { app ->
                                            onLoadPickerCategories()
                                            manageCategoriesApp = app
                                        },
                                        onDeleteApplication = { app -> itemToDelete = "Application" to app.id },
                                        onAppDragStart = onAppDragStart,
                                        onCategoryDragStart = onCategoryDragStart,
                                        onDrag = onDrag,
                                        onDragEnd = onDragEnd,
                                        onDragCancel = onDragCancel,
                                        onAppBoundsChanged = { key, rect -> applicationBounds[key] = rect },
                                        translucentBackground = translucentBackground,
                                        onOpenAppUrl = onOpenAppUrl,
                                        isolatedAuthManager = isolatedAuthManager,
                                        modifier = baseModifier
                                            .onGloballyPositioned { coords ->
                                                category.id?.let { id -> categoryBounds[id] = coords.boundsInRoot() }
                                            }
                                            .then(animateModifier)
                                    )
                                }

                            if (windowWidthSize == WindowWidthSizeClass.Compact) {
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(16.dp)
                                ) {
                                    items(displayedCategories, key = { "cat_${it.category.id}" }) { entry ->
                                        renderCategory(entry, Modifier.fillMaxWidth(), Modifier.animateItem())
                                    }
                                }
                            } else {
                                LazyVerticalStaggeredGrid(
                                    state = gridState,
                                    columns = StaggeredGridCells.Adaptive(minSize = 270.dp),
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(16.dp),
                                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                                    verticalItemSpacing = 16.dp
                                ) {
                                    items(displayedCategories, key = { "cat_${it.category.id}" }) { entry ->
                                        renderCategory(entry, Modifier.fillMaxWidth(), Modifier.animateItem())
                                    }
                                }
                            }
                        }
                    }
                }

                val canScrollBackward = remember {
                    derivedStateOf {
                        if (windowWidthSize == WindowWidthSizeClass.Compact) listState.canScrollBackward
                        else gridState.canScrollBackward
                    }
                }

                val mouseScrollFilter = remember(lastPointerType) {
                    object : NestedScrollConnection {
                        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                            if (lastPointerType == PointerType.Mouse && available.y > 0 && !canScrollBackward.value) {
                                return available
                            }
                            return Offset.Zero
                        }

                        override fun onPostScroll(
                            consumed: Offset,
                            available: Offset,
                            source: NestedScrollSource
                        ): Offset {
                            if (lastPointerType == PointerType.Mouse && available.y > 0) {
                                return available
                            }
                            return Offset.Zero
                        }

                        override suspend fun onPreFling(available: Velocity): Velocity {
                            if (lastPointerType == PointerType.Mouse && available.y > 0 && !canScrollBackward.value) {
                                return available
                            }
                            return Velocity.Zero
                        }

                        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                            if (lastPointerType == PointerType.Mouse && available.y > 0) {
                                return available
                            }
                            return Velocity.Zero
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f)) {
                    PullToRefreshBox(
                        isRefreshing = uiState.isRefreshing,
                        onRefresh = onRefresh,
                        modifier = Modifier.pointerInput(Unit) {
                            detectTapGestures(onTap = { onAppListInteraction() })
                        }
                    ) {
                        Box(Modifier.nestedScroll(mouseScrollFilter)) {
                            screenContent()
                        }
                    }
                }
            }

            // Floating lifted drag preview (full widget card for categories, lifted tile for apps)
            draggingItem?.let { state ->
                if (state.isVisualDragStarted) {
                    val targetScale = if (state is DraggingItem.CategoryItem) 1.03f else 1.08f
                    val targetElevation = if (state is DraggingItem.CategoryItem) 12.dp else 8.dp
                    val scale by animateFloatAsState(targetValue = targetScale, label = "DragScale")
                    val elevation by animateDpAsState(targetValue = targetElevation, label = "DragElevation")
                    val parentOffset = listBounds?.topLeft ?: Offset.Zero
                    Box(modifier = Modifier.fillMaxSize()) {
                        Box(
                            modifier = Modifier
                                .offset {
                                    IntOffset(
                                        (state.dragPosition.x - state.itemOffset.x - parentOffset.x).roundToInt(),
                                        (state.dragPosition.y - state.itemOffset.y - parentOffset.y).roundToInt()
                                    )
                                }
                                .zIndex(10f)
                                .graphicsLayer {
                                    scaleX = scale
                                    scaleY = scale
                                    shadowElevation = elevation.toPx()
                                    shape = RoundedCornerShape(
                                        if (state is DraggingItem.CategoryItem) 16.dp else 12.dp
                                    )
                                    clip = false
                                }
                        ) {
                            state.composable()
                        }
                    }
                }
            }
        }
    }
}

private fun Modifier.onSecondaryClick(
    key: Any?,
    onClick: (Offset) -> Unit
): Modifier = pointerInput(key) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.type == PointerEventType.Press &&
                (event.buttons.isSecondaryPressed || event.buttons.isTertiaryPressed)
            ) {
                onClick(event.changes.first().position)
                event.changes.forEach { it.consume() }
            }
        }
    }
}

@Composable
private fun CategoryColumn(
    category: Category,
    applications: List<Application>,
    layoutMode: LayoutMode,
    isAdmin: Boolean,
    isReorderEnabled: Boolean,
    dropTargetInfo: DropTarget?,
    draggingItem: DraggingItem?,
    menuOpenAppId: String?,
    menuOpenOffset: Offset,
    onMenuDismiss: () -> Unit,
    onAppMenuOpen: (String, Offset) -> Unit,
    onCategoryClick: (Category) -> Unit,
    onDeleteCategory: () -> Unit,
    onToggleSortMode: (Category.ApplicationSortMode) -> Unit,
    onResetLayoutClick: () -> Unit,
    onSaveAsDefaultClick: () -> Unit,
    onApplicationClick: (Application) -> Unit,
    onManageAppCategories: (Application) -> Unit,
    onDeleteApplication: (Application) -> Unit,
    onAppDragStart: (Application, Category, String, Offset, Offset, IntSize, @Composable () -> Unit) -> Unit,
    onCategoryDragStart: (Category, Offset, Offset, IntSize, @Composable () -> Unit) -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    onAppBoundsChanged: (key: String, bounds: Rect) -> Unit,
    modifier: Modifier = Modifier,
    translucentBackground: Boolean,
    onOpenAppUrl: (Application) -> Unit,
    isolatedAuthManager: IsolatedAuthManager
) {
    val isBeingDraggedAsCategory =
        draggingItem is DraggingItem.CategoryItem && draggingItem.category.id == category.id
    val isAppDropTarget =
        draggingItem is DraggingItem.App && dropTargetInfo?.categoryId == category.id
    val extendedColors = PortUrlThemeDefaults.extendedColors
    val cardColor = extendedColors.cardContainer
    val categorySurfaceColor = extendedColors.categoryContainer
    val primaryColor = MaterialTheme.colorScheme.primary
    val borderColor = if (isAppDropTarget) primaryColor else MaterialTheme.colorScheme.outlineVariant
    val borderWidth by animateDpAsState(if (isAppDropTarget) 2.dp else 1.dp, label = "DropTargetBorder")
    val categoryShape = RoundedCornerShape(16.dp)
    val density = LocalDensity.current

    val isGrid = layoutMode == LayoutMode.GRID
    var widgetSize by remember(category.id) { mutableStateOf(IntSize.Zero) }
    var widgetPosition by remember(category.id) { mutableStateOf(Offset.Zero) }

    Box(
        modifier = modifier
            .onGloballyPositioned {
                widgetSize = it.size
                widgetPosition = it.boundsInRoot().topLeft
            }
    ) {
        // Dashed widget drop-slot wireframe when this category widget is being dragged
        if (isBeingDraggedAsCategory) {
            Canvas(modifier = Modifier.matchParentSize()) {
                drawRoundRect(
                    color = primaryColor.copy(alpha = 0.08f),
                    cornerRadius = CornerRadius(16.dp.toPx(), 16.dp.toPx())
                )
                drawRoundRect(
                    color = primaryColor,
                    cornerRadius = CornerRadius(16.dp.toPx(), 16.dp.toPx()),
                    style = Stroke(
                        width = 2.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(18f, 12f), 0f)
                    )
                )
            }
        }

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (isBeingDraggedAsCategory) 0.15f else 1f),
            shape = categoryShape,
            color = categorySurfaceColor,
            border = BorderStroke(borderWidth, borderColor)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(0.dp)
            ) {
                CategoryHeader(
                    category = category,
                    isAdmin = isAdmin,
                    isReorderEnabled = isReorderEnabled,
                    onEditClick = { onCategoryClick(category) },
                    onDeleteClick = onDeleteCategory,
                    onToggleSortMode = onToggleSortMode,
                    onResetLayoutClick = onResetLayoutClick,
                    onSaveAsDefaultClick = onSaveAsDefaultClick,
                    onDragStart = { cat, headerAbsPos, headerRelPos, _ ->
                        val previewWidthDp = with(density) { widgetSize.width.toDp().coerceAtLeast(260.dp) }
                        val widgetOffset = headerAbsPos - widgetPosition
                        val previewComposable: @Composable () -> Unit = {
                            CategoryWidgetDragPreview(
                                category = cat,
                                applications = applications,
                                cardColor = cardColor,
                                categoryColor = categorySurfaceColor,
                                translucentBackground = translucentBackground,
                                modifier = Modifier.width(previewWidthDp)
                            )
                        }
                        onCategoryDragStart(cat, headerAbsPos, widgetOffset, widgetSize, previewComposable)
                    },
                    onDrag = onDrag,
                    onDragEnd = onDragEnd,
                    onDragCancel = onDragCancel,
                    isGhost = isBeingDraggedAsCategory
                )

                HorizontalDivider(
                    thickness = 1.dp,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.12f)
                )

                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(if (isGrid) 14.dp else 10.dp)
                ) {
                    val spacing = 12.dp
                    val minItemSize = 84.dp
                    val widthPx = with(density) { maxWidth.toPx() }
                    val spacingPx = with(density) { spacing.toPx() }
                    val minItemSizePx = with(density) { minItemSize.toPx() }
                    val numColumns = ((widthPx + spacingPx) / (minItemSizePx + spacingPx)).toInt().coerceAtLeast(1)
                    val itemWidthPx = ((widthPx - (spacingPx * (numColumns - 1))) / numColumns) - 0.5f
                    val itemWidth = with(density) { itemWidthPx.toDp() }

                    // Guard placeholder strictly to App drags (never show app placeholder during category drag!)
                    val displayItems = remember(applications, dropTargetInfo, draggingItem) {
                        val items = applications.map { CategoryDisplayItem.App(it) }.toMutableList<CategoryDisplayItem>()
                        if (draggingItem is DraggingItem.App &&
                            dropTargetInfo != null &&
                            dropTargetInfo.categoryId == category.id
                        ) {
                            val insertionIndex = dropTargetInfo.index.coerceIn(0, items.size)
                            items.add(insertionIndex, CategoryDisplayItem.Placeholder(IntSize(100, 100)))
                        }
                        items
                    }

                    if (displayItems.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 20.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = stringResource(id = R.string.empty_category_drop_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        val renderItems: @Composable () -> Unit = {
                            displayItems.forEach { item ->
                                when (item) {
                                    is CategoryDisplayItem.Placeholder -> {
                                        key("placeholder") {
                                            Box(
                                                modifier = if (isGrid) {
                                                    Modifier.width(itemWidth).height(96.dp)
                                                } else {
                                                    Modifier.fillMaxWidth().height(56.dp)
                                                }
                                            ) {
                                                Canvas(modifier = Modifier.matchParentSize()) {
                                                    drawRoundRect(
                                                        color = primaryColor.copy(alpha = 0.12f),
                                                        cornerRadius = CornerRadius(12.dp.toPx(), 12.dp.toPx())
                                                    )
                                                    drawRoundRect(
                                                        color = primaryColor,
                                                        cornerRadius = CornerRadius(12.dp.toPx(), 12.dp.toPx()),
                                                        style = Stroke(
                                                            width = 1.5.dp.toPx(),
                                                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
                                                        )
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    is CategoryDisplayItem.App -> {
                                        val application = item.application
                                        key(application.id) {
                                            val appKey = "app_${category.id}_${application.id}"
                                            var itemBounds by remember(application.id) { mutableStateOf(Offset.Zero) }
                                            var itemSize by remember(application.id) { mutableStateOf(IntSize.Zero) }
                                            val isDraggedItem = draggingItem?.key == appKey
                                            val isVisualDrag = isDraggedItem && draggingItem.isVisualDragStarted
                                            val alphaModifier = if (isVisualDrag) Modifier.alpha(0f) else Modifier
                                            val isMenuOpen = menuOpenAppId == appKey || (isDraggedItem && !isVisualDrag)

                                            Box(
                                                modifier = (if (isGrid) Modifier.width(itemWidth) else Modifier.fillMaxWidth())
                                                    .then(alphaModifier)
                                                    .onGloballyPositioned {
                                                        if (!isVisualDrag) {
                                                            itemBounds = it.boundsInRoot().topLeft
                                                            itemSize = it.size
                                                            onAppBoundsChanged(appKey, it.boundsInRoot())
                                                            if (application.isLinked == true) {
                                                                application.url?.let { url -> isolatedAuthManager.preWarm(url) }
                                                            }
                                                        }
                                                    }
                                                    .onSecondaryClick(appKey) { position ->
                                                        onAppMenuOpen(appKey, position)
                                                    }
                                                    .pointerInput(application, category, isGrid, isReorderEnabled) {
                                                        detectDragGesturesAfterLongPress(
                                                            onDragStart = { offset ->
                                                                val previewModifier = if (isGrid) {
                                                                    Modifier.size(
                                                                        with(density) { itemSize.width.toDp() },
                                                                        with(density) { itemSize.height.toDp() }
                                                                    )
                                                                } else {
                                                                    Modifier.width(with(density) { itemSize.width.toDp() })
                                                                }
                                                                val composable: @Composable () -> Unit = {
                                                                    ApplicationItem(
                                                                        application = application,
                                                                        layoutMode = layoutMode,
                                                                        isAdmin = isAdmin,
                                                                        color = cardColor,
                                                                        translucentBackground = translucentBackground,
                                                                        modifier = previewModifier
                                                                    )
                                                                }
                                                                onAppDragStart(application, category, appKey, itemBounds + offset, offset, itemSize, composable)
                                                            },
                                                            onDrag = { change, dragAmount ->
                                                                change.consume()
                                                                onDrag(dragAmount)
                                                            },
                                                            onDragEnd = onDragEnd,
                                                            onDragCancel = onDragCancel
                                                        )
                                                    }
                                            ) {
                                                ApplicationItem(
                                                    application = application,
                                                    layoutMode = layoutMode,
                                                    isAdmin = isAdmin,
                                                    onClick = { onOpenAppUrl(application) },
                                                    onManageCategoriesClick = { onManageAppCategories(application) },
                                                    onEditClick = { onApplicationClick(application) },
                                                    onDeleteClick = { onDeleteApplication(application) },
                                                    modifier = if (isGrid) Modifier.fillMaxSize() else Modifier.fillMaxWidth(),
                                                    color = cardColor,
                                                    translucentBackground = translucentBackground,
                                                    isMenuOpen = isMenuOpen,
                                                    menuOffset = menuOpenOffset,
                                                    onDismissMenu = onMenuDismiss,
                                                    enabled = !isDraggedItem
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (isGrid) {
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(spacing),
                                verticalArrangement = Arrangement.spacedBy(spacing)
                            ) {
                                renderItems()
                            }
                        } else {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                renderItems()
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CategoryWidgetDragPreview(
    category: Category,
    applications: List<Application>,
    cardColor: Color,
    categoryColor: Color,
    translucentBackground: Boolean,
    modifier: Modifier = Modifier
) {
    val previewApps = applications.take(6)
    val remaining = applications.size - previewApps.size
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = categoryColor,
        border = BorderStroke(2.dp, MaterialTheme.colorScheme.primary),
        shadowElevation = 10.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.primaryContainer)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.DragIndicator,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f),
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = category.name ?: "",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
            HorizontalDivider(
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.12f)
            )
            if (previewApps.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    previewApps.forEach { app ->
                        Surface(
                            color = if (translucentBackground) Color.Transparent else cardColor,
                            shape = RoundedCornerShape(12.dp),
                            border = if (translucentBackground) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.width(80.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                ApplicationIcon(
                                    application = app,
                                    iconSize = 28.dp
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = app.name ?: "",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                    if (remaining > 0) {
                        Text(
                            text = "+$remaining",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.align(Alignment.CenterVertically)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ApplicationItem(
    application: Application,
    layoutMode: LayoutMode,
    isAdmin: Boolean,
    color: Color,
    translucentBackground: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit = {},
    onManageCategoriesClick: () -> Unit = {},
    onEditClick: () -> Unit = {},
    onDeleteClick: () -> Unit = {},
    isGhost: Boolean = false,
    isMenuOpen: Boolean = false,
    menuOffset: Offset = Offset.Zero,
    onDismissMenu: () -> Unit = {},
    enabled: Boolean = true
) {
    Box(modifier = modifier) {
        val alpha by animateFloatAsState(targetValue = if (isGhost) 0f else 1f, label = "GhostAlpha")

        Box(
            modifier = Modifier
                .offset { IntOffset(menuOffset.x.roundToInt(), menuOffset.y.roundToInt()) }
                .size(0.dp)
        ) {
            DropdownMenu(
                expanded = isMenuOpen,
                onDismissRequest = onDismissMenu,
                shape = MaterialTheme.shapes.medium,
                offset = DpOffset(0.dp, 0.dp)
            ) {
                Column(
                    modifier = Modifier
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .fillMaxWidth()
                ) {
                    Text(
                        text = application.name ?: "",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                DropdownMenuItem(
                    text = { Text(stringResource(id = R.string.manage_categories)) },
                    onClick = {
                        onDismissMenu()
                        onManageCategoriesClick()
                    },
                    leadingIcon = { Icon(Icons.Default.Folder, contentDescription = null) }
                )
                if (isAdmin) {
                    EditDeleteMenuItems(
                        onEditClick = onEditClick,
                        onDeleteClick = onDeleteClick,
                        onDismiss = onDismissMenu
                    )
                }
            }
        }

        val cardModifier = if (layoutMode == LayoutMode.LIST) {
            Modifier.fillMaxWidth().heightIn(min = 56.dp)
        } else {
            Modifier.fillMaxWidth()
        }

        if (translucentBackground) {
            Surface(
                onClick = onClick,
                enabled = enabled && !isGhost,
                shape = RoundedCornerShape(12.dp),
                color = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = cardModifier.graphicsLayer { this.alpha = alpha }
            ) {
                if (layoutMode == LayoutMode.GRID) {
                    ApplicationGridItemContent(application, borderless = true)
                } else {
                    ApplicationListItemContent(application)
                }
            }
        } else {
            OutlinedCard(
                onClick = onClick,
                enabled = enabled && !isGhost,
                shape = RoundedCornerShape(12.dp),
                modifier = cardModifier.graphicsLayer { this.alpha = alpha },
                colors = CardDefaults.outlinedCardColors(
                    containerColor = color,
                    contentColor = MaterialTheme.colorScheme.onSurface
                ),
                border = BorderStroke(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.85f)
                )
            ) {
                if (layoutMode == LayoutMode.GRID) {
                    ApplicationGridItemContent(application, borderless = false)
                } else {
                    ApplicationListItemContent(application)
                }
            }
        }
    }
}

@Composable
private fun ApplicationIcon(
    application: Application,
    iconSize: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier
) {
    org.friesoft.porturl.ui.components.AppIcon(
        name = application.name,
        iconUrl = application.iconUrl,
        size = iconSize,
        modifier = modifier
    )
}

@Composable
private fun ApplicationListItemContent(application: Application) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ApplicationIcon(
            application = application,
            iconSize = 32.dp
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = application.name ?: "",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (!application.url.isNullOrBlank()) {
                Text(
                    text = application.url,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (application.isLinked == true) {
            Icon(
                imageVector = Icons.Default.Shield,
                contentDescription = stringResource(id = R.string.app_list_linked_badge_description),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun ApplicationGridItemContent(application: Application, borderless: Boolean) {
    val badgeBg = if (borderless) {
        PortUrlThemeDefaults.extendedColors.categoryContainer
    } else {
        PortUrlThemeDefaults.extendedColors.cardContainer
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = if (borderless) 10.dp else 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box {
            ApplicationIcon(
                application = application,
                iconSize = if (borderless) 44.dp else 40.dp
            )
            if (application.isLinked == true) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = 4.dp, y = 4.dp)
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(badgeBg)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Shield,
                        contentDescription = stringResource(id = R.string.app_list_linked_badge_description),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = application.name ?: "",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
fun CategoryHeader(
    category: Category,
    isAdmin: Boolean,
    isReorderEnabled: Boolean,
    onEditClick: () -> Unit,
    onDeleteClick: () -> Unit,
    onToggleSortMode: (Category.ApplicationSortMode) -> Unit,
    onResetLayoutClick: () -> Unit,
    onSaveAsDefaultClick: () -> Unit,
    onDragStart: (Category, Offset, Offset, IntSize) -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    isGhost: Boolean = false
) {
    var menuExpanded by remember { mutableStateOf(false) }
    var menuOpenViaButton by remember { mutableStateOf(false) }
    var menuPressPosition by remember { mutableStateOf(Offset.Zero) }
    var isExpanded by remember { mutableStateOf(false) }
    var headerSize by remember(category.id) { mutableStateOf(IntSize.Zero) }
    var headerPosition by remember(category.id) { mutableStateOf(Offset.Zero) }
    val canModifyCategory = category.isPersonal == true || isAdmin
    val isAlphabetical = category.applicationSortMode == Category.ApplicationSortMode.ALPHABETICAL
    val headerBg = MaterialTheme.colorScheme.primaryContainer
    val headerContent = MaterialTheme.colorScheme.onPrimaryContainer

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(headerBg)
            .onGloballyPositioned {
                headerSize = it.size
                headerPosition = it.boundsInRoot().topLeft
            }
            .onSecondaryClick(category.id) { position ->
                menuPressPosition = position
                menuOpenViaButton = false
                menuExpanded = true
            }
            .pointerInput(category, isReorderEnabled) {
                if (isReorderEnabled) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { offset ->
                            onDragStart(category, headerPosition + offset, offset, headerSize)
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            onDrag(dragAmount)
                        },
                        onDragEnd = onDragEnd,
                        onDragCancel = onDragCancel
                    )
                }
            }
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            if (isReorderEnabled) {
                Icon(
                    imageVector = Icons.Default.DragIndicator,
                    contentDescription = null,
                    tint = headerContent.copy(alpha = 0.72f),
                    modifier = Modifier.size(20.dp).padding(end = 4.dp)
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clickable(
                        enabled = !category.description.isNullOrBlank() && !isGhost,
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { isExpanded = !isExpanded }
                    )
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = category.name ?: "",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = headerContent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (category.isPersonal == true) {
                        Surface(
                            color = headerContent.copy(alpha = 0.12f),
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(1.dp, headerContent.copy(alpha = 0.22f))
                        ) {
                            Text(
                                text = stringResource(id = R.string.personal_category_badge),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = headerContent,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                if (!category.description.isNullOrBlank()) {
                    Text(
                        text = category.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = headerContent.copy(alpha = 0.78f),
                        maxLines = if (isExpanded) Int.MAX_VALUE else 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(Modifier.width(4.dp))
            Box {
                IconButton(onClick = {
                    menuOpenViaButton = true
                    menuExpanded = true
                }) {
                    Icon(
                        Icons.Default.MoreVert,
                        contentDescription = stringResource(id = R.string.edit_mode_description),
                        tint = headerContent
                    )
                }

                if (menuOpenViaButton) {
                    CategoryDropdownMenu(
                        expanded = menuExpanded,
                        onDismiss = { menuExpanded = false },
                        offset = DpOffset(x = (-16).dp, y = 0.dp),
                        isAlphabetical = isAlphabetical,
                        canModifyCategory = canModifyCategory,
                        isAdmin = isAdmin,
                        onToggleSortMode = {
                            onToggleSortMode(
                                if (isAlphabetical) Category.ApplicationSortMode.CUSTOM
                                else Category.ApplicationSortMode.ALPHABETICAL
                            )
                        },
                        onEditClick = onEditClick,
                        onDeleteClick = onDeleteClick,
                        onResetLayoutClick = onResetLayoutClick,
                        onSaveAsDefaultClick = onSaveAsDefaultClick
                    )
                }
            }
        }

        if (menuExpanded && !menuOpenViaButton) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(menuPressPosition.x.roundToInt(), menuPressPosition.y.roundToInt()) }
                    .size(0.dp)
            ) {
                CategoryDropdownMenu(
                    expanded = menuExpanded,
                    onDismiss = { menuExpanded = false },
                    offset = DpOffset(0.dp, 0.dp),
                    isAlphabetical = isAlphabetical,
                    canModifyCategory = canModifyCategory,
                    isAdmin = isAdmin,
                    onToggleSortMode = {
                        onToggleSortMode(
                            if (isAlphabetical) Category.ApplicationSortMode.CUSTOM
                            else Category.ApplicationSortMode.ALPHABETICAL
                        )
                    },
                    onEditClick = onEditClick,
                    onDeleteClick = onDeleteClick,
                    onResetLayoutClick = onResetLayoutClick,
                    onSaveAsDefaultClick = onSaveAsDefaultClick
                )
            }
        }
    }
}

@Composable
private fun CategoryDropdownMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    offset: DpOffset,
    isAlphabetical: Boolean,
    canModifyCategory: Boolean,
    isAdmin: Boolean,
    onToggleSortMode: () -> Unit,
    onEditClick: () -> Unit,
    onDeleteClick: () -> Unit,
    onResetLayoutClick: () -> Unit,
    onSaveAsDefaultClick: () -> Unit
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.medium,
        offset = offset
    ) {
        DropdownMenuItem(
            text = {
                Text(
                    stringResource(
                        id = if (isAlphabetical) R.string.switch_to_custom else R.string.switch_to_alphabetical
                    )
                )
            },
            onClick = {
                onDismiss()
                onToggleSortMode()
            },
            leadingIcon = { Icon(Icons.Default.SortByAlpha, contentDescription = null) }
        )
        if (canModifyCategory) {
            EditDeleteMenuItems(
                onEditClick = onEditClick,
                onDeleteClick = onDeleteClick,
                onDismiss = onDismiss
            )
        }
        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
        DropdownMenuItem(
            text = { Text(stringResource(id = R.string.reset_layout)) },
            onClick = {
                onDismiss()
                onResetLayoutClick()
            },
            leadingIcon = { Icon(Icons.Default.Refresh, contentDescription = null) }
        )
        if (isAdmin) {
            DropdownMenuItem(
                text = { Text(stringResource(id = R.string.save_as_default_layout)) },
                onClick = {
                    onDismiss()
                    onSaveAsDefaultClick()
                },
                leadingIcon = { Icon(Icons.Default.Save, contentDescription = null) }
            )
        }
    }
}

@Composable
private fun ManageCategoriesAlertDialog(
    app: Application,
    availableCategories: List<Category>,
    initialSelectedIds: List<Long>,
    onDismiss: () -> Unit,
    onSave: (List<Long>) -> Unit
) {
    var selectedIds by remember(app.id, initialSelectedIds) {
        mutableStateOf(initialSelectedIds.toSet())
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = "${stringResource(id = R.string.manage_categories)} — ${app.name ?: ""}")
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(id = R.string.manage_categories_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                availableCategories.forEach { cat ->
                    val catId = cat.id ?: return@forEach
                    val checked = selectedIds.contains(catId)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                selectedIds = if (checked) selectedIds - catId else selectedIds + catId
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { isChecked ->
                                selectedIds = if (isChecked) selectedIds + catId else selectedIds - catId
                            }
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = cat.name ?: "",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        if (cat.isPersonal == true) {
                            Text(
                                text = stringResource(id = R.string.personal_category_badge),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
                if (selectedIds.isEmpty()) {
                    Text(
                        text = stringResource(id = R.string.select_at_least_one_category),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = selectedIds.isNotEmpty(),
                onClick = { onSave(selectedIds.toList()) }
            ) {
                Text(stringResource(id = R.string.save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(id = R.string.cancel))
            }
        }
    )
}

@Composable
private fun EditDeleteMenuItems(
    onEditClick: () -> Unit,
    onDeleteClick: () -> Unit,
    onDismiss: () -> Unit
) {
    DropdownMenuItem(
        text = { Text(stringResource(id = R.string.edit_button_text)) },
        onClick = {
            onDismiss()
            onEditClick()
        },
        leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) }
    )
    DropdownMenuItem(
        text = { Text(stringResource(id = R.string.delete_button_text)) },
        onClick = {
            onDismiss()
            onDeleteClick()
        },
        leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) }
    )
}

private fun openUrlInCustomTab(url: String, context: android.content.Context) {
    try {
        val validUrl = if (!url.startsWith("http://") && !url.startsWith("https://")) "http://$url" else url
        CustomTabsIntent.Builder().build().launchUrl(context, validUrl.toUri())
    } catch (e: ActivityNotFoundException) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
        } catch (e2: Exception) { }
    }
}

@Composable
private fun FullScreenLoader() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

@Composable
private fun EmptyState(isSearchActive: Boolean) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = if (isSearchActive) stringResource(id = R.string.empty_state_no_results) else stringResource(id = R.string.empty_state_no_items),
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(16.dp)
        )
    }
}

@Composable
private fun DeleteConfirmationDialog(
    itemType: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(id = R.string.delete_dialog_title, itemType)) },
        text = { Text(stringResource(id = R.string.delete_dialog_text, itemType)) },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
            ) { Text(stringResource(id = R.string.delete_button_text)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(id = R.string.cancel)) } }
    )
}
