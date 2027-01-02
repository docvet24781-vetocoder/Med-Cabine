package com.medcabine.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.medcabine.app.data.DashboardRepository

class DashboardViewModel(private val repository: DashboardRepository) : ViewModel() {
    fun observeDashboard(workspaceId: String) = repository.observeDashboard(workspaceId)
}

class DashboardViewModelFactory(private val repository: DashboardRepository) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass.isAssignableFrom(DashboardViewModel::class.java))
        return DashboardViewModel(repository) as T
    }
}
