package org.friesoft.porturl.data.repository

import org.friesoft.porturl.client.api.ApplicationApi
import org.friesoft.porturl.client.model.Application
import org.friesoft.porturl.client.model.ApplicationUpdateRequest
import org.friesoft.porturl.client.model.Category
import org.friesoft.porturl.client.model.MoveApplicationRequest
import retrofit2.HttpException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ApplicationRepository @Inject constructor(
    private val applicationApi: ApplicationApi
) {

    suspend fun getAllApplications(): List<Application> {
        val response = applicationApi.getVisibleApplications()
        if (!response.isSuccessful) throw HttpException(response)
        return response.body()?.mapNotNull { it.application } ?: emptyList()
    }

    suspend fun getAllApplicationsWithRoles(): List<org.friesoft.porturl.client.model.ApplicationWithRolesDto> {
        val response = applicationApi.getVisibleApplications()
        if (!response.isSuccessful) throw HttpException(response)
        return response.body() ?: emptyList()
    }

    suspend fun getApplicationById(id: Long): Application {
        val response = applicationApi.findOneApplication(id)
        if (!response.isSuccessful) throw HttpException(response)
        return response.body() ?: throw Exception("Application not found")
    }

    suspend fun createApplication(application: org.friesoft.porturl.client.model.ApplicationCreateRequest): Application {
        val response = applicationApi.createApplication(application)
        if (!response.isSuccessful) throw HttpException(response)
        return response.body() ?: throw Exception("Failed to create application")
    }

    suspend fun updateApplication(id: Long, application: ApplicationUpdateRequest): Application {
        val response = applicationApi.updateApplication(id, application)
        if (!response.isSuccessful) throw HttpException(response)
        return response.body() ?: throw Exception("Failed to update application")
    }

    suspend fun deleteApplication(id: Long) {
        val response = applicationApi.deleteApplication(id)
        if (!response.isSuccessful) throw HttpException(response)
    }

    suspend fun getApplicationRoles(appId: Long): List<String> {
        val response = applicationApi.getApplicationRoles(appId)
        if (!response.isSuccessful) throw HttpException(response)
        return response.body() ?: emptyList()
    }

    suspend fun moveApplication(id: Long, request: MoveApplicationRequest): Category? {
        val response = applicationApi.moveApplication(id, request)
        if (!response.isSuccessful) throw HttpException(response)
        return response.body()
    }

    suspend fun setApplicationCategories(id: Long, categoryIds: List<Long>) {
        val response = applicationApi.setApplicationCategories(id, categoryIds)
        if (!response.isSuccessful) throw HttpException(response)
    }
}
