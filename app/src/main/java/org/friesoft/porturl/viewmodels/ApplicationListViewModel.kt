package org.friesoft.porturl.viewmodels

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.friesoft.porturl.client.model.Application
import org.friesoft.porturl.client.model.Category
import org.friesoft.porturl.client.model.CategoryReorderRequest
import org.friesoft.porturl.client.model.MoveApplicationRequest
import org.friesoft.porturl.client.model.UpdateCategorySortModeRequest
import org.friesoft.porturl.data.auth.AuthService
import org.friesoft.porturl.data.network.BackendConnectivityMonitor
import org.friesoft.porturl.data.network.ReachabilityState
import org.friesoft.porturl.data.repository.AdminRepository
import org.friesoft.porturl.data.repository.ApplicationRepository
import org.friesoft.porturl.data.repository.CategoryRepository
import javax.inject.Inject

/**
 * Single source of truth for a category widget and its ordered applications.
 */
data class CategoryWithApps(
    val category: Category,
    val applications: List<Application> = emptyList()
)

sealed class UiNotice {
    data class SortModeSwitchedToCustom(val categoryName: String) : UiNotice()
    object LayoutResetSuccess : UiNotice()
    object SavedAsGlobalDefault : UiNotice()
    object BackendUnreachable : UiNotice()
}

/**
 * Complete state of the Application List screen.
 */
data class ApplicationListState(
    val categories: List<CategoryWithApps> = emptyList(),
    val pickerCategories: List<Category> = emptyList(),
    val searchQuery: String = "",
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val error: String? = null,
    val notice: UiNotice? = null
) {
    val isReorderEnabled: Boolean
        get() = searchQuery.isBlank()

    val filteredCategories: List<CategoryWithApps>
        get() {
            if (searchQuery.isBlank()) return categories
            val q = searchQuery.lowercase()
            return categories.mapNotNull { entry ->
                val catMatches = entry.category.name?.lowercase()?.contains(q) == true
                val matchingApps = if (catMatches) {
                    entry.applications
                } else {
                    entry.applications.filter { app ->
                        app.name?.lowercase()?.contains(q) == true ||
                            app.url?.lowercase()?.contains(q) == true
                    }
                }
                if (catMatches || matchingApps.isNotEmpty()) {
                    entry.copy(applications = matchingApps)
                } else {
                    null
                }
            }
        }
}

@HiltViewModel
class ApplicationListViewModel @Inject constructor(
    private val applicationRepository: ApplicationRepository,
    private val categoryRepository: CategoryRepository,
    private val adminRepository: AdminRepository,
    private val authService: AuthService,
    private val connectivityMonitor: BackendConnectivityMonitor
) : ViewModel() {

    private val _uiState = MutableStateFlow(ApplicationListState())
    val uiState = _uiState.asStateFlow()

    init {
        loadData()
    }

    fun onSearchQueryChanged(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun clearError() {
        _uiState.update { it.copy(error = null) }
    }

    fun clearNotice() {
        _uiState.update { it.copy(notice = null) }
    }

    fun clearData() {
        Log.d("AppListViewModel", "Clearing data")
        _uiState.update {
            it.copy(
                categories = emptyList(),
                pickerCategories = emptyList(),
                error = null,
                notice = null
            )
        }
    }

    fun refreshData() {
        if (_uiState.value.isRefreshing) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true, error = null) }
            try {
                if (connectivityMonitor.status.value.state != ReachabilityState.REACHABLE) {
                    val reachable = connectivityMonitor.checkNowAndAwait(
                        allowAutoVpn = true,
                        resetCooldown = true
                    )
                    if (!reachable) {
                        _uiState.update { it.copy(notice = UiNotice.BackendUnreachable) }
                        return@launch
                    }
                }
                authService.forceTokenRefresh()
                loadAllItemsFromRepositories()
            } catch (e: Exception) {
                Log.e("AppListViewModel", "Failed to refresh data", e)
                if (connectivityMonitor.status.value.state != ReachabilityState.REACHABLE) {
                    _uiState.update { it.copy(notice = UiNotice.BackendUnreachable) }
                } else {
                    _uiState.update { it.copy(error = "Failed to refresh data: ${e.localizedMessage}") }
                }
            } finally {
                _uiState.update { it.copy(isRefreshing = false) }
            }
        }
    }

    private fun loadData() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            try {
                if (connectivityMonitor.status.value.state == ReachabilityState.UNREACHABLE) {
                    _uiState.update { it.copy(notice = UiNotice.BackendUnreachable) }
                    return@launch
                }
                loadAllItemsFromRepositories()
            } catch (e: Exception) {
                Log.e("AppListViewModel", "Failed to load data", e)
                if (connectivityMonitor.status.value.state != ReachabilityState.REACHABLE) {
                    _uiState.update { it.copy(notice = UiNotice.BackendUnreachable) }
                } else {
                    _uiState.update { it.copy(error = "Failed to load data: ${e.localizedMessage}") }
                }
            } finally {
                _uiState.update { it.copy(isLoading = false) }
            }
        }
    }

    private suspend fun loadAllItemsFromRepositories() = coroutineScope {
        val fetchedCategories = categoryRepository.getAllCategories(includeEmpty = false)
            .sortedWith(compareBy<Category> { it.sortOrder ?: Int.MAX_VALUE }.thenBy { it.id ?: Long.MAX_VALUE })

        val loadedEntries = fetchedCategories.map { cat ->
            async {
                val catId = cat.id
                val apps = if (catId != null) {
                    try {
                        categoryRepository.getApplicationsByCategory(catId)
                    } catch (e: Exception) {
                        Log.e("AppListViewModel", "Failed to load apps for category $catId", e)
                        emptyList()
                    }
                } else {
                    emptyList()
                }
                CategoryWithApps(cat, apps)
            }
        }.awaitAll()

        _uiState.update { it.copy(categories = loadedEntries) }
    }

    fun loadCategoriesForPicker() {
        viewModelScope.launch {
            try {
                val all = categoryRepository.getAllCategories(includeEmpty = true)
                    .sortedWith(compareBy<Category> { it.sortOrder ?: Int.MAX_VALUE }.thenBy { it.id ?: Long.MAX_VALUE })
                _uiState.update { it.copy(pickerCategories = all) }
            } catch (e: Exception) {
                Log.e("AppListViewModel", "Failed to load picker categories", e)
            }
        }
    }

    /**
     * Commits a full reordered list of category IDs (from live widget drag-and-drop).
     * Snapshots previous order and rolls back cleanly on any API error.
     */
    fun commitCategoryOrder(orderedCategoryIds: List<Long>) {
        val snapshot = _uiState.value.categories
        val byId = snapshot.associateBy { it.category.id }
        val reordered = orderedCategoryIds.mapNotNull { byId[it] }.toMutableList()
        // Append any categories not in orderedCategoryIds defensively
        snapshot.forEach { entry ->
            if (entry.category.id != null && !orderedCategoryIds.contains(entry.category.id)) {
                reordered.add(entry)
            }
        }
        val withUpdatedSortOrder = reordered.mapIndexed { index, entry ->
            entry.copy(category = entry.category.copy(sortOrder = index))
        }

        if (withUpdatedSortOrder.map { it.category.id } == snapshot.map { it.category.id }) {
            return
        }

        _uiState.update { it.copy(categories = withUpdatedSortOrder, error = null) }

        val requests = withUpdatedSortOrder.mapIndexedNotNull { index, entry ->
            entry.category.id?.let { id -> CategoryReorderRequest(id = id, sortOrder = index) }
        }

        viewModelScope.launch {
            try {
                categoryRepository.reorderCategories(requests)
            } catch (e: Exception) {
                Log.e("AppListViewModel", "Failed to persist category order", e)
                _uiState.update {
                    it.copy(
                        categories = snapshot,
                        error = "Failed to save category order: ${e.localizedMessage ?: "Server error"}"
                    )
                }
            }
        }
    }

    /**
     * Reorders an application within the same category or moves it to another category.
     * - Handles index adjustment safely (no off-by-one / out-of-bounds).
     * - Auto-switches ALPHABETICAL -> CUSTOM on intra-category reorder with user notice.
     * - Rolls back cleanly to pre-drag snapshot on any HTTP/network error.
     */
    fun moveApplication(appId: Long?, fromCatId: Long, toCatId: Long, targetIndexInCat: Int) {
        if (appId == null || appId == -1L) return

        val snapshot = _uiState.value.categories
        val fromEntry = snapshot.find { it.category.id == fromCatId } ?: return
        val toEntry = snapshot.find { it.category.id == toCatId } ?: return

        val appIndex = fromEntry.applications.indexOfFirst { it.id == appId }
        if (appIndex == -1) return
        val movingApp = fromEntry.applications[appIndex]

        if (fromCatId == toCatId) {
            val mutableApps = fromEntry.applications.toMutableList()
            mutableApps.removeAt(appIndex)
            val adjustedTarget = if (targetIndexInCat > appIndex) {
                targetIndexInCat - 1
            } else {
                targetIndexInCat
            }.coerceIn(0, mutableApps.size)

            if (adjustedTarget == appIndex) return
            mutableApps.add(adjustedTarget, movingApp)

            val wasAlphabetical = fromEntry.category.applicationSortMode == Category.ApplicationSortMode.ALPHABETICAL
            val updatedCategory = if (wasAlphabetical) {
                fromEntry.category.copy(applicationSortMode = Category.ApplicationSortMode.CUSTOM)
            } else {
                fromEntry.category
            }

            val updatedList = snapshot.map { entry ->
                if (entry.category.id == fromCatId) {
                    CategoryWithApps(updatedCategory, mutableApps)
                } else {
                    entry
                }
            }

            _uiState.update {
                it.copy(
                    categories = updatedList,
                    error = null,
                    notice = if (wasAlphabetical) {
                        UiNotice.SortModeSwitchedToCustom(fromEntry.category.name ?: "")
                    } else {
                        it.notice
                    }
                )
            }

            viewModelScope.launch {
                try {
                    val orderedIds = mutableApps.mapNotNull { it.id }
                    val serverCat = categoryRepository.reorderApplicationsInCategory(toCatId, orderedIds)
                    if (serverCat != null) {
                        _uiState.update { state ->
                            state.copy(
                                categories = state.categories.map { entry ->
                                    if (entry.category.id == toCatId) {
                                        entry.copy(category = entry.category.copy(applicationSortMode = serverCat.applicationSortMode))
                                    } else {
                                        entry
                                    }
                                }
                            )
                        }
                    }
                } catch (e: Exception) {
                    Log.e("AppListViewModel", "Failed to reorder application", e)
                    _uiState.update {
                        it.copy(
                            categories = snapshot,
                            error = "Failed to save application order: ${e.localizedMessage ?: "Server error"}"
                        )
                    }
                }
            }
            return
        }

        // Cross-category move
        val updatedFromApps = fromEntry.applications.toMutableList().apply { removeAt(appIndex) }
        val updatedToApps = toEntry.applications.toMutableList()
        val existingInTarget = updatedToApps.indexOfFirst { it.id == appId }
        if (existingInTarget != -1) {
            updatedToApps.removeAt(existingInTarget)
        }
        val clampedTarget = targetIndexInCat.coerceIn(0, updatedToApps.size)
        updatedToApps.add(clampedTarget, movingApp)

        val updatedList = snapshot.map { entry ->
            when (entry.category.id) {
                fromCatId -> entry.copy(applications = updatedFromApps)
                toCatId -> entry.copy(applications = updatedToApps)
                else -> entry
            }
        }
        _uiState.update { it.copy(categories = updatedList, error = null) }

        viewModelScope.launch {
            try {
                val updatedTargetCat = applicationRepository.moveApplication(
                    appId,
                    MoveApplicationRequest(
                        fromCategoryId = fromCatId,
                        toCategoryId = toCatId,
                        targetIndex = clampedTarget
                    )
                )
                // If target is alphabetical, re-fetch its server-sorted order
                val effectiveMode = updatedTargetCat?.applicationSortMode ?: toEntry.category.applicationSortMode
                if (effectiveMode == Category.ApplicationSortMode.ALPHABETICAL) {
                    val refreshedApps = categoryRepository.getApplicationsByCategory(toCatId)
                    _uiState.update { state ->
                        state.copy(
                            categories = state.categories.map { entry ->
                                if (entry.category.id == toCatId) entry.copy(applications = refreshedApps) else entry
                            }
                        )
                    }
                }
            } catch (e: Exception) {
                Log.e("AppListViewModel", "Failed to move application", e)
                _uiState.update {
                    it.copy(
                        categories = snapshot,
                        error = "Failed to move application: ${e.localizedMessage ?: "Server error"}"
                    )
                }
            }
        }
    }

    fun setApplicationCategories(appId: Long, categoryIds: List<Long>) {
        if (categoryIds.isEmpty()) return
        viewModelScope.launch {
            try {
                applicationRepository.setApplicationCategories(appId, categoryIds)
                loadAllItemsFromRepositories()
            } catch (e: Exception) {
                Log.e("AppListViewModel", "Failed to update application categories", e)
                _uiState.update { it.copy(error = "Failed to update categories: ${e.localizedMessage ?: "Server error"}") }
            }
        }
    }

    fun toggleCategorySortMode(categoryId: Long, nextMode: Category.ApplicationSortMode) {
        viewModelScope.launch {
            try {
                val reqMode = when (nextMode) {
                    Category.ApplicationSortMode.ALPHABETICAL -> UpdateCategorySortModeRequest.ApplicationSortMode.ALPHABETICAL
                    Category.ApplicationSortMode.CUSTOM -> UpdateCategorySortModeRequest.ApplicationSortMode.CUSTOM
                }
                val updated = categoryRepository.updateCategorySortMode(categoryId, reqMode)
                val refreshedApps = categoryRepository.getApplicationsByCategory(categoryId)
                _uiState.update { state ->
                    state.copy(
                        categories = state.categories.map { entry ->
                            if (entry.category.id == categoryId) {
                                entry.copy(
                                    category = updated ?: entry.category.copy(applicationSortMode = nextMode),
                                    applications = refreshedApps
                                )
                            } else {
                                entry
                            }
                        }
                    )
                }
            } catch (e: Exception) {
                Log.e("AppListViewModel", "Failed to toggle category sort mode", e)
                _uiState.update { it.copy(error = "Failed to update sort mode: ${e.localizedMessage ?: "Server error"}") }
            }
        }
    }

    fun resetUserLayout() {
        viewModelScope.launch {
            try {
                categoryRepository.resetUserLayout()
                loadAllItemsFromRepositories()
                _uiState.update { it.copy(notice = UiNotice.LayoutResetSuccess) }
            } catch (e: Exception) {
                Log.e("AppListViewModel", "Failed to reset layout", e)
                _uiState.update { it.copy(error = "Failed to reset layout: ${e.localizedMessage ?: "Server error"}") }
            }
        }
    }

    fun saveLayoutAsGlobalDefault() {
        viewModelScope.launch {
            try {
                adminRepository.saveLayoutAsGlobalDefault()
                _uiState.update { it.copy(notice = UiNotice.SavedAsGlobalDefault) }
            } catch (e: Exception) {
                Log.e("AppListViewModel", "Failed to save global default layout", e)
                _uiState.update { it.copy(error = "Failed to save global default layout: ${e.localizedMessage ?: "Server error"}") }
            }
        }
    }

    fun deleteApplication(id: Long) {
        viewModelScope.launch {
            try {
                applicationRepository.deleteApplication(id)
                refreshData()
            } catch (e: Exception) {
                _uiState.update { it.copy(error = "Failed to delete application.") }
            }
        }
    }

    fun deleteCategory(id: Long) {
        viewModelScope.launch {
            try {
                categoryRepository.deleteCategory(id)
                refreshData()
            } catch (e: Exception) {
                _uiState.update { it.copy(error = "Failed to delete category.") }
            }
        }
    }
}
