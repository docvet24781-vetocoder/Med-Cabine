package com.medcabine.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.medcabine.app.data.CatalogueRepository
import com.medcabine.app.data.OperationRepository
import com.medcabine.app.data.PurchaseLineDraft
import com.medcabine.app.data.local.OperationEntity
import com.medcabine.app.data.local.ProductEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

class PurchaseViewModel(
    private val catalogueRepository: CatalogueRepository,
    private val operationRepository: OperationRepository
) : ViewModel() {
    fun searchProducts(workspaceId: String, query: String): Flow<List<ProductEntity>> =
        catalogueRepository.observeCatalogue(
            workspaceId = workspaceId,
            query = query,
            includeArchived = false,
            limit = 30
        )

    fun createProduct(
        workspaceId: String,
        name: String,
        unit: String,
        onResult: (Result<ProductEntity>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching { catalogueRepository.createProduct(workspaceId, name, unit) })
        }
    }

    fun lookupProductByCode(
        workspaceId: String,
        code: String,
        onResult: (Result<ProductEntity?>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching {
                val product = catalogueRepository.findByCode(workspaceId, code)?.product
                require(product == null || !product.isArchived) {
                    "Ce produit est archivé. Restaurez-le avant de l'ajouter à un achat."
                }
                product
            })
        }
    }

    fun recordPurchase(
        workspaceId: String,
        lines: List<PurchaseLineDraft>,
        occurredAt: Long,
        supplierName: String,
        note: String,
        requestId: String,
        onResult: (Result<OperationEntity>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(
                runCatching {
                    operationRepository.recordPurchase(
                        workspaceId = workspaceId,
                        lines = lines,
                        occurredAt = occurredAt,
                        note = note,
                        supplierName = supplierName,
                        requestId = requestId
                    )
                }
            )
        }
    }
}

class PurchaseViewModelFactory(
    private val catalogueRepository: CatalogueRepository,
    private val operationRepository: OperationRepository
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass.isAssignableFrom(PurchaseViewModel::class.java))
        return PurchaseViewModel(catalogueRepository, operationRepository) as T
    }
}
