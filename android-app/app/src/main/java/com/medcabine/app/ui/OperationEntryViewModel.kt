package com.medcabine.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.medcabine.app.data.OperationRepository
import com.medcabine.app.data.local.OperationEntity
import com.medcabine.app.data.local.TransferEntity
import kotlinx.coroutines.launch

class OperationEntryViewModel(private val repository: OperationRepository) : ViewModel() {
    fun recordExpense(workspaceId: String, amountMinor: Long, occurredAt: Long, note: String, onResult: (Result<OperationEntity>) -> Unit) {
        viewModelScope.launch { onResult(runCatching { repository.recordExpense(workspaceId, amountMinor, occurredAt, note) }) }
    }
    fun recordIncome(workspaceId: String, amountMinor: Long, occurredAt: Long, note: String, onResult: (Result<OperationEntity>) -> Unit) {
        viewModelScope.launch { onResult(runCatching { repository.recordIncome(workspaceId, amountMinor, occurredAt, note) }) }
    }
    fun recordTransfer(sourceId: String, destinationId: String, amountMinor: Long, occurredAt: Long, note: String, onResult: (Result<TransferEntity>) -> Unit) {
        viewModelScope.launch { onResult(runCatching { repository.recordTransfer(sourceId, destinationId, amountMinor, occurredAt, note) }) }
    }
}
class OperationEntryViewModelFactory(private val repository: OperationRepository) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass.isAssignableFrom(OperationEntryViewModel::class.java))
        return OperationEntryViewModel(repository) as T
    }
}
