package com.medcabine.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.medcabine.app.data.OperationHistoryFilter
import com.medcabine.app.data.OperationRepository

class OperationHistoryViewModel(private val repository: OperationRepository) : ViewModel() {
    fun observeHistory(workspaceId: String, filter: OperationHistoryFilter) =
        repository.observeHistory(workspaceId, filter)
}

class OperationHistoryViewModelFactory(private val repository: OperationRepository) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass.isAssignableFrom(OperationHistoryViewModel::class.java))
        return OperationHistoryViewModel(repository) as T
    }
}
