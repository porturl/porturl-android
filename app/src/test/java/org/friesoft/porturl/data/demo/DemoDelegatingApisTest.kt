package org.friesoft.porturl.data.demo

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Response
import java.net.URI
import java.util.UUID

class DemoDelegatingApisTest {

    private lateinit var manager: DemoModeManager
    private lateinit var store: DemoBackendStore
    private val realCalls = mutableListOf<String>()

    private val fakeRealAppApi = object : ApplicationApi {
        override suspend fun assignRoleToUser(applicationId: Long, userId: Long, role: String): Response<Unit> {
            realCalls += "app.assign"
            return Response.success(Unit)
        }
        override suspend fun createApplication(applicationCreateRequest: ApplicationCreateRequest): Response<Application> {
            realCalls += "app.create"
            return Response.success(Application(id = 999, name = "Real"))
        }
        override suspend fun deleteApplication(id: Long): Response<Unit> {
            realCalls += "app.delete"
            return Response.success(Unit)
        }
        override suspend fun findOneApplication(id: Long): Response<Application> {
            realCalls += "app.findOne"
            return Response.success(Application(id = id, name = "Real"))
        }
        override suspend fun getApplicationRoles(id: Long): Response<List<String>> {
            realCalls += "app.roles"
            return Response.success(listOf("real"))
        }
        override suspend fun getVisibleApplications(
            page: Int?,
            size: Int?,
            sort: List<String>?,
            filter: String?,
            range: String?
        ): Response<List<ApplicationWithRolesDto>> {
            realCalls += "app.visible"
            return Response.success(emptyList())
        }
        override suspend fun moveApplication(id: Long, moveApplicationRequest: MoveApplicationRequest): Response<Category> {
            realCalls += "app.move"
            return Response.success(Category(id = 1, name = "Real"))
        }
        override suspend fun removeRoleFromUser(applicationId: Long, userId: Long, role: String): Response<Unit> {
            realCalls += "app.unassign"
            return Response.success(Unit)
        }
        override suspend fun setApplicationCategories(id: Long, requestBody: List<Long>): Response<Unit> {
            realCalls += "app.setCats"
            return Response.success(Unit)
        }
        override suspend fun updateApplication(id: Long, applicationUpdateRequest: ApplicationUpdateRequest): Response<Application> {
            realCalls += "app.update"
            return Response.success(Application(id = id, name = "RealUpdated"))
        }
    }

    private val fakeRealCategoryApi = object : CategoryApi {
        override suspend fun addCategory(category: Category): Response<Category> {
            realCalls += "cat.add"
            return Response.success(category)
        }
        override suspend fun deleteCategory(id: Long): Response<Unit> {
            realCalls += "cat.delete"
            return Response.success(Unit)
        }
        override suspend fun findAllCategories(
            page: Int?,
            size: Int?,
            sort: List<String>?,
            filter: String?,
            range: String?,
            includeEmpty: Boolean?
        ): Response<List<Category>> {
            realCalls += "cat.all"
            return Response.success(emptyList())
        }
        override suspend fun findApplicationsByCategory(id: Long): Response<List<Application>> {
            realCalls += "cat.apps"
            return Response.success(emptyList())
        }
        override suspend fun findCategoryById(id: Long): Response<Category> {
            realCalls += "cat.byId"
            return Response.success(Category(id = id, name = "Real"))
        }
        override suspend fun reorderApplicationsInCategory(id: Long, requestBody: List<Long>): Response<Category> {
            realCalls += "cat.reorderApps"
            return Response.success(Category(id = id, name = "Real"))
        }
        override suspend fun reorderCategories(categoryReorderRequest: List<CategoryReorderRequest>): Response<Unit> {
            realCalls += "cat.reorder"
            return Response.success(Unit)
        }
        override suspend fun resetUserLayout(): Response<Unit> {
            realCalls += "cat.resetLayout"
            return Response.success(Unit)
        }
        override suspend fun updateCategory(id: Long, category: Category): Response<Category> {
            realCalls += "cat.update"
            return Response.success(category)
        }
        override suspend fun updateCategorySortMode(
            id: Long,
            updateCategorySortModeRequest: UpdateCategorySortModeRequest
        ): Response<Category> {
            realCalls += "cat.sortMode"
            return Response.success(Category(id = id, name = "Real"))
        }
    }

    private val fakeRealUserApi = object : UserApi {
        override suspend fun bridgeAuth(ticket: UUID, next: URI): Response<Unit> {
            realCalls += "user.bridge"
            return Response.success(Unit)
        }
        override suspend fun createAuthTicket(): Response<CreateAuthTicket200Response> {
            realCalls += "user.ticket"
            return Response.success(CreateAuthTicket200Response(UUID.randomUUID()))
        }
        override suspend fun createUser(user: User): Response<User> {
            realCalls += "user.create"
            return Response.success(user)
        }
        override suspend fun deleteUser(id: Long): Response<Unit> {
            realCalls += "user.delete"
            return Response.success(Unit)
        }
        override suspend fun getAllUsers(
            page: Int?,
            size: Int?,
            sort: List<String>?,
            filter: String?,
            range: String?
        ): Response<List<User>> {
            realCalls += "user.all"
            return Response.success(emptyList())
        }
        override suspend fun getCurrentUser(): Response<User> {
            realCalls += "user.current"
            return Response.success(User(username = "real"))
        }
        override suspend fun getCurrentUserRoles(): Response<List<String>> {
            realCalls += "user.currentRoles"
            return Response.success(emptyList())
        }
        override suspend fun getUserById(id: Long): Response<User> {
            realCalls += "user.byId"
            return Response.success(User(id = id, username = "real"))
        }
        override suspend fun getUserRoles(id: Long): Response<List<String>> {
            realCalls += "user.roles"
            return Response.success(emptyList())
        }
        override suspend fun updateCurrentUser(userUpdateRequest: UserUpdateRequest): Response<User> {
            realCalls += "user.updateCurrent"
            return Response.success(User(username = "real"))
        }
        override suspend fun updateUser(id: Long, user: User): Response<User> {
            realCalls += "user.update"
            return Response.success(user)
        }
        override suspend fun sendUserPasswordEmail(id: Long): Response<Unit> {
            realCalls += "user.passwordEmail"
            return Response.success(Unit)
        }
    }

    private val fakeRealAdminApi = object : AdminApi {
        override suspend fun exportData(): Response<ExportData> {
            realCalls += "admin.export"
            return Response.success(ExportData())
        }
        override suspend fun importData(exportData: ExportData): Response<Unit> {
            realCalls += "admin.import"
            return Response.success(Unit)
        }
        override suspend fun listRealms(): Response<List<String>> {
            realCalls += "admin.realms"
            return Response.success(listOf("real"))
        }
        override suspend fun resetBranding(): Response<Branding> {
            realCalls += "admin.resetBranding"
            return Response.success(Branding(name = "Real"))
        }
        override suspend fun saveLayoutAsGlobalDefault(): Response<Unit> {
            realCalls += "admin.saveLayout"
            return Response.success(Unit)
        }
        override suspend fun scanRealmClients(realm: String): Response<List<KeycloakClientDto>> {
            realCalls += "admin.scan"
            return Response.success(emptyList())
        }
        override suspend fun updateBranding(brandingUpdateRequest: BrandingUpdateRequest): Response<Branding> {
            realCalls += "admin.updateBranding"
            return Response.success(Branding(name = "Real"))
        }
    }

    private val fakeRealBrandingApi = object : BrandingApi {
        override suspend fun getBranding(): Response<Branding> {
            realCalls += "branding.get"
            return Response.success(Branding(name = "Real"))
        }
    }

    private val fakeRealImageApi = object : ImageApi {
        override suspend fun fetchFaviconFromUrl(faviconFetchRequest: FaviconFetchRequest): Response<ImageUploadResponse> {
            realCalls += "image.favicon"
            return Response.success(ImageUploadResponse("real.png", null))
        }
        override suspend fun fetchIconFromCatalog(iconFetchRequest: IconFetchRequest): Response<ImageUploadResponse> {
            realCalls += "image.fetchIcon"
            return Response.success(ImageUploadResponse("real.png", null))
        }
        override suspend fun searchIcons(q: String?, limit: Int?): Response<List<IconCatalogEntry>> {
            realCalls += "image.search"
            return Response.success(emptyList())
        }
        override suspend fun serveImage(filename: String): Response<ResponseBody> {
            realCalls += "image.serve"
            return Response.success("x".toResponseBody("text/plain".toMediaType()))
        }
        override suspend fun uploadImage(file: MultipartBody.Part?): Response<ImageUploadResponse> {
            realCalls += "image.upload"
            return Response.success(ImageUploadResponse("real.png", null))
        }
    }

    @Before
    fun setUp() {
        realCalls.clear()
        manager = DemoModeManager()
        store = DemoBackendStore(manager, DemoImageStore())
    }

    @Test
    fun `all delegating APIs route to real APIs when demo mode is off`() = runBlocking {
        val appApi = DelegatingApplicationApi(fakeRealAppApi, manager, store)
        val catApi = DelegatingCategoryApi(fakeRealCategoryApi, manager, store)
        val userApi = DelegatingUserApi(fakeRealUserApi, manager, store)
        val adminApi = DelegatingAdminApi(fakeRealAdminApi, manager, store)
        val brandingApi = DelegatingBrandingApi(fakeRealBrandingApi, manager, store)
        val imageApi = DelegatingImageApi(fakeRealImageApi, manager, store)

        appApi.assignRoleToUser(1, 1, "r")
        appApi.createApplication(ApplicationCreateRequest(name = "A"))
        appApi.deleteApplication(1)
        appApi.findOneApplication(1)
        appApi.getApplicationRoles(1)
        appApi.getVisibleApplications()
        appApi.moveApplication(1, MoveApplicationRequest(1, 1, 0))
        appApi.removeRoleFromUser(1, 1, "r")
        appApi.setApplicationCategories(1, listOf(1))
        appApi.updateApplication(1, ApplicationUpdateRequest(name = "B"))

        catApi.addCategory(Category(name = "C"))
        catApi.deleteCategory(1)
        catApi.findAllCategories()
        catApi.findApplicationsByCategory(1)
        catApi.findCategoryById(1)
        catApi.reorderApplicationsInCategory(1, listOf(1))
        catApi.reorderCategories(emptyList())
        catApi.resetUserLayout()
        catApi.updateCategory(1, Category(name = "C2"))
        catApi.updateCategorySortMode(1, UpdateCategorySortModeRequest(UpdateCategorySortModeRequest.ApplicationSortMode.CUSTOM))

        userApi.bridgeAuth(UUID.randomUUID(), URI.create("https://example.com"))
        userApi.createAuthTicket()
        userApi.createUser(User(username = "u"))
        userApi.deleteUser(1)
        userApi.getAllUsers()
        userApi.getCurrentUser()
        userApi.getCurrentUserRoles()
        userApi.getUserById(1)
        userApi.getUserRoles(1)
        userApi.updateCurrentUser(UserUpdateRequest())
        userApi.updateUser(1, User(username = "u2"))
        userApi.sendUserPasswordEmail(1)

        adminApi.exportData()
        adminApi.importData(ExportData())
        adminApi.listRealms()
        adminApi.resetBranding()
        adminApi.saveLayoutAsGlobalDefault()
        adminApi.scanRealmClients("r")
        adminApi.updateBranding(BrandingUpdateRequest())

        brandingApi.getBranding()

        imageApi.fetchFaviconFromUrl(FaviconFetchRequest("https://example.com"))
        imageApi.fetchIconFromCatalog(IconFetchRequest("grafana"))
        imageApi.searchIcons("g", 5)
        imageApi.serveImage("x.png")
        imageApi.uploadImage(null)

        assertEquals(45, realCalls.size)
    }

    @Test
    fun `all delegating APIs route to DemoBackendStore when demo mode is on`() = runBlocking {
        manager.enterDemoMode(DemoPersona.ADMIN)

        val appApi = DelegatingApplicationApi(fakeRealAppApi, manager, store)
        val catApi = DelegatingCategoryApi(fakeRealCategoryApi, manager, store)
        val userApi = DelegatingUserApi(fakeRealUserApi, manager, store)
        val adminApi = DelegatingAdminApi(fakeRealAdminApi, manager, store)
        val brandingApi = DelegatingBrandingApi(fakeRealBrandingApi, manager, store)
        val imageApi = DelegatingImageApi(fakeRealImageApi, manager, store)

        val createdCat = catApi.addCategory(Category(name = "Delegated")).body()!!
        assertTrue(catApi.findCategoryById(createdCat.id!!).isSuccessful)
        assertTrue(catApi.updateCategory(createdCat.id, createdCat.copy(description = "Desc")).isSuccessful)
        assertTrue(catApi.findAllCategories(includeEmpty = true).isSuccessful)
        assertTrue(catApi.reorderCategories(listOf(CategoryReorderRequest(createdCat.id, 0))).isSuccessful)
        assertTrue(catApi.updateCategorySortMode(createdCat.id, UpdateCategorySortModeRequest(UpdateCategorySortModeRequest.ApplicationSortMode.ALPHABETICAL)).isSuccessful)

        val createdApp = appApi.createApplication(ApplicationCreateRequest(name = "DemoApp", url = "https://example.com", categories = listOf(createdCat))).body()!!
        assertTrue(appApi.findOneApplication(createdApp.id!!).isSuccessful)
        assertTrue(appApi.updateApplication(createdApp.id, ApplicationUpdateRequest(name = "DemoApp2", url = "https://example.com")).isSuccessful)
        assertTrue(appApi.getApplicationRoles(createdApp.id).isSuccessful)
        assertTrue(appApi.getVisibleApplications().isSuccessful)
        assertTrue(catApi.findApplicationsByCategory(createdCat.id).isSuccessful)
        assertTrue(catApi.reorderApplicationsInCategory(createdCat.id, listOf(createdApp.id)).isSuccessful)
        assertTrue(appApi.moveApplication(createdApp.id, MoveApplicationRequest(createdCat.id, createdCat.id, 0)).isSuccessful)
        assertTrue(appApi.setApplicationCategories(createdApp.id, listOf(createdCat.id)).isSuccessful)
        assertTrue(adminApi.saveLayoutAsGlobalDefault().isSuccessful)
        assertTrue(catApi.resetUserLayout().isSuccessful)

        val createdUser = userApi.createUser(User(username = "delegated-user")).body()!!
        assertTrue(userApi.getUserById(createdUser.id!!).isSuccessful)
        assertTrue(userApi.updateUser(createdUser.id, createdUser.copy(firstName = "Del")).isSuccessful)
        assertTrue(userApi.sendUserPasswordEmail(createdUser.id).isSuccessful)
        assertTrue(appApi.assignRoleToUser(createdApp.id, createdUser.id, "APP_DEMOAPP2_ACCESS").isSuccessful)
        assertTrue(userApi.getUserRoles(createdUser.id).isSuccessful)
        assertTrue(appApi.removeRoleFromUser(createdApp.id, createdUser.id, "APP_DEMOAPP2_ACCESS").isSuccessful)
        assertTrue(userApi.getAllUsers().isSuccessful)
        assertTrue(userApi.getCurrentUser().isSuccessful)
        assertTrue(userApi.getCurrentUserRoles().isSuccessful)
        assertTrue(userApi.updateCurrentUser(UserUpdateRequest(firstName = "Alex2")).isSuccessful)
        assertTrue(userApi.createAuthTicket().isSuccessful)
        assertTrue(userApi.bridgeAuth(UUID.randomUUID(), URI.create("https://example.com")).isSuccessful)
        assertTrue(userApi.deleteUser(createdUser.id).isSuccessful)

        assertTrue(appApi.deleteApplication(createdApp.id).isSuccessful)
        assertTrue(catApi.deleteCategory(createdCat.id).isSuccessful)

        assertTrue(brandingApi.getBranding().isSuccessful)
        assertTrue(adminApi.updateBranding(BrandingUpdateRequest(name = "Custom")).isSuccessful)
        assertTrue(adminApi.resetBranding().isSuccessful)
        val exported = adminApi.exportData().body()!!
        assertTrue(adminApi.importData(exported).isSuccessful)
        assertTrue(adminApi.listRealms().isSuccessful)
        assertTrue(adminApi.scanRealmClients("demo-homelab").isSuccessful)

        val part = MultipartBody.Part.createFormData("file", "a.png", byteArrayOf(1, 2).toRequestBody("image/png".toMediaType()))
        val uploaded = imageApi.uploadImage(part).body()!!
        assertTrue(imageApi.serveImage(uploaded.filename!!).isSuccessful)
        assertTrue(imageApi.searchIcons("graf", 5).isSuccessful)
        assertTrue(imageApi.fetchIconFromCatalog(IconFetchRequest("grafana")).isSuccessful)
        assertTrue(imageApi.fetchFaviconFromUrl(FaviconFetchRequest("https://grafana.com")).isSuccessful)

        assertTrue("Real APIs must never be invoked during Demo Mode", realCalls.isEmpty())
    }
}
