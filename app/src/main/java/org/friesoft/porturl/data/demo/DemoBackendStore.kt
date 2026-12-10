package org.friesoft.porturl.data.demo

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.friesoft.porturl.client.model.Application
import org.friesoft.porturl.client.model.ApplicationCreateRequest
import org.friesoft.porturl.client.model.ApplicationExport
import org.friesoft.porturl.client.model.ApplicationUpdateRequest
import org.friesoft.porturl.client.model.ApplicationWithRolesDto
import org.friesoft.porturl.client.model.Branding
import org.friesoft.porturl.client.model.BrandingExport
import org.friesoft.porturl.client.model.BrandingUpdateRequest
import org.friesoft.porturl.client.model.Category
import org.friesoft.porturl.client.model.CategoryExport
import org.friesoft.porturl.client.model.CategoryReorderRequest
import org.friesoft.porturl.client.model.CreateAuthTicket200Response
import org.friesoft.porturl.client.model.ExportData
import org.friesoft.porturl.client.model.FaviconFetchRequest
import org.friesoft.porturl.client.model.IconCatalogEntry
import org.friesoft.porturl.client.model.IconFetchRequest
import org.friesoft.porturl.client.model.ImageUploadResponse
import org.friesoft.porturl.client.model.KeycloakClientDto
import org.friesoft.porturl.client.model.MoveApplicationRequest
import org.friesoft.porturl.client.model.UpdateCategorySortModeRequest
import org.friesoft.porturl.client.model.User
import org.friesoft.porturl.client.model.UserUpdateRequest
import org.friesoft.porturl.data.repository.AppConfig
import org.friesoft.porturl.data.repository.AuthInfo
import org.friesoft.porturl.data.repository.BuildInfo
import org.friesoft.porturl.data.repository.TelemetryInfo
import org.friesoft.porturl.data.repository.toBrandingInfo
import retrofit2.Response
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * In-memory, thread-safe mock backend backing offline Demo Mode.
 * Mirrors porturl-backend's domain rules (category layouts, role-based app visibility,
 * user/role CRUD, branding overrides, icon catalog, and YAML export/import).
 */
@Singleton
class DemoBackendStore @Inject constructor(
    private val demoModeManager: DemoModeManager,
    private val imageStore: DemoImageStore
) {
    private val mutex = Mutex()

    private data class StoredCategory(
        val id: Long,
        val name: String,
        val description: String?,
        val sortOrder: Int,
        val applicationSortMode: Category.ApplicationSortMode,
        val appIds: MutableList<Long>
    )

    private data class StoredApplication(
        val id: Long,
        val name: String,
        val url: String,
        val icon: String?,
        val clientId: String?,
        val realm: String?,
        val availableRoles: MutableList<String>
    )

    private data class StoredUser(
        val id: Long,
        val username: String,
        val email: String?,
        val firstName: String?,
        val lastName: String?,
        val providerUserId: String,
        val image: String?,
        val roles: MutableSet<String>
    )

    private data class UserLayoutOverride(
        val categoryOrder: MutableList<Long>,
        val categoryAppIds: MutableMap<Long, MutableList<Long>>,
        val categorySortModes: MutableMap<Long, Category.ApplicationSortMode>
    )

    private var nextCategoryId = 1L
    private var nextAppId = 1L
    private var nextUserId = 1L

    private val categories = LinkedHashMap<Long, StoredCategory>()
    private val applications = LinkedHashMap<Long, StoredApplication>()
    private val users = LinkedHashMap<Long, StoredUser>()
    private val userLayouts = LinkedHashMap<Long, UserLayoutOverride>()
    private var branding: Branding = defaultDemoBranding()

    private var adminUserId: Long = 1L
    private var standardUserId: Long = 2L

    private val mockRealms = listOf("demo-homelab", "master")
    private val mockRealmClients = mapOf(
        "demo-homelab" to listOf(
            KeycloakClientDto(id = "kc-1", clientId = "grafana", name = "Grafana"),
            KeycloakClientDto(id = "kc-2", clientId = "nextcloud", name = "Nextcloud"),
            KeycloakClientDto(id = "kc-3", clientId = "immich", name = "Immich"),
            KeycloakClientDto(id = "kc-4", clientId = "gitea", name = "Gitea"),
            KeycloakClientDto(id = "kc-5", clientId = "uptime-kuma", name = "Uptime Kuma"),
            KeycloakClientDto(id = "kc-6", clientId = "bookstack", name = "BookStack"),
            KeycloakClientDto(id = "kc-7", clientId = "portainer", name = "Portainer")
        ),
        "master" to listOf(
            KeycloakClientDto(id = "kc-m1", clientId = "security-admin-console", name = "Admin Console"),
            KeycloakClientDto(id = "kc-m2", clientId = "portainer", name = "Portainer")
        )
    )

    private val iconCatalog = listOf(
        IconCatalogEntry("grafana", "Grafana", imageUrl("grafana.svg"), "svg", "Monitoring"),
        IconCatalogEntry("prometheus", "Prometheus", imageUrl("prometheus.svg"), "svg", "Monitoring"),
        IconCatalogEntry("uptime", "Uptime Kuma", imageUrl("uptime.svg"), "svg", "Monitoring"),
        IconCatalogEntry("nextcloud", "Nextcloud", imageUrl("nextcloud.svg"), "svg", "Cloud"),
        IconCatalogEntry("immich", "Immich", imageUrl("immich.svg"), "svg", "Media"),
        IconCatalogEntry("paperless", "Paperless-ngx", imageUrl("paperless.svg"), "svg", "Productivity"),
        IconCatalogEntry("jellyfin", "Jellyfin", imageUrl("jellyfin.svg"), "svg", "Media"),
        IconCatalogEntry("homeassistant", "Home Assistant", imageUrl("homeassistant.svg"), "svg", "Smart Home"),
        IconCatalogEntry("gitea", "Gitea", imageUrl("gitea.svg"), "svg", "Development"),
        IconCatalogEntry("vaultwarden", "Vaultwarden", imageUrl("vaultwarden.svg"), "svg", "Security"),
        IconCatalogEntry("bookstack", "BookStack", imageUrl("bookstack.svg"), "svg", "Documentation"),
        IconCatalogEntry("portainer", "Portainer", imageUrl("portainer.svg"), "svg", "Infrastructure"),
        IconCatalogEntry("porturl-demo", "PortUrl", imageUrl("porturl-demo.svg"), "svg", "Dashboard"),
        IconCatalogEntry("generic-web", "Web App", imageUrl("generic-web.svg"), "svg", "General")
    )

    init {
        seedLocked()
    }

    suspend fun reset() = mutex.withLock {
        imageStore.clear()
        seedLocked()
    }

    fun getAppConfigSnapshot(): AppConfig = AppConfig(
        auth = AuthInfo(issuerUri = DemoModeManager.DEMO_ISSUER_URI),
        build = BuildInfo(version = DemoModeManager.DEMO_VERSION),
        telemetry = TelemetryInfo(enabled = false, healthy = false),
        branding = branding.toBrandingInfo()
    )

    // --- Category API ---

    suspend fun findAllCategories(includeEmpty: Boolean): Response<List<Category>> = mutex.withLock {
        val currentUser = activeUserLocked()
        val visibleAppIds = visibleApplicationIdsLocked(currentUser)
        val orderedIds = resolveCategoryOrderLocked(currentUser.id)
        val layout = userLayouts[currentUser.id]

        val result = orderedIds.mapIndexedNotNull { idx, catId ->
            val cat = categories[catId] ?: return@mapIndexedNotNull null
            val catAppIds = layout?.categoryAppIds?.get(catId) ?: cat.appIds
            val hasVisibleApps = catAppIds.any { it in visibleAppIds }
            if (!includeEmpty && !hasVisibleApps && !isAdminUser(currentUser)) {
                return@mapIndexedNotNull null
            }
            if (!includeEmpty && !hasVisibleApps && isAdminUser(currentUser) && catAppIds.isEmpty()) {
                return@mapIndexedNotNull null
            }
            cat.toDto(
                sortOrderOverride = idx,
                sortModeOverride = layout?.categorySortModes?.get(catId)
            )
        }
        Response.success(result)
    }

    suspend fun findCategoryById(id: Long): Response<Category> = mutex.withLock {
        val cat = categories[id] ?: return@withLock errorResponse(404, "Category not found")
        val layout = userLayouts[activeUserLocked().id]
        Response.success(cat.toDto(sortModeOverride = layout?.categorySortModes?.get(id)))
    }

    suspend fun addCategory(category: Category): Response<Category> = mutex.withLock {
        val name = category.name?.trim().orEmpty()
        if (name.isEmpty()) return@withLock errorResponse(400, "Category name is required")
        if (categories.values.any { it.name.equals(name, ignoreCase = true) }) {
            return@withLock errorResponse(409, "Category already exists")
        }
        val id = nextCategoryId++
        val stored = StoredCategory(
            id = id,
            name = name,
            description = category.description?.trim()?.ifBlank { null },
            sortOrder = category.sortOrder ?: categories.size,
            applicationSortMode = category.applicationSortMode ?: Category.ApplicationSortMode.CUSTOM,
            appIds = mutableListOf()
        )
        categories[id] = stored
        userLayouts.values.forEach { layout ->
            if (!layout.categoryOrder.contains(id)) {
                layout.categoryOrder.add(id)
            }
            layout.categoryAppIds.putIfAbsent(id, mutableListOf())
        }
        Response.success(201, stored.toDto())
    }

    suspend fun updateCategory(id: Long, category: Category): Response<Category> = mutex.withLock {
        val existing = categories[id] ?: return@withLock errorResponse(404, "Category not found")
        val updated = existing.copy(
            name = category.name?.trim()?.ifBlank { existing.name } ?: existing.name,
            description = category.description?.trim()?.ifBlank { null },
            sortOrder = category.sortOrder ?: existing.sortOrder,
            applicationSortMode = category.applicationSortMode ?: existing.applicationSortMode
        )
        categories[id] = updated
        Response.success(updated.toDto())
    }

    suspend fun deleteCategory(id: Long): Response<Unit> = mutex.withLock {
        if (categories.remove(id) == null) return@withLock errorResponse(404, "Category not found")
        userLayouts.values.forEach { layout ->
            layout.categoryOrder.remove(id)
            layout.categoryAppIds.remove(id)
            layout.categorySortModes.remove(id)
        }
        Response.success(Unit)
    }

    suspend fun reorderCategories(requests: List<CategoryReorderRequest>): Response<Unit> = mutex.withLock {
        val currentUser = activeUserLocked()
        val layout = getOrCreateLayoutLocked(currentUser.id)
        val requestedOrder = requests
            .sortedBy { it.sortOrder ?: Int.MAX_VALUE }
            .mapNotNull { it.id }
            .filter { categories.containsKey(it) }
        val remaining = layout.categoryOrder.filter { it !in requestedOrder && categories.containsKey(it) }
        layout.categoryOrder.clear()
        layout.categoryOrder.addAll(requestedOrder)
        layout.categoryOrder.addAll(remaining)
        Response.success(Unit)
    }

    suspend fun findApplicationsByCategory(categoryId: Long): Response<List<Application>> = mutex.withLock {
        val cat = categories[categoryId] ?: return@withLock errorResponse(404, "Category not found")
        val currentUser = activeUserLocked()
        val visibleIds = visibleApplicationIdsLocked(currentUser)
        val layout = userLayouts[currentUser.id]
        val appIds = layout?.categoryAppIds?.get(categoryId) ?: cat.appIds
        val sortMode = layout?.categorySortModes?.get(categoryId) ?: cat.applicationSortMode

        val apps = appIds
            .filter { it in visibleIds }
            .mapNotNull { applications[it]?.toDto(currentUser.id) }
            .let { list ->
                if (sortMode == Category.ApplicationSortMode.ALPHABETICAL) {
                    list.sortedBy { it.name.orEmpty().lowercase() }
                } else {
                    list
                }
            }
        Response.success(apps)
    }

    suspend fun reorderApplicationsInCategory(categoryId: Long, applicationIds: List<Long>): Response<Category> =
        mutex.withLock {
            val cat = categories[categoryId] ?: return@withLock errorResponse(404, "Category not found")
            val currentUser = activeUserLocked()
            val layout = getOrCreateLayoutLocked(currentUser.id)
            val existing = layout.categoryAppIds.getOrPut(categoryId) { cat.appIds.toMutableList() }
            val validRequested = applicationIds.filter { applications.containsKey(it) }
            val missing = existing.filter { it !in validRequested && applications.containsKey(it) }
            existing.clear()
            existing.addAll(validRequested)
            existing.addAll(missing)
            layout.categorySortModes[categoryId] = Category.ApplicationSortMode.CUSTOM
            Response.success(cat.toDto(sortModeOverride = Category.ApplicationSortMode.CUSTOM))
        }

    suspend fun updateCategorySortMode(
        categoryId: Long,
        request: UpdateCategorySortModeRequest
    ): Response<Category> = mutex.withLock {
        val cat = categories[categoryId] ?: return@withLock errorResponse(404, "Category not found")
        val currentUser = activeUserLocked()
        val layout = getOrCreateLayoutLocked(currentUser.id)
        val mapped = when (request.applicationSortMode) {
            UpdateCategorySortModeRequest.ApplicationSortMode.CUSTOM -> Category.ApplicationSortMode.CUSTOM
            UpdateCategorySortModeRequest.ApplicationSortMode.ALPHABETICAL -> Category.ApplicationSortMode.ALPHABETICAL
        }
        layout.categorySortModes[categoryId] = mapped
        Response.success(cat.toDto(sortModeOverride = mapped))
    }

    suspend fun resetUserLayout(): Response<Unit> = mutex.withLock {
        userLayouts.remove(activeUserLocked().id)
        Response.success(204, Unit)
    }

    // --- Application API ---

    suspend fun getVisibleApplications(): Response<List<ApplicationWithRolesDto>> = mutex.withLock {
        val currentUser = activeUserLocked()
        val visibleIds = visibleApplicationIdsLocked(currentUser)
        val dtos = applications.values
            .filter { it.id in visibleIds }
            .map { stored ->
                ApplicationWithRolesDto(
                    application = stored.toDto(currentUser.id),
                    availableRoles = stored.availableRoles.toList()
                )
            }
        Response.success(dtos)
    }

    suspend fun findOneApplication(id: Long): Response<Application> = mutex.withLock {
        val app = applications[id] ?: return@withLock errorResponse(404, "Application not found")
        Response.success(app.toDto(activeUserLocked().id))
    }

    suspend fun createApplication(request: ApplicationCreateRequest): Response<Application> = mutex.withLock {
        val name = request.name?.trim().orEmpty()
        if (name.isEmpty()) return@withLock errorResponse(400, "Application name is required")
        val id = nextAppId++
        val clientId = request.clientId?.trim()?.ifBlank { null }
        val roles = request.roles?.filter { it.isNotBlank() }?.toMutableList()
            ?: if (clientId != null) mutableListOf("admin", "user") else mutableListOf()
        val stored = StoredApplication(
            id = id,
            name = name,
            url = request.url?.trim().orEmpty(),
            icon = request.icon?.trim()?.ifBlank { null },
            clientId = clientId,
            realm = request.realm?.trim()?.ifBlank { null },
            availableRoles = roles
        )
        applications[id] = stored

        val targetCatIds = request.categories?.mapNotNull { it.id }?.filter { categories.containsKey(it) }
            .orEmpty()
            .ifEmpty { listOfNotNull(categories.keys.firstOrNull()) }

        targetCatIds.forEach { catId ->
            categories[catId]?.appIds?.add(id)
            userLayouts.values.forEach { layout ->
                layout.categoryAppIds.getOrPut(catId) {
                    categories[catId]?.appIds?.toMutableList() ?: mutableListOf()
                }.apply { if (!contains(id)) add(id) }
            }
        }

        // Grant access to Demo Admin automatically so it appears immediately
        users[adminUserId]?.roles?.add(accessRoleName(stored.name))
        Response.success(201, stored.toDto(activeUserLocked().id))
    }

    suspend fun updateApplication(id: Long, request: ApplicationUpdateRequest): Response<Application> = mutex.withLock {
        val existing = applications[id] ?: return@withLock errorResponse(404, "Application not found")
        val updated = existing.copy(
            name = request.name?.trim()?.ifBlank { existing.name } ?: existing.name,
            url = request.url?.trim() ?: existing.url,
            icon = request.icon?.trim()?.ifBlank { null },
            clientId = request.clientId?.trim()?.ifBlank { null },
            realm = request.realm?.trim()?.ifBlank { null },
            availableRoles = request.availableRoles?.filter { it.isNotBlank() }?.toMutableList()
                ?: existing.availableRoles
        )
        applications[id] = updated

        request.categories?.let { requestedCats ->
            val targetIds = requestedCats.mapNotNull { it.id }.toSet()
            categories.values.forEach { cat ->
                if (cat.id in targetIds) {
                    if (!cat.appIds.contains(id)) cat.appIds.add(id)
                } else {
                    cat.appIds.remove(id)
                }
            }
            userLayouts.values.forEach { layout ->
                categories.keys.forEach { catId ->
                    val list = layout.categoryAppIds.getOrPut(catId) {
                        categories[catId]?.appIds?.toMutableList() ?: mutableListOf()
                    }
                    if (catId in targetIds) {
                        if (!list.contains(id)) list.add(id)
                    } else {
                        list.remove(id)
                    }
                }
            }
        }

        Response.success(updated.toDto(activeUserLocked().id))
    }

    suspend fun deleteApplication(id: Long): Response<Unit> = mutex.withLock {
        if (applications.remove(id) == null) return@withLock errorResponse(404, "Application not found")
        categories.values.forEach { it.appIds.remove(id) }
        userLayouts.values.forEach { layout ->
            layout.categoryAppIds.values.forEach { it.remove(id) }
        }
        users.values.forEach { user ->
            user.roles.removeAll { it.startsWith("APP_${id}_") }
        }
        Response.success(Unit)
    }

    suspend fun getApplicationRoles(id: Long): Response<List<String>> = mutex.withLock {
        val app = applications[id] ?: return@withLock errorResponse(404, "Application not found")
        Response.success(app.availableRoles.toList())
    }

    suspend fun moveApplication(id: Long, request: MoveApplicationRequest): Response<Category> = mutex.withLock {
        if (!applications.containsKey(id)) return@withLock errorResponse(404, "Application not found")
        val toCatId = request.toCategoryId ?: return@withLock errorResponse(400, "Target category is required")
        val targetCat = categories[toCatId] ?: return@withLock errorResponse(404, "Target category not found")

        val currentUser = activeUserLocked()
        val layout = getOrCreateLayoutLocked(currentUser.id)

        val fromCatId = request.fromCategoryId
        if (fromCatId != null && fromCatId != toCatId) {
            layout.categoryAppIds[fromCatId]?.remove(id)
        }
        val destList = layout.categoryAppIds.getOrPut(toCatId) { targetCat.appIds.toMutableList() }
        destList.remove(id)
        val insertIndex = (request.targetIndex ?: destList.size).coerceIn(0, destList.size)
        destList.add(insertIndex, id)
        layout.categorySortModes[toCatId] = Category.ApplicationSortMode.CUSTOM

        Response.success(targetCat.toDto(sortModeOverride = Category.ApplicationSortMode.CUSTOM))
    }

    suspend fun setApplicationCategories(id: Long, categoryIds: List<Long>): Response<Unit> = mutex.withLock {
        if (!applications.containsKey(id)) return@withLock errorResponse(404, "Application not found")
        val currentUser = activeUserLocked()
        val layout = getOrCreateLayoutLocked(currentUser.id)
        val targetSet = categoryIds.toSet()

        categories.forEach { (catId, cat) ->
            val list = layout.categoryAppIds.getOrPut(catId) { cat.appIds.toMutableList() }
            if (catId in targetSet) {
                if (!list.contains(id)) list.add(id)
            } else {
                list.remove(id)
            }
        }
        Response.success(Unit)
    }

    suspend fun assignRoleToUser(applicationId: Long, userId: Long, role: String): Response<Unit> = mutex.withLock {
        val app = applications[applicationId] ?: return@withLock errorResponse(404, "Application not found")
        val user = users[userId] ?: return@withLock errorResponse(404, "User not found")
        val resolvedRole = resolveStoredRoleName(app, role)
        if (resolvedRole != null) {
            user.roles.add(resolvedRole)
        }
        Response.success(Unit)
    }

    suspend fun removeRoleFromUser(applicationId: Long, userId: Long, role: String): Response<Unit> = mutex.withLock {
        val app = applications[applicationId] ?: return@withLock errorResponse(404, "Application not found")
        val user = users[userId] ?: return@withLock errorResponse(404, "User not found")
        val resolvedRole = resolveStoredRoleName(app, role)
        if (resolvedRole != null) {
            user.roles.remove(resolvedRole)
        }
        Response.success(Unit)
    }

    // --- User API ---

    suspend fun getCurrentUser(): Response<User> = mutex.withLock {
        Response.success(activeUserLocked().toDto())
    }

    suspend fun updateCurrentUser(request: UserUpdateRequest): Response<User> = mutex.withLock {
        val current = activeUserLocked()
        val updated = current.copy(
            firstName = request.firstName ?: current.firstName,
            lastName = request.lastName ?: current.lastName,
            image = request.image
        )
        users[current.id] = updated
        Response.success(updated.toDto())
    }

    suspend fun getAllUsers(): Response<List<User>> = mutex.withLock {
        Response.success(users.values.map { it.toDto() })
    }

    suspend fun getUserById(id: Long): Response<User> = mutex.withLock {
        val user = users[id] ?: return@withLock errorResponse(404, "User not found")
        Response.success(user.toDto())
    }

    suspend fun createUser(user: User): Response<User> = mutex.withLock {
        val username = user.username.trim()
        if (username.isEmpty()) return@withLock errorResponse(400, "Username is required")
        if (users.values.any { it.username.equals(username, ignoreCase = true) }) {
            return@withLock errorResponse(409, "Username already exists")
        }
        val normalizedEmail = user.email?.trim()?.ifBlank { null }
        if (normalizedEmail != null && users.values.any { it.email.equals(normalizedEmail, ignoreCase = true) }) {
            return@withLock errorResponse(409, "Email already exists")
        }
        val id = nextUserId++
        val stored = StoredUser(
            id = id,
            username = username,
            email = normalizedEmail,
            firstName = user.firstName?.trim()?.ifBlank { null },
            lastName = user.lastName?.trim()?.ifBlank { null },
            providerUserId = "demo-user-$id",
            image = user.image?.trim()?.ifBlank { null },
            roles = mutableSetOf()
        )
        users[id] = stored
        Response.success(201, stored.toDto())
    }

    suspend fun updateUser(id: Long, user: User): Response<User> = mutex.withLock {
        val existing = users[id] ?: return@withLock errorResponse(404, "User not found")
        val username = user.username.trim().ifEmpty { existing.username }
        if (users.values.any { it.id != id && it.username.equals(username, ignoreCase = true) }) {
            return@withLock errorResponse(409, "Username already exists")
        }
        val normalizedEmail = user.email?.trim()?.ifBlank { null }
        if (normalizedEmail != null &&
            users.values.any { it.id != id && it.email.equals(normalizedEmail, ignoreCase = true) }
        ) {
            return@withLock errorResponse(409, "Email already exists")
        }
        val updated = existing.copy(
            username = username,
            email = normalizedEmail,
            firstName = user.firstName?.trim()?.ifBlank { null },
            lastName = user.lastName?.trim()?.ifBlank { null },
            image = user.image?.trim()?.ifBlank { null }
        )
        users[id] = updated
        Response.success(updated.toDto())
    }

    suspend fun deleteUser(id: Long): Response<Unit> = mutex.withLock {
        val user = users[id] ?: return@withLock errorResponse(404, "User not found")
        if (isAdminUser(user)) {
            return@withLock errorResponse(403, "Admin users cannot be deleted")
        }
        users.remove(id)
        userLayouts.remove(id)
        Response.success(204, Unit)
    }

    suspend fun getCurrentUserRoles(): Response<List<String>> = mutex.withLock {
        Response.success(activeUserLocked().roles.sorted())
    }

    suspend fun getUserRoles(id: Long): Response<List<String>> = mutex.withLock {
        val user = users[id] ?: return@withLock errorResponse(404, "User not found")
        Response.success(user.roles.sorted())
    }

    fun createAuthTicket(): Response<CreateAuthTicket200Response> =
        Response.success(CreateAuthTicket200Response(ticket = UUID.randomUUID()))

    // --- Branding & Admin API ---

    suspend fun getBranding(): Response<Branding> = mutex.withLock {
        Response.success(branding)
    }

    suspend fun updateBranding(request: BrandingUpdateRequest): Response<Branding> = mutex.withLock {
        val colorSource = request.colorSource?.let { raw ->
            Branding.ColorSource.entries.firstOrNull { it.value.equals(raw, ignoreCase = true) }
        }
        val newLogo = request.logo?.trim()?.ifBlank { null }
        branding = branding.copy(
            name = request.name?.trim()?.ifBlank { null } ?: branding.defaultName,
            logo = newLogo,
            logoUrl = newLogo?.let { imageUrl(it) },
            customized = true,
            colorSource = colorSource,
            predefinedPalette = request.predefinedPalette?.trim()?.ifBlank { null },
            customColor = request.customColor?.trim()?.ifBlank { null },
            allowUserColorOverride = request.allowUserColorOverride ?: true
        )
        Response.success(branding)
    }

    suspend fun resetBranding(): Response<Branding> = mutex.withLock {
        branding = defaultDemoBranding()
        Response.success(branding)
    }

    suspend fun exportData(): Response<ExportData> = mutex.withLock {
        val exportedCategories = categories.values
            .sortedBy { it.sortOrder }
            .map { cat ->
                CategoryExport(
                    id = cat.id,
                    name = cat.name,
                    sortOrder = cat.sortOrder,
                    applicationSortMode = when (cat.applicationSortMode) {
                        Category.ApplicationSortMode.CUSTOM -> CategoryExport.ApplicationSortMode.CUSTOM
                        Category.ApplicationSortMode.ALPHABETICAL -> CategoryExport.ApplicationSortMode.ALPHABETICAL
                    },
                    description = cat.description,
                    applications = cat.appIds.mapNotNull { applications[it]?.name }
                )
            }
        val exportedApps = applications.values.map { app ->
            val catNames = categories.values.filter { app.id in it.appIds }.map { it.name }
            ApplicationExport(
                id = app.id,
                name = app.name,
                url = app.url,
                categories = catNames,
                roles = app.availableRoles.toList(),
                icon = app.icon,
                clientId = app.clientId,
                realm = app.realm
            )
        }
        val exportedBranding = BrandingExport(
            name = branding.name,
            logo = branding.logo,
            colorSource = branding.colorSource?.value,
            predefinedPalette = branding.predefinedPalette,
            customColor = branding.customColor,
            allowUserColorOverride = branding.allowUserColorOverride
        )
        Response.success(
            ExportData(
                branding = exportedBranding,
                categories = exportedCategories,
                applications = exportedApps,
                users = users.values.map { it.toDto() }
            )
        )
    }

    suspend fun importData(data: ExportData): Response<Unit> = mutex.withLock {
        val importedCats = data.categories.orEmpty()
        val importedApps = data.applications.orEmpty()

        categories.clear()
        applications.clear()
        userLayouts.clear()
        nextCategoryId = 1L
        nextAppId = 1L

        val catNameToId = LinkedHashMap<String, Long>()
        importedCats.forEachIndexed { idx, catExport ->
            val name = catExport.name?.trim().orEmpty()
            if (name.isNotEmpty()) {
                val id = nextCategoryId++
                catNameToId[name] = id
                categories[id] = StoredCategory(
                    id = id,
                    name = name,
                    description = catExport.description,
                    sortOrder = catExport.sortOrder ?: idx,
                    applicationSortMode = when (catExport.applicationSortMode) {
                        CategoryExport.ApplicationSortMode.ALPHABETICAL -> Category.ApplicationSortMode.ALPHABETICAL
                        else -> Category.ApplicationSortMode.CUSTOM
                    },
                    appIds = mutableListOf()
                )
            }
        }

        importedApps.forEach { appExport ->
            val name = appExport.name?.trim().orEmpty()
            if (name.isNotEmpty()) {
                val id = nextAppId++
                val stored = StoredApplication(
                    id = id,
                    name = name,
                    url = appExport.url.orEmpty(),
                    icon = appExport.icon,
                    clientId = appExport.clientId,
                    realm = appExport.realm,
                    availableRoles = appExport.roles.orEmpty().toMutableList()
                )
                applications[id] = stored
                appExport.categories.orEmpty().forEach { catName ->
                    val catId = catNameToId[catName] ?: run {
                        val createdId = nextCategoryId++
                        catNameToId[catName] = createdId
                        categories[createdId] = StoredCategory(
                            id = createdId,
                            name = catName,
                            description = null,
                            sortOrder = categories.size,
                            applicationSortMode = Category.ApplicationSortMode.CUSTOM,
                            appIds = mutableListOf()
                        )
                        createdId
                    }
                    categories[catId]?.appIds?.add(id)
                }
            }
        }

        data.branding?.let { importedBranding ->
            val colorSource = importedBranding.colorSource?.let { raw ->
                Branding.ColorSource.entries.firstOrNull { it.value.equals(raw, ignoreCase = true) }
            }
            branding = branding.copy(
                name = importedBranding.name ?: branding.defaultName,
                logo = importedBranding.logo,
                logoUrl = importedBranding.logo?.let { imageUrl(it) },
                customized = true,
                colorSource = colorSource,
                predefinedPalette = importedBranding.predefinedPalette,
                customColor = importedBranding.customColor,
                allowUserColorOverride = importedBranding.allowUserColorOverride ?: true
            )
        }

        Response.success(204, Unit)
    }

    fun listRealms(): Response<List<String>> = Response.success(mockRealms)

    fun scanRealmClients(realm: String): Response<List<KeycloakClientDto>> =
        Response.success(mockRealmClients[realm].orEmpty())

    suspend fun saveLayoutAsGlobalDefault(): Response<Unit> = mutex.withLock {
        val currentUser = activeUserLocked()
        val layout = userLayouts[currentUser.id] ?: return@withLock Response.success(204, Unit)

        layout.categoryOrder.forEachIndexed { idx, catId ->
            val cat = categories[catId] ?: return@forEachIndexed
            val newApps = layout.categoryAppIds[catId]?.toMutableList() ?: cat.appIds
            val newMode = layout.categorySortModes[catId] ?: cat.applicationSortMode
            categories[catId] = cat.copy(
                sortOrder = idx,
                applicationSortMode = newMode,
                appIds = newApps
            )
        }
        Response.success(204, Unit)
    }

    // --- Image API ---

    fun uploadImage(file: MultipartBody.Part?): Response<ImageUploadResponse> {
        if (file == null) return errorResponse(400, "No image provided")
        val buffer = Buffer()
        file.body.writeTo(buffer)
        val bytes = buffer.readByteArray()
        val contentType = file.body.contentType()?.toString() ?: "image/png"
        val extension = when {
            contentType.contains("jpeg", ignoreCase = true) || contentType.contains("jpg", ignoreCase = true) -> "jpg"
            contentType.contains("webp", ignoreCase = true) -> "webp"
            contentType.contains("gif", ignoreCase = true) -> "gif"
            contentType.contains("svg", ignoreCase = true) -> "svg"
            else -> "png"
        }
        return try {
            val filename = imageStore.put(bytes, contentType, extension)
            Response.success(ImageUploadResponse(filename = filename, url = imageUrl(filename)))
        } catch (e: IllegalArgumentException) {
            errorResponse(413, e.message ?: "Image too large")
        }
    }

    fun searchIcons(query: String?, limit: Int?): Response<List<IconCatalogEntry>> {
        val q = query?.trim().orEmpty()
        val maxResults = (limit ?: 24).coerceAtLeast(1)
        val matches = if (q.isEmpty()) {
            iconCatalog
        } else {
            iconCatalog.filter { entry ->
                entry.name.orEmpty().contains(q, ignoreCase = true) ||
                    entry.reference.orEmpty().contains(q, ignoreCase = true) ||
                    entry.category.orEmpty().contains(q, ignoreCase = true)
            }
        }
        return Response.success(matches.take(maxResults))
    }

    fun fetchIconFromCatalog(request: IconFetchRequest): Response<ImageUploadResponse> {
        val entry = iconCatalog.firstOrNull {
            it.reference.equals(request.reference, ignoreCase = true)
        }
        val filename = "${entry?.reference ?: "generic-web"}.svg"
        return Response.success(ImageUploadResponse(filename = filename, url = imageUrl(filename)))
    }

    fun fetchFaviconFromUrl(request: FaviconFetchRequest): Response<ImageUploadResponse> {
        val host = request.url.lowercase()
        val matched = iconCatalog.firstOrNull { entry ->
            val ref = entry.reference.orEmpty()
            ref.isNotBlank() && host.contains(ref)
        }
        val filename = "${matched?.reference ?: "generic-web"}.svg"
        return Response.success(ImageUploadResponse(filename = filename, url = imageUrl(filename)))
    }

    fun serveImage(filename: String): Response<ResponseBody> {
        imageStore.get(filename)?.let { stored ->
            return Response.success(stored.bytes.toResponseBody(stored.contentType.toMediaType()))
        }
        return errorResponse(404, "Image not found")
    }

    // --- Seed & Helpers ---

    private fun seedLocked() {
        categories.clear()
        applications.clear()
        users.clear()
        userLayouts.clear()
        nextCategoryId = 1L
        nextAppId = 1L
        nextUserId = 1L
        branding = defaultDemoBranding()

        val catMonitoring = addSeedCategory("Monitoring", "Dashboards & infrastructure telemetry")
        val catCloud = addSeedCategory("Cloud & Productivity", "Files, photos, and document workflows")
        val catMedia = addSeedCategory("Media & Home", "Streaming and smart home automation")
        val catDev = addSeedCategory("Dev & Security", "Code hosting and credential management")

        val appGrafana = addSeedApp(
            name = "Grafana",
            url = "https://grafana.com",
            icon = "grafana.svg",
            clientId = "grafana",
            realm = "demo-homelab",
            roles = listOf("admin", "editor", "viewer"),
            categoryId = catMonitoring
        )
        val appPrometheus = addSeedApp(
            name = "Prometheus",
            url = "https://prometheus.io",
            icon = "prometheus.svg",
            clientId = null,
            realm = null,
            roles = emptyList(),
            categoryId = catMonitoring
        )
        val appUptime = addSeedApp(
            name = "Uptime Kuma",
            url = "https://uptime.kuma.pet",
            icon = "uptime.svg",
            clientId = null,
            realm = null,
            roles = emptyList(),
            categoryId = catMonitoring
        )
        val appNextcloud = addSeedApp(
            name = "Nextcloud",
            url = "https://nextcloud.com",
            icon = "nextcloud.svg",
            clientId = "nextcloud",
            realm = "demo-homelab",
            roles = listOf("admin", "user"),
            categoryId = catCloud
        )
        val appImmich = addSeedApp(
            name = "Immich",
            url = "https://immich.app",
            icon = "immich.svg",
            clientId = "immich",
            realm = "demo-homelab",
            roles = listOf("admin", "user"),
            categoryId = catCloud
        )
        val appPaperless = addSeedApp(
            name = "Paperless-ngx",
            url = "https://docs.paperless-ngx.com",
            icon = "paperless.svg",
            clientId = null,
            realm = null,
            roles = emptyList(),
            categoryId = catCloud
        )
        val appJellyfin = addSeedApp(
            name = "Jellyfin",
            url = "https://jellyfin.org",
            icon = "jellyfin.svg",
            clientId = null,
            realm = null,
            roles = emptyList(),
            categoryId = catMedia
        )
        val appHomeAssistant = addSeedApp(
            name = "Home Assistant",
            url = "https://www.home-assistant.io",
            icon = "homeassistant.svg",
            clientId = null,
            realm = null,
            roles = emptyList(),
            categoryId = catMedia
        )
        val appGitea = addSeedApp(
            name = "Gitea",
            url = "https://about.gitea.com",
            icon = "gitea.svg",
            clientId = "gitea",
            realm = "demo-homelab",
            roles = listOf("admin", "maintainer", "user"),
            categoryId = catDev
        )
        val appVaultwarden = addSeedApp(
            name = "Vaultwarden",
            url = "https://github.com/dani-garcia/vaultwarden",
            icon = "vaultwarden.svg",
            clientId = null,
            realm = null,
            roles = emptyList(),
            categoryId = catDev
        )

        adminUserId = addSeedUser(
            username = "demo-admin",
            email = "alex@demo.porturl.local",
            firstName = "Alex",
            lastName = "Demo",
            roles = mutableSetOf(
                ROLE_ADMIN,
                "APP_${appGrafana}_admin",
                "APP_${appNextcloud}_admin",
                "APP_${appImmich}_admin",
                "APP_${appGitea}_admin",
                accessRoleName("Prometheus"),
                accessRoleName("Uptime Kuma"),
                accessRoleName("Paperless-ngx"),
                accessRoleName("Jellyfin"),
                accessRoleName("Home Assistant"),
                accessRoleName("Vaultwarden")
            )
        )

        standardUserId = addSeedUser(
            username = "sam",
            email = "sam@demo.porturl.local",
            firstName = "Sam",
            lastName = "Member",
            roles = mutableSetOf(
                "APP_${appGrafana}_viewer",
                "APP_${appNextcloud}_user",
                "APP_${appImmich}_user",
                accessRoleName("Jellyfin"),
                accessRoleName("Home Assistant")
            )
        )

        addSeedUser(
            username = "jordan",
            email = "jordan@demo.porturl.local",
            firstName = "Jordan",
            lastName = "Guest",
            roles = mutableSetOf(
                accessRoleName("Jellyfin"),
                accessRoleName("Paperless-ngx")
            )
        )
    }

    private fun addSeedCategory(name: String, description: String): Long {
        val id = nextCategoryId++
        categories[id] = StoredCategory(
            id = id,
            name = name,
            description = description,
            sortOrder = categories.size,
            applicationSortMode = Category.ApplicationSortMode.CUSTOM,
            appIds = mutableListOf()
        )
        return id
    }

    private fun addSeedApp(
        name: String,
        url: String,
        icon: String,
        clientId: String?,
        realm: String?,
        roles: List<String>,
        categoryId: Long
    ): Long {
        val id = nextAppId++
        applications[id] = StoredApplication(
            id = id,
            name = name,
            url = url,
            icon = icon,
            clientId = clientId,
            realm = realm,
            availableRoles = roles.toMutableList()
        )
        categories[categoryId]?.appIds?.add(id)
        return id
    }

    private fun addSeedUser(
        username: String,
        email: String,
        firstName: String,
        lastName: String,
        roles: MutableSet<String>
    ): Long {
        val id = nextUserId++
        users[id] = StoredUser(
            id = id,
            username = username,
            email = email,
            firstName = firstName,
            lastName = lastName,
            providerUserId = "demo-user-$id",
            image = null,
            roles = roles
        )
        return id
    }

    private fun defaultDemoBranding(): Branding = Branding(
        name = "PortUrl Demo",
        logo = "porturl-demo.svg",
        logoUrl = imageUrl("porturl-demo.svg"),
        customized = false,
        defaultName = "PortUrl Demo",
        defaultLogoUrl = imageUrl("porturl-demo.svg"),
        colorSource = null,
        predefinedPalette = null,
        customColor = null,
        allowUserColorOverride = true
    )

    private fun activeUserLocked(): StoredUser {
        val targetId = when (demoModeManager.persona.value) {
            DemoPersona.ADMIN -> adminUserId
            DemoPersona.STANDARD_USER -> standardUserId
        }
        return users[targetId] ?: users[adminUserId] ?: users.values.first()
    }

    private fun isAdminUser(user: StoredUser): Boolean =
        user.roles.any {
            it.equals("admin", ignoreCase = true) ||
                it.equals(ROLE_ADMIN, ignoreCase = true) ||
                it.startsWith(ROLE_ADMIN)
        }

    private fun visibleApplicationIdsLocked(user: StoredUser): Set<Long> {
        if (isAdminUser(user)) {
            return applications.keys.toSet()
        }
        return applications.values
            .filter { app -> hasAnyRoleForApp(user, app) }
            .map { it.id }
            .toSet()
    }

    private fun hasAnyRoleForApp(user: StoredUser, app: StoredApplication): Boolean {
        val accessRole = accessRoleName(app.name)
        if (accessRole in user.roles) return true
        val linkedPrefix = "APP_${app.id}_"
        return user.roles.any { it.startsWith(linkedPrefix) }
    }

    private fun resolveCategoryOrderLocked(userId: Long): List<Long> {
        val layout = userLayouts[userId]
        val base = categories.values.sortedBy { it.sortOrder }.map { it.id }
        if (layout == null) return base
        val validLayout = layout.categoryOrder.filter { categories.containsKey(it) }
        val missing = base.filter { it !in validLayout }
        return validLayout + missing
    }

    private fun getOrCreateLayoutLocked(userId: Long): UserLayoutOverride =
        userLayouts.getOrPut(userId) {
            UserLayoutOverride(
                categoryOrder = categories.values.sortedBy { it.sortOrder }.map { it.id }.toMutableList(),
                categoryAppIds = categories.mapValues { (_, cat) -> cat.appIds.toMutableList() }.toMutableMap(),
                categorySortModes = categories.mapValues { (_, cat) -> cat.applicationSortMode }.toMutableMap()
            )
        }

    private fun StoredCategory.toDto(
        sortOrderOverride: Int? = null,
        sortModeOverride: Category.ApplicationSortMode? = null
    ): Category = Category(
        id = id,
        name = name,
        sortOrder = sortOrderOverride ?: sortOrder,
        applicationSortMode = sortModeOverride ?: applicationSortMode,
        description = description,
        isPersonal = false
    )

    private fun StoredApplication.toDto(userId: Long): Application {
        val layout = userLayouts[userId]
        val assignedCategories = categories.values.filter { cat ->
            val list = layout?.categoryAppIds?.get(cat.id) ?: cat.appIds
            id in list
        }.map { it.toDto() }

        return Application(
            id = id,
            name = name,
            url = url,
            icon = icon,
            iconUrl = icon?.let { imageUrl(it) },
            clientId = clientId,
            realm = realm,
            isLinked = !clientId.isNullOrBlank(),
            categories = assignedCategories
        )
    }

    private fun StoredUser.toDto(): User = User(
        username = username,
        id = id,
        email = email,
        firstName = firstName,
        lastName = lastName,
        providerUserId = providerUserId,
        image = image,
        imageUrl = image?.let { imageUrl(it) }
    )

    private fun resolveStoredRoleName(app: StoredApplication, role: String): String? = when {
        role.startsWith("ROLE_") || role.startsWith("APP_") -> role
        !app.clientId.isNullOrBlank() -> "APP_${app.id}_$role"
        else -> null
    }

    private fun accessRoleName(appName: String): String =
        "APP_${appName.uppercase().replace(NON_ALPHANUMERIC_REGEX, "_")}_ACCESS"

    private fun imageUrl(filename: String): String =
        "${DemoModeManager.DEMO_BACKEND_URL}/api/images/${filename.trimStart('/')}"

    private fun <T> errorResponse(code: Int, detail: String): Response<T> {
        val escaped = detail.replace("\\", "\\\\").replace("\"", "\\\"")
        val body = """{"detail":"$escaped"}""".toResponseBody("application/json".toMediaType())
        return Response.error(code, body)
    }

    companion object {
        private const val ROLE_ADMIN = "ROLE_ADMIN"
        private val NON_ALPHANUMERIC_REGEX = Regex("[^A-Z0-9]")
    }
}
