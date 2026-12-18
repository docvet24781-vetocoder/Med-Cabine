package com.medcabine.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.medcabine.app.data.InventoryRepository
import com.medcabine.app.data.local.StockBalanceRow
import com.medcabine.app.data.local.StockMovementEntity
import com.medcabine.app.data.local.StockMovementEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

class InventoryViewModel(private val repository: InventoryRepository) : ViewModel() {
    fun observeBalances(workspaceId: String, query: String): Flow<List<StockBalanceRow>> =
        repository.observeBalances(workspaceId, query)

    fun observeMovements(workspaceId: String, productId: String): Flow<List<StockMovementEntity>> =
        repository.observeMovements(workspaceId, productId)

    fun adjustStock(
        workspaceId: String,
        productId: String,
        quantityDeltaMilli: Long,
        reason: String,
        requestId: String,
        onResult: (Result<StockMovementEntity>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching {
                repository.adjustStock(workspaceId, productId, quantityDeltaMilli, reason, requestId)
            })
        }
    }
}

class InventoryViewModelFactory(
    private val repository: InventoryRepository
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass.isAssignableFrom(InventoryViewModel::class.java))
        return InventoryViewModel(repository) as T
    }
}
