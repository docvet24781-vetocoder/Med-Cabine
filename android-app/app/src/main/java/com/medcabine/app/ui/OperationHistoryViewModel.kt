package com.medcabine.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import com.medcabine.app.data.OperationHistoryFilter
import com.medcabine.app.data.OperationRepository
import com.medcabine.app.data.local.PaymentAllocationDetailRow
import com.medcabine.app.data.local.PurchaseLineDetailRow
import com.medcabine.app.data.local.SaleLineDetailRow

class OperationHistoryViewModel(
    private val repository: OperationRepository,
    private val saleRepository: com.medcabine.app.data.SaleRepository
) : ViewModel() {
    fun observeHistory(workspaceId: String, filter: OperationHistoryFilter) =
        repository.observeHistory(workspaceId, filter)

    fun loadPurchaseLineDetails(
        workspaceId: String,
        operationId: String,
        onResult: (Result<List<PurchaseLineDetailRow>>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching { repository.getPurchaseLineDetails(workspaceId, operationId) })
        }
    }

    fun loadSaleLineDetails(
        workspaceId: String,
        operationId: String,
        onResult: (Result<List<SaleLineDetailRow>>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching { saleRepository.getSaleLineDetails(workspaceId, operationId) })
        }
    }

    fun loadPaymentAllocationDetails(
        workspaceId: String,
        operationId: String,
        onResult: (Result<List<PaymentAllocationDetailRow>>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching { repository.getPaymentAllocationDetails(workspaceId, operationId) })
        }
    }

    fun updateSimpleOperation(
        workspaceId: String,
        operationId: String,
        amountMinor: Long,
        occurredAt: Long,
        note: String,
        onResult: (Result<com.medcabine.app.data.local.OperationEntity>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching {
                repository.updateSimpleOperation(workspaceId, operationId, amountMinor, occurredAt, note)
            })
        }
    }

    fun updatePayment(
        workspaceId: String, operationId: String, amountMinor: Long, occurredAt: Long, note: String,
        onResult: (Result<Unit>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching { repository.updatePayment(workspaceId, operationId, amountMinor, occurredAt, note); Unit })
        }
    }

    fun updateTransfer(
        workspaceId: String, operationId: String, amountMinor: Long, occurredAt: Long, note: String,
        onResult: (Result<Unit>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching { repository.updateTransfer(workspaceId, operationId, amountMinor, occurredAt, note); Unit })
        }
    }

    fun voidPurchase(
        workspaceId: String, operationId: String,
        onResult: (Result<com.medcabine.app.data.local.OperationEntity>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching { repository.voidPurchase(workspaceId, operationId) })
        }
    }

    fun voidSale(
        workspaceId: String, operationId: String,
        onResult: (Result<com.medcabine.app.data.local.OperationEntity>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching { saleRepository.cancelSale(workspaceId, operationId) })
        }
    }

    fun voidLinkedOperation(
        workspaceId: String,
        operationId: String,
        onResult: (Result<com.medcabine.app.data.local.OperationEntity>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching { repository.voidLinkedOperation(workspaceId, operationId) })
        }
    }

    fun voidSimpleOperation(
        workspaceId: String,
        operationId: String,
        onResult: (Result<com.medcabine.app.data.local.OperationEntity>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching { repository.voidSimpleOperation(workspaceId, operationId) })
        }
    }
}

class OperationHistoryViewModelFactory(
    private val repository: OperationRepository,
    private val saleRepository: com.medcabine.app.data.SaleRepository
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass.isAssignableFrom(OperationHistoryViewModel::class.java))
        return OperationHistoryViewModel(repository, saleRepository) as T
    }
}
