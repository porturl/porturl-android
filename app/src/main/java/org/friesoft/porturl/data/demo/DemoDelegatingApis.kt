package org.friesoft.porturl.data.demo

import okhttp3.MultipartBody
import okhttp3.ResponseBody
import org.friesoft.porturl.client.api.AdminApi
import org.friesoft.porturl.client.api.ApplicationApi
import org.friesoft.porturl.client.api.BrandingApi
import org.friesoft.porturl.client.api.CategoryApi
import org.friesoft.porturl.client.api.ImageApi
import org.friesoft.porturl.client.api.UserApi
import org.friesoft.porturl.client.model.Application
import org.friesoft.porturl.client.model.ApplicationCreateRequest
import org.friesoft.porturl.client.model.ApplicationUpdateRequest
import org.friesoft.porturl.client.model.ApplicationWithRolesDto
import org.friesoft.porturl.client.model.Branding
import org.friesoft.porturl.client.model.BrandingUpdateRequest
import org.friesoft.porturl.client.model.Category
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
import retrofit2.Response
import java.net.URI
import java.util.UUID

class DelegatingApplicationApi(
    private val realApi: ApplicationApi,
    private val demoModeManager: DemoModeManager,
    private val demoStore: DemoBackendStore
) : ApplicationApi {

    override suspend fun assignRoleToUser(applicationId: Long, userId: Long, role: String): Response<Unit> =
        if (demoModeManager.isDemoMode.value) demoStore.assignRoleToUser(applicationId, userId, role)
        else realApi.assignRoleToUser(applicationId, userId, role)

    override suspend fun createApplication(applicationCreateRequest: ApplicationCreateRequest): Response<Application> =
        if (demoModeManager.isDemoMode.value) demoStore.createApplication(applicationCreateRequest)
        else realApi.createApplication(applicationCreateRequest)

    override suspend fun deleteApplication(id: Long): Response<Unit> =
        if (demoModeManager.isDemoMode.value) demoStore.deleteApplication(id)
        else realApi.deleteApplication(id)

    override suspend fun findOneApplication(id: Long): Response<Application> =
        if (demoModeManager.isDemoMode.value) demoStore.findOneApplication(id)
        else realApi.findOneApplication(id)

    override suspend fun getApplicationRoles(id: Long): Response<List<String>> =
        if (demoModeManager.isDemoMode.value) demoStore.getApplicationRoles(id)
        else realApi.getApplicationRoles(id)

    override suspend fun getVisibleApplications(
        page: Int?,
        size: Int?,
        sort: List<String>?,
        filter: String?,
        range: String?
    ): Response<List<ApplicationWithRolesDto>> =
        if (demoModeManager.isDemoMode.value) demoStore.getVisibleApplications()
        else realApi.getVisibleApplications(page, size, sort, filter, range)

    override suspend fun moveApplication(id: Long, moveApplicationRequest: MoveApplicationRequest): Response<Category> =
        if (demoModeManager.isDemoMode.value) demoStore.moveApplication(id, moveApplicationRequest)
        else realApi.moveApplication(id, moveApplicationRequest)

    override suspend fun removeRoleFromUser(applicationId: Long, userId: Long, role: String): Response<Unit> =
        if (demoModeManager.isDemoMode.value) demoStore.removeRoleFromUser(applicationId, userId, role)
        else realApi.removeRoleFromUser(applicationId, userId, role)

    override suspend fun setApplicationCategories(id: Long, requestBody: List<Long>): Response<Unit> =
        if (demoModeManager.isDemoMode.value) demoStore.setApplicationCategories(id, requestBody)
        else realApi.setApplicationCategories(id, requestBody)

    override suspend fun updateApplication(
        id: Long,
        applicationUpdateRequest: ApplicationUpdateRequest
    ): Response<Application> =
        if (demoModeManager.isDemoMode.value) demoStore.updateApplication(id, applicationUpdateRequest)
        else realApi.updateApplication(id, applicationUpdateRequest)
}

class DelegatingCategoryApi(
    private val realApi: CategoryApi,
    private val demoModeManager: DemoModeManager,
    private val demoStore: DemoBackendStore
) : CategoryApi {

    override suspend fun addCategory(category: Category): Response<Category> =
        if (demoModeManager.isDemoMode.value) demoStore.addCategory(category)
        else realApi.addCategory(category)

    override suspend fun deleteCategory(id: Long): Response<Unit> =
        if (demoModeManager.isDemoMode.value) demoStore.deleteCategory(id)
        else realApi.deleteCategory(id)

    override suspend fun findAllCategories(
        page: Int?,
        size: Int?,
        sort: List<String>?,
        filter: String?,
        range: String?,
        includeEmpty: Boolean?
    ): Response<List<Category>> =
        if (demoModeManager.isDemoMode.value) demoStore.findAllCategories(includeEmpty == true)
        else realApi.findAllCategories(page, size, sort, filter, range, includeEmpty)

    override suspend fun findApplicationsByCategory(id: Long): Response<List<Application>> =
        if (demoModeManager.isDemoMode.value) demoStore.findApplicationsByCategory(id)
        else realApi.findApplicationsByCategory(id)

    override suspend fun findCategoryById(id: Long): Response<Category> =
        if (demoModeManager.isDemoMode.value) demoStore.findCategoryById(id)
        else realApi.findCategoryById(id)

    override suspend fun reorderApplicationsInCategory(id: Long, requestBody: List<Long>): Response<Category> =
        if (demoModeManager.isDemoMode.value) demoStore.reorderApplicationsInCategory(id, requestBody)
        else realApi.reorderApplicationsInCategory(id, requestBody)

    override suspend fun reorderCategories(categoryReorderRequest: List<CategoryReorderRequest>): Response<Unit> =
        if (demoModeManager.isDemoMode.value) demoStore.reorderCategories(categoryReorderRequest)
        else realApi.reorderCategories(categoryReorderRequest)

    override suspend fun resetUserLayout(): Response<Unit> =
        if (demoModeManager.isDemoMode.value) demoStore.resetUserLayout()
        else realApi.resetUserLayout()

    override suspend fun updateCategory(id: Long, category: Category): Response<Category> =
        if (demoModeManager.isDemoMode.value) demoStore.updateCategory(id, category)
        else realApi.updateCategory(id, category)

    override suspend fun updateCategorySortMode(
        id: Long,
        updateCategorySortModeRequest: UpdateCategorySortModeRequest
    ): Response<Category> =
        if (demoModeManager.isDemoMode.value) demoStore.updateCategorySortMode(id, updateCategorySortModeRequest)
        else realApi.updateCategorySortMode(id, updateCategorySortModeRequest)
}

class DelegatingUserApi(
    private val realApi: UserApi,
    private val demoModeManager: DemoModeManager,
    private val demoStore: DemoBackendStore
) : UserApi {

    override suspend fun bridgeAuth(ticket: UUID, next: URI): Response<Unit> =
        if (demoModeManager.isDemoMode.value) Response.success(Unit)
        else realApi.bridgeAuth(ticket, next)

    override suspend fun createAuthTicket(): Response<CreateAuthTicket200Response> =
        if (demoModeManager.isDemoMode.value) demoStore.createAuthTicket()
        else realApi.createAuthTicket()

    override suspend fun createUser(user: User): Response<User> =
        if (demoModeManager.isDemoMode.value) demoStore.createUser(user)
        else realApi.createUser(user)

    override suspend fun deleteUser(id: Long): Response<Unit> =
        if (demoModeManager.isDemoMode.value) demoStore.deleteUser(id)
        else realApi.deleteUser(id)

    override suspend fun getAllUsers(
        page: Int?,
        size: Int?,
        sort: List<String>?,
        filter: String?,
        range: String?
    ): Response<List<User>> =
        if (demoModeManager.isDemoMode.value) demoStore.getAllUsers()
        else realApi.getAllUsers(page, size, sort, filter, range)

    override suspend fun getCurrentUser(): Response<User> =
        if (demoModeManager.isDemoMode.value) demoStore.getCurrentUser()
        else realApi.getCurrentUser()

    override suspend fun getCurrentUserRoles(): Response<List<String>> =
        if (demoModeManager.isDemoMode.value) demoStore.getCurrentUserRoles()
        else realApi.getCurrentUserRoles()

    override suspend fun getUserById(id: Long): Response<User> =
        if (demoModeManager.isDemoMode.value) demoStore.getUserById(id)
        else realApi.getUserById(id)

    override suspend fun getUserRoles(id: Long): Response<List<String>> =
        if (demoModeManager.isDemoMode.value) demoStore.getUserRoles(id)
        else realApi.getUserRoles(id)

    override suspend fun updateCurrentUser(userUpdateRequest: UserUpdateRequest): Response<User> =
        if (demoModeManager.isDemoMode.value) demoStore.updateCurrentUser(userUpdateRequest)
        else realApi.updateCurrentUser(userUpdateRequest)

    override suspend fun updateUser(id: Long, user: User): Response<User> =
        if (demoModeManager.isDemoMode.value) demoStore.updateUser(id, user)
        else realApi.updateUser(id, user)

    // Demo mode has no Keycloak/SMTP; pretend the email was sent.
    override suspend fun sendUserPasswordEmail(id: Long): Response<Unit> =
        if (demoModeManager.isDemoMode.value) Response.success(Unit)
        else realApi.sendUserPasswordEmail(id)
}

class DelegatingAdminApi(
    private val realApi: AdminApi,
    private val demoModeManager: DemoModeManager,
    private val demoStore: DemoBackendStore
) : AdminApi {

    override suspend fun exportData(): Response<ExportData> =
        if (demoModeManager.isDemoMode.value) demoStore.exportData()
        else realApi.exportData()

    override suspend fun importData(exportData: ExportData): Response<Unit> =
        if (demoModeManager.isDemoMode.value) demoStore.importData(exportData)
        else realApi.importData(exportData)

    override suspend fun listRealms(): Response<List<String>> =
        if (demoModeManager.isDemoMode.value) demoStore.listRealms()
        else realApi.listRealms()

    override suspend fun resetBranding(): Response<Branding> =
        if (demoModeManager.isDemoMode.value) demoStore.resetBranding()
        else realApi.resetBranding()

    override suspend fun saveLayoutAsGlobalDefault(): Response<Unit> =
        if (demoModeManager.isDemoMode.value) demoStore.saveLayoutAsGlobalDefault()
        else realApi.saveLayoutAsGlobalDefault()

    override suspend fun scanRealmClients(realm: String): Response<List<KeycloakClientDto>> =
        if (demoModeManager.isDemoMode.value) demoStore.scanRealmClients(realm)
        else realApi.scanRealmClients(realm)

    override suspend fun updateBranding(brandingUpdateRequest: BrandingUpdateRequest): Response<Branding> =
        if (demoModeManager.isDemoMode.value) demoStore.updateBranding(brandingUpdateRequest)
        else realApi.updateBranding(brandingUpdateRequest)
}

class DelegatingBrandingApi(
    private val realApi: BrandingApi,
    private val demoModeManager: DemoModeManager,
    private val demoStore: DemoBackendStore
) : BrandingApi {

    override suspend fun getBranding(): Response<Branding> =
        if (demoModeManager.isDemoMode.value) demoStore.getBranding()
        else realApi.getBranding()
}

class DelegatingImageApi(
    private val realApi: ImageApi,
    private val demoModeManager: DemoModeManager,
    private val demoStore: DemoBackendStore
) : ImageApi {

    override suspend fun fetchFaviconFromUrl(faviconFetchRequest: FaviconFetchRequest): Response<ImageUploadResponse> =
        if (demoModeManager.isDemoMode.value) demoStore.fetchFaviconFromUrl(faviconFetchRequest)
        else realApi.fetchFaviconFromUrl(faviconFetchRequest)

    override suspend fun fetchIconFromCatalog(iconFetchRequest: IconFetchRequest): Response<ImageUploadResponse> =
        if (demoModeManager.isDemoMode.value) demoStore.fetchIconFromCatalog(iconFetchRequest)
        else realApi.fetchIconFromCatalog(iconFetchRequest)

    override suspend fun searchIcons(q: String?, limit: Int?): Response<List<IconCatalogEntry>> =
        if (demoModeManager.isDemoMode.value) demoStore.searchIcons(q, limit)
        else realApi.searchIcons(q, limit)

    override suspend fun serveImage(filename: String): Response<ResponseBody> =
        if (demoModeManager.isDemoMode.value) demoStore.serveImage(filename)
        else realApi.serveImage(filename)

    override suspend fun uploadImage(file: MultipartBody.Part?): Response<ImageUploadResponse> =
        if (demoModeManager.isDemoMode.value) demoStore.uploadImage(file)
        else realApi.uploadImage(file)
}
