package org.friesoft.porturl.viewmodels

import org.friesoft.porturl.client.model.Application
import org.friesoft.porturl.client.model.Category
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApplicationListStateTest {

    private val catInfra = Category(
        id = 1L,
        name = "Infra",
        sortOrder = 0,
        applicationSortMode = Category.ApplicationSortMode.ALPHABETICAL,
        isPersonal = false
    )
    private val catFav = Category(
        id = 2L,
        name = "Favorites",
        sortOrder = 1,
        applicationSortMode = Category.ApplicationSortMode.CUSTOM,
        isPersonal = true
    )
    private val appGrafana = Application(id = 10L, name = "Grafana", url = "https://grafana.local")
    private val appGitea = Application(id = 20L, name = "Gitea", url = "https://git.local")

    @Test
    fun `isReorderEnabled is true when search is blank and false when searching`() {
        val idle = ApplicationListState(searchQuery = "")
        assertTrue(idle.isReorderEnabled)

        val searching = ApplicationListState(searchQuery = "graf")
        assertFalse(searching.isReorderEnabled)
    }

    @Test
    fun `filteredCategories returns all categories when query is blank`() {
        val state = ApplicationListState(
            categories = listOf(
                CategoryWithApps(catInfra, listOf(appGrafana, appGitea)),
                CategoryWithApps(catFav, emptyList())
            ),
            searchQuery = ""
        )
        assertEquals(2, state.filteredCategories.size)
        assertEquals(2, state.filteredCategories[0].applications.size)
    }

    @Test
    fun `filteredCategories filters by application name and preserves matching category name`() {
        val state = ApplicationListState(
            categories = listOf(
                CategoryWithApps(catInfra, listOf(appGrafana, appGitea)),
                CategoryWithApps(catFav, listOf(appGitea))
            ),
            searchQuery = "graf"
        )
        assertEquals(1, state.filteredCategories.size)
        assertEquals("Infra", state.filteredCategories[0].category.name)
        assertEquals(listOf("Grafana"), state.filteredCategories[0].applications.map { it.name })
    }
}
