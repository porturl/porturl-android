package org.friesoft.porturl.data.demo

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.friesoft.porturl.client.model.ApplicationCreateRequest
import org.friesoft.porturl.client.model.ApplicationUpdateRequest
import org.friesoft.porturl.client.model.Branding
import org.friesoft.porturl.client.model.BrandingUpdateRequest
import org.friesoft.porturl.client.model.Category
import org.friesoft.porturl.client.model.CategoryReorderRequest
import org.friesoft.porturl.client.model.FaviconFetchRequest
import org.friesoft.porturl.client.model.IconFetchRequest
import org.friesoft.porturl.client.model.MoveApplicationRequest
import org.friesoft.porturl.client.model.UpdateCategorySortModeRequest
import org.friesoft.porturl.client.model.User
import org.friesoft.porturl.client.model.UserUpdateRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DemoBackendStoreTest {

    private lateinit var manager: DemoModeManager
    private lateinit var imageStore: DemoImageStore
    private lateinit var store: DemoBackendStore

    @Before
    fun setUp() {
        manager = DemoModeManager()
        manager.enterDemoMode(DemoPersona.ADMIN)
        imageStore = DemoImageStore()
        store = DemoBackendStore(manager, imageStore)
    }

    @Test
    fun `seed data populates categories, applications, users, and branding`() = runBlocking {
        val categories = store.findAllCategories(includeEmpty = false).body()!!
        val apps = store.getVisibleApplications().body()!!
        val users = store.getAllUsers().body()!!
        val branding = store.getBranding().body()!!
        val config = store.getAppConfigSnapshot()

        assertEquals(4, categories.size)
        assertEquals(10, apps.size)
        assertEquals(3, users.size)
        assertEquals("PortUrl Demo", branding.name)
        assertEquals(DemoModeManager.DEMO_ISSUER_URI, config.auth.issuerUri)
        assertEquals(DemoModeManager.DEMO_VERSION, config.build?.version)
        assertFalse(config.telemetry!!.enabled)
    }

    @Test
    fun `admin sees all apps while standard user sees only assigned apps`() = runBlocking {
        val adminApps = store.getVisibleApplications().body()!!
        assertEquals(10, adminApps.size)

        manager.switchPersona(DemoPersona.STANDARD_USER)
        val userApps = store.getVisibleApplications().body()!!
        assertEquals(5, userApps.size)
        val userRoles = store.getCurrentUserRoles().body()!!
        assertFalse(userRoles.contains("ROLE_ADMIN"))
    }

    @Test
    fun `granting and revoking roles dynamically updates standard user visibility`() = runBlocking {
        val users = store.getAllUsers().body()!!
        val sam = users.first { it.username == "sam" }
        val vaultwarden = store.getVisibleApplications().body()!!
            .first { it.application?.name == "Vaultwarden" }.application!!

        val accessRole = "APP_VAULTWARDEN_ACCESS"
        assertTrue(store.assignRoleToUser(vaultwarden.id!!, sam.id!!, accessRole).isSuccessful)

        manager.switchPersona(DemoPersona.STANDARD_USER)
        assertTrue(
            store.getVisibleApplications().body()!!
                .any { it.application?.name == "Vaultwarden" }
        )

        manager.switchPersona(DemoPersona.ADMIN)
        assertTrue(store.removeRoleFromUser(vaultwarden.id, sam.id, accessRole).isSuccessful)

        manager.switchPersona(DemoPersona.STANDARD_USER)
        assertFalse(
            store.getVisibleApplications().body()!!
                .any { it.application?.name == "Vaultwarden" }
        )
    }

    @Test
    fun `linked app role assignment stores APP_id_role format`() = runBlocking {
        val sam = store.getAllUsers().body()!!.first { it.username == "sam" }
        val gitea = store.getVisibleApplications().body()!!
            .first { it.application?.name == "Gitea" }.application!!

        store.assignRoleToUser(gitea.id!!, sam.id!!, "maintainer")
        val roles = store.getUserRoles(sam.id).body()!!
        assertTrue(roles.contains("APP_${gitea.id}_maintainer"))

        store.removeRoleFromUser(gitea.id, sam.id, "maintainer")
        assertFalse(store.getUserRoles(sam.id).body()!!.contains("APP_${gitea.id}_maintainer"))
    }

    @Test
    fun `deleting admin user returns 403 while deleting standard user succeeds`() = runBlocking {
        val users = store.getAllUsers().body()!!
        val admin = users.first { it.username == "demo-admin" }
        val guest = users.first { it.username == "jordan" }

        val adminDelete = store.deleteUser(admin.id!!)
        assertEquals(403, adminDelete.code())
        assertTrue(adminDelete.errorBody()!!.string().contains("Admin users cannot be deleted"))

        val guestDelete = store.deleteUser(guest.id!!)
        assertTrue(guestDelete.isSuccessful)
        assertEquals(2, store.getAllUsers().body()!!.size)
    }

    @Test
    fun `creating user validates uniqueness and supports updating profile`() = runBlocking {
        val created = store.createUser(User(username = "newbie", email = "new@demo.porturl.local"))
        assertEquals(201, created.code())
        assertNotNull(created.body()?.id)

        val duplicateUsername = store.createUser(User(username = "NEWBIE", email = "other@demo.porturl.local"))
        assertEquals(409, duplicateUsername.code())

        val duplicateEmail = store.createUser(User(username = "other", email = "new@demo.porturl.local"))
        assertEquals(409, duplicateEmail.code())

        val updatedCurrent = store.updateCurrentUser(UserUpdateRequest(firstName = "Updated", image = "avatar.png"))
        assertTrue(updatedCurrent.isSuccessful)
        assertEquals("Updated", updatedCurrent.body()?.firstName)
        assertEquals("${DemoModeManager.DEMO_BACKEND_URL}/api/images/avatar.png", updatedCurrent.body()?.imageUrl)
    }

    @Test
    fun `category and application CRUD, reordering, move, and layout reset work end to end`() = runBlocking {
        val newCat = store.addCategory(Category(name = "Custom Lab", description = "Sandbox")).body()!!
        val newApp = store.createApplication(
            ApplicationCreateRequest(
                name = "BookStack",
                url = "https://www.bookstackapp.com",
                icon = "bookstack.svg",
                categories = listOf(newCat)
            )
        ).body()!!

        val appsInNewCat = store.findApplicationsByCategory(newCat.id!!).body()!!
        assertEquals(listOf(newApp.id), appsInNewCat.map { it.id })

        // Update app
        val renamed = store.updateApplication(
            newApp.id!!,
            ApplicationUpdateRequest(name = "BookStack Wiki", url = "https://www.bookstackapp.com", categories = listOf(newCat))
        ).body()!!
        assertEquals("BookStack Wiki", renamed.name)

        // Move app to first category & reorder
        val firstCat = store.findAllCategories(includeEmpty = false).body()!!.first()
        store.moveApplication(
            newApp.id,
            MoveApplicationRequest(fromCategoryId = newCat.id, toCategoryId = firstCat.id, targetIndex = 0)
        )
        assertEquals(newApp.id, store.findApplicationsByCategory(firstCat.id!!).body()!!.first().id)

        // Sort mode alphabetical
        store.updateCategorySortMode(
            firstCat.id,
            UpdateCategorySortModeRequest(UpdateCategorySortModeRequest.ApplicationSortMode.ALPHABETICAL)
        )
        val sortedNames = store.findApplicationsByCategory(firstCat.id).body()!!.map { it.name!! }
        assertEquals(sortedNames.sortedBy { it.lowercase() }, sortedNames)

        // Reorder categories & reset layout
        val allCats = store.findAllCategories(includeEmpty = true).body()!!
        store.reorderCategories(allCats.reversed().mapIndexed { i, c -> CategoryReorderRequest(c.id, i) })
        assertEquals(allCats.last().id, store.findAllCategories(includeEmpty = true).body()!!.first().id)

        store.resetUserLayout()
        assertEquals(firstCat.id, store.findAllCategories(includeEmpty = true).body()!!.first().id)

        // Delete app and category
        assertTrue(store.deleteApplication(newApp.id).isSuccessful)
        assertTrue(store.deleteCategory(newCat.id).isSuccessful)
    }

    @Test
    fun `branding update, reset, and export-import round trip work`() = runBlocking {
        val updated = store.updateBranding(
            BrandingUpdateRequest(
                name = "My Homelab",
                logo = "grafana.svg",
                colorSource = "predefined",
                predefinedPalette = "Ocean",
                allowUserColorOverride = false
            )
        ).body()!!
        assertEquals("My Homelab", updated.name)
        assertEquals(Branding.ColorSource.PREDEFINED, updated.colorSource)
        assertEquals(false, updated.allowUserColorOverride)

        val exported = store.exportData().body()!!
        assertEquals("My Homelab", exported.branding?.name)
        assertEquals(4, exported.categories?.size)
        assertEquals(10, exported.applications?.size)

        store.resetBranding()
        assertEquals("PortUrl Demo", store.getBranding().body()?.name)

        store.importData(exported)
        assertEquals("My Homelab", store.getBranding().body()?.name)
        assertEquals(10, store.getVisibleApplications().body()?.size)
    }

    @Test
    fun `image upload, icon catalog search, favicon fetch, and realm scan work offline`() = runBlocking {
        val body = byteArrayOf(1, 2, 3, 4).toRequestBody("image/png".toMediaType())
        val part = MultipartBody.Part.createFormData("file", "photo.png", body)
        val upload = store.uploadImage(part)
        assertTrue(upload.isSuccessful)
        val filename = upload.body()!!.filename!!
        assertTrue(store.serveImage(filename).isSuccessful)

        val icons = store.searchIcons("graf", 10).body()!!
        assertEquals(1, icons.size)
        assertEquals("grafana", icons.first().reference)

        val fetched = store.fetchIconFromCatalog(IconFetchRequest(reference = "grafana")).body()!!
        assertEquals("grafana.svg", fetched.filename)

        val faviconKnown = store.fetchFaviconFromUrl(FaviconFetchRequest(url = "https://grafana.com")).body()!!
        assertEquals("grafana.svg", faviconKnown.filename)
        val faviconGeneric = store.fetchFaviconFromUrl(FaviconFetchRequest(url = "https://example.org")).body()!!
        assertEquals("generic-web.svg", faviconGeneric.filename)

        assertEquals(listOf("demo-homelab", "master"), store.listRealms().body())
        assertTrue(store.scanRealmClients("demo-homelab").body()!!.isNotEmpty())

        store.reset()
        assertEquals(0, imageStore.size())
    }
}
