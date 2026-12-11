package com.medcabine.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.medcabine.app.data.WorkspaceRepository
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class WorkspaceViewModel(private val repository: WorkspaceRepository) : ViewModel() {
    val workspaces = repository.observeActive().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 0),
        initialValue = emptyList()
    )

    fun createWorkspace(name: String, onCreated: (String) -> Unit) {
        viewModelScope.launch {
            val workspace = repository.createWorkspace(name)
            onCreated(workspace.id)
        }
    }

    fun archiveWorkspace(id: String) {
        viewModelScope.launch { repository.archiveWorkspace(id) }
    }
}

class WorkspaceViewModelFactory(
    private val repository: WorkspaceRepository
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass.isAssignableFrom(WorkspaceViewModel::class.java))
        return WorkspaceViewModel(repository) as T
    }
}
