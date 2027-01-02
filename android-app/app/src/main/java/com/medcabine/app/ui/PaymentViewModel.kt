package com.medcabine.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.medcabine.app.data.OperationRepository
import com.medcabine.app.data.local.OperationEntity
import com.medcabine.app.data.local.PurchaseBalanceRow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

class PaymentViewModel(private val repository: OperationRepository) : ViewModel() {
    fun observeOpenPurchases(workspaceId: String): Flow<List<PurchaseBalanceRow>> =
        repository.observeOpenPurchaseBalances(workspaceId, 100)

    fun observePurchases(workspaceId: String): Flow<List<PurchaseBalanceRow>> =
        repository.observePurchaseBalances(workspaceId, 100)

    fun recordMultiplePayment(workspaceId: String, purchaseIds: List<String>, amountMinor: Long, occurredAt: Long, note: String, onResult: (Result<OperationEntity>) -> Unit) {
        viewModelScope.launch {
            onResult(runCatching {
                repository.recordPaymentAcrossPurchases(workspaceId, purchaseIds, amountMinor, occurredAt, note)
            })
        }
    }

    fun recordPayment(workspaceId: String, purchaseId: String, amountMinor: Long, occurredAt: Long, note: String, onResult: (Result<OperationEntity>) -> Unit) {
        viewModelScope.launch {
            onResult(runCatching { repository.recordPayment(workspaceId, purchaseId, amountMinor, occurredAt, note) })
        }
    }
}

class PaymentViewModelFactory(private val repository: OperationRepository) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass.isAssignableFrom(PaymentViewModel::class.java))
        return PaymentViewModel(repository) as T
    }
}
