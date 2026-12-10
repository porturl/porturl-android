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
    fun `deleting admin or reserved standard persona returns 403 while deleting guest succeeds`() = runBlocking {
        val users = store.getAllUsers().body()!!
        val admin = users.first { it.username == "demo-admin" }
        val sam = users.first { it.username == "sam" }
        val guest = users.first { it.username == "jordan" }

        val adminDelete = store.deleteUser(admin.id!!)
        assertEquals(403, adminDelete.code())
        assertTrue(adminDelete.errorBody()!!.string().contains("Admin users cannot be deleted"))

        val standardDelete = store.deleteUser(sam.id!!)
        assertEquals(403, standardDelete.code())

        val guestDelete = store.deleteUser(guest.id!!)
        assertTrue(guestDelete.isSuccessful)
        assertEquals(2, store.getAllUsers().body()!!.size)

        assertEquals(404, store.deleteUser(9999L).code())
        assertEquals(404, store.getUserById(9999L).code())
        assertEquals(404, store.getUserRoles(9999L).code())
    }

    @Test
    fun `renaming an application migrates user access grants so standard persona retains visibility`() = runBlocking {
        val jellyfin = store.getVisibleApplications().body()!!
            .first { it.application?.name == "Jellyfin" }.application!!

        val renamed = store.updateApplication(
            jellyfin.id!!,
            ApplicationUpdateRequest(name = "Media Hub", url = jellyfin.url)
        )
        assertTrue(renamed.isSuccessful)

        manager.switchPersona(DemoPersona.STANDARD_USER)
        val visibleNames = store.getVisibleApplications().body()!!.mapNotNull { it.application?.name }
        assertTrue("Standard user must keep visibility after rename", "Media Hub" in visibleNames)
        val samRoles = store.getCurrentUserRoles().body()!!
        assertTrue("APP_MEDIA_HUB_ACCESS" in samRoles)
        assertFalse("APP_JELLYFIN_ACCESS" in samRoles)
    }

    @Test
    fun `export and import preserves application IDs for retained grants and restores custom category app order`() = runBlocking {
        val appsBefore = store.getVisibleApplications().body()!!.mapNotNull { it.application }
        val grafana = appsBefore.first { it.name == "Grafana" }
        val nextcloud = appsBefore.first { it.name == "Nextcloud" }
        val monitoringCat = store.findAllCategories(includeEmpty = false).body()!!.first { it.name == "Monitoring" }

        // Delete Grafana, reorder Monitoring apps, save as global default, then export & re-import
        assertTrue(store.deleteApplication(grafana.id!!).isSuccessful)
        val monitoringAppsBefore = store.findApplicationsByCategory(monitoringCat.id!!).body()!!
        val reversedIds = monitoringAppsBefore.mapNotNull { it.id }.reversed()
        val reversedNames = monitoringAppsBefore.mapNotNull { it.name }.reversed()
        assertTrue(store.reorderApplicationsInCategory(monitoringCat.id, reversedIds).isSuccessful)
        assertTrue(store.saveLayoutAsGlobalDefault().isSuccessful)

        val exported = store.exportData().body()!!
        assertTrue(store.importData(exported).isSuccessful)

        // Verify category application order was restored
        val monitoringAppsAfter = store.findApplicationsByCategory(monitoringCat.id).body()!!
        assertEquals(reversedNames, monitoringAppsAfter.mapNotNull { it.name })

        // Verify Nextcloud kept its ID and Sam still sees Nextcloud (not shifted onto another app)
        val nextcloudAfter = store.findOneApplication(nextcloud.id!!).body()
        assertEquals("Nextcloud", nextcloudAfter?.name)

        manager.switchPersona(DemoPersona.STANDARD_USER)
        val samVisible = store.getVisibleApplications().body()!!.mapNotNull { it.application?.name }
        assertTrue("Nextcloud" in samVisible)
        assertFalse("Paperless-ngx" in samVisible)
    }

    @Test
    fun `creating user validates uniqueness and supports updating profile`() = runBlocking {
        assertEquals(400, store.createUser(User(username = "   ")).code())

        val created = store.createUser(User(username = "newbie", email = "new@demo.porturl.local"))
        assertEquals(201, created.code())
        val createdId = created.body()!!.id!!
        assertNotNull(createdId)

        val duplicateUsername = store.createUser(User(username = "NEWBIE", email = "other@demo.porturl.local"))
        assertEquals(409, duplicateUsername.code())

        val duplicateEmail = store.createUser(User(username = "other", email = "new@demo.porturl.local"))
        assertEquals(409, duplicateEmail.code())

        assertEquals(409, store.updateUser(createdId, User(username = "sam")).code())
        assertEquals(409, store.updateUser(createdId, User(username = "newbie", email = "sam@demo.porturl.local")).code())
        assertEquals(404, store.updateUser(9999L, User(username = "missing")).code())
        assertTrue(store.updateUser(createdId, User(username = "newbie2", email = "new2@demo.porturl.local", firstName = "New")).isSuccessful)

        val updatedCurrent = store.updateCurrentUser(UserUpdateRequest(firstName = "Updated", image = "avatar.png"))
        assertTrue(updatedCurrent.isSuccessful)
        assertEquals("Updated", updatedCurrent.body()?.firstName)
        assertEquals("${DemoModeManager.DEMO_BACKEND_URL}/api/images/avatar.png", updatedCurrent.body()?.imageUrl)
    }

    @Test
    fun `category and application CRUD, reordering, move, and layout reset work end to end`() = runBlocking {
        assertEquals(400, store.addCategory(Category(name = " ")).code())
        assertEquals(409, store.addCategory(Category(name = "Monitoring")).code())
        assertEquals(404, store.findCategoryById(9999L).code())
        assertEquals(404, store.updateCategory(9999L, Category(name = "X")).code())
        assertEquals(404, store.deleteCategory(9999L).code())
        assertEquals(404, store.findApplicationsByCategory(9999L).code())
        assertEquals(404, store.reorderApplicationsInCategory(9999L, emptyList()).code())
        assertEquals(404, store.updateCategorySortMode(9999L, UpdateCategorySortModeRequest(UpdateCategorySortModeRequest.ApplicationSortMode.CUSTOM)).code())
        assertEquals(400, store.createApplication(ApplicationCreateRequest(name = " ")).code())
        assertEquals(404, store.findOneApplication(9999L).code())
        assertEquals(404, store.updateApplication(9999L, ApplicationUpdateRequest(name = "X")).code())
        assertEquals(404, store.deleteApplication(9999L).code())
        assertEquals(404, store.getApplicationRoles(9999L).code())
        assertEquals(404, store.moveApplication(9999L, MoveApplicationRequest(1, 1, 0)).code())
        assertEquals(404, store.setApplicationCategories(9999L, listOf(1)).code())

        val newCat = store.addCategory(Category(name = "Custom Lab", description = "Sandbox")).body()!!
        val newApp = store.createApplication(
            ApplicationCreateRequest(
                name = "BookStack",
                url = "https://www.bookstackapp.com",
                icon = "bookstack.svg",
                clientId = "bookstack",
                realm = "demo-homelab",
                categories = listOf(newCat)
            )
        ).body()!!
        assertEquals(listOf("admin", "user"), store.getApplicationRoles(newApp.id!!).body())

        val appsInNewCat = store.findApplicationsByCategory(newCat.id!!).body()!!
        assertEquals(listOf(newApp.id), appsInNewCat.map { it.id })

        // Update app
        val renamed = store.updateApplication(
            newApp.id,
            ApplicationUpdateRequest(name = "BookStack Wiki", url = "https://www.bookstackapp.com", categories = listOf(newCat))
        ).body()!!
        assertEquals("BookStack Wiki", renamed.name)

        // Move app to first category & reorder
        val firstCat = store.findAllCategories(includeEmpty = false).body()!!.first()
        assertEquals(400, store.moveApplication(newApp.id, MoveApplicationRequest(newCat.id, null, 0)).code())
        assertEquals(404, store.moveApplication(newApp.id, MoveApplicationRequest(newCat.id, 9999L, 0)).code())
        store.moveApplication(
            newApp.id,
            MoveApplicationRequest(fromCategoryId = newCat.id, toCategoryId = firstCat.id, targetIndex = 0)
        )
        assertEquals(newApp.id, store.findApplicationsByCategory(firstCat.id!!).body()!!.first().id)

        // Set multiple categories
        assertTrue(store.setApplicationCategories(newApp.id, listOf(newCat.id, firstCat.id)).isSuccessful)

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
        assertEquals(400, store.uploadImage(null).code())
        assertEquals(404, store.serveImage("missing.png").code())

        listOf("image/png" to "png", "image/jpeg" to "jpg", "image/webp" to "webp", "image/gif" to "gif", "image/svg+xml" to "svg")
            .forEach { (mime, ext) ->
                val body = byteArrayOf(1, 2, 3, 4).toRequestBody(mime.toMediaType())
                val part = MultipartBody.Part.createFormData("file", "photo.$ext", body)
                val upload = store.uploadImage(part)
                assertTrue(upload.isSuccessful)
                val filename = upload.body()!!.filename!!
                assertTrue(filename.endsWith(".$ext"))
                assertTrue(store.serveImage(filename).isSuccessful)
            }

        assertTrue(store.searchIcons(null, 5).body()!!.size == 5)
        val icons = store.searchIcons("graf", 10).body()!!
        assertEquals(1, icons.size)
        assertEquals("grafana", icons.first().reference)

        val fetched = store.fetchIconFromCatalog(IconFetchRequest(reference = "grafana")).body()!!
        assertEquals("grafana.svg", fetched.filename)
        assertEquals("generic-web.svg", store.fetchIconFromCatalog(IconFetchRequest(reference = "unknown-ref")).body()!!.filename)

        val faviconKnown = store.fetchFaviconFromUrl(FaviconFetchRequest(url = "https://grafana.com")).body()!!
        assertEquals("grafana.svg", faviconKnown.filename)
        val faviconGeneric = store.fetchFaviconFromUrl(FaviconFetchRequest(url = "https://example.org")).body()!!
        assertEquals("generic-web.svg", faviconGeneric.filename)

        assertEquals(listOf("demo-homelab", "master"), store.listRealms().body())
        assertTrue(store.scanRealmClients("demo-homelab").body()!!.isNotEmpty())
        assertTrue(store.scanRealmClients("unknown").body()!!.isEmpty())

        store.reset()
        assertEquals(0, imageStore.size())
    }
}
