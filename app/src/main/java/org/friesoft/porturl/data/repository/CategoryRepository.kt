package org.friesoft.porturl.data.repository

import org.friesoft.porturl.client.api.CategoryApi
import org.friesoft.porturl.client.model.Category
import org.friesoft.porturl.client.model.CategoryReorderRequest
import org.friesoft.porturl.client.model.UpdateCategorySortModeRequest
import retrofit2.HttpException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CategoryRepository @Inject constructor(private val categoryApi: CategoryApi) {

    suspend fun getAllCategories(includeEmpty: Boolean = false): List<Category> {
        val response = categoryApi.findAllCategories(includeEmpty = includeEmpty)
        if (!response.isSuccessful) throw HttpException(response)
        return response.body() ?: emptyList()
    }

    suspend fun getCategoryById(id: Long): Category {
        val response = categoryApi.findCategoryById(id)
        if (!response.isSuccessful) throw HttpException(response)
        return response.body() ?: throw Exception("Category not found")
    }

    suspend fun createCategory(category: Category): Category {
        val response = categoryApi.addCategory(category)
        if (!response.isSuccessful) throw HttpException(response)
        return response.body() ?: throw Exception("Failed to create category")
    }

    suspend fun updateCategory(category: Category): Category {
        val response = categoryApi.updateCategory(category.id ?: 0L, category)
        if (!response.isSuccessful) throw HttpException(response)
        return response.body() ?: throw Exception("Failed to update category")
    }

    suspend fun deleteCategory(id: Long) {
        val response = categoryApi.deleteCategory(id)
        if (!response.isSuccessful) throw HttpException(response)
    }

    suspend fun reorderCategories(requests: List<CategoryReorderRequest>) {
        if (requests.isNotEmpty()) {
            val response = categoryApi.reorderCategories(requests)
            if (!response.isSuccessful) throw HttpException(response)
        }
    }

    suspend fun getApplicationsByCategory(id: Long): List<org.friesoft.porturl.client.model.Application> {
        val response = categoryApi.findApplicationsByCategory(id)
        if (!response.isSuccessful) throw HttpException(response)
        return response.body() ?: emptyList()
    }

    suspend fun reorderApplicationsInCategory(categoryId: Long, applicationIds: List<Long>): Category? {
        val response = categoryApi.reorderApplicationsInCategory(categoryId, applicationIds)
        if (!response.isSuccessful) throw HttpException(response)
        return response.body()
    }

    suspend fun updateCategorySortMode(
        categoryId: Long,
        sortMode: UpdateCategorySortModeRequest.ApplicationSortMode
    ): Category? {
        val response = categoryApi.updateCategorySortMode(
            categoryId,
            UpdateCategorySortModeRequest(applicationSortMode = sortMode)
        )
        if (!response.isSuccessful) throw HttpException(response)
        return response.body()
    }

    suspend fun resetUserLayout() {
        val response = categoryApi.resetUserLayout()
        if (!response.isSuccessful) throw HttpException(response)
    }
}
