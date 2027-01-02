package com.medcabine.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.medcabine.app.data.CatalogueRepository
import com.medcabine.app.data.SaleLineDraft
import com.medcabine.app.data.SaleDraftLineInput
import com.medcabine.app.data.SaleDraftSnapshot
import com.medcabine.app.data.SaleRepository
import com.medcabine.app.data.local.OperationEntity
import com.medcabine.app.data.local.ProductEntity
import com.medcabine.app.data.local.SaleHistoryRow
import com.medcabine.app.data.local.SaleLineDetailRow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

class SaleViewModel(
    private val catalogueRepository: CatalogueRepository,
    private val saleRepository: SaleRepository
) : ViewModel() {
    fun searchProducts(workspaceId: String, query: String): Flow<List<ProductEntity>> =
        catalogueRepository.observeCatalogue(
            workspaceId = workspaceId,
            query = query,
            includeArchived = false,
            limit = 30
        )

    fun observeSales(workspaceId: String, search: String): Flow<List<SaleHistoryRow>> =
        saleRepository.observeSales(workspaceId, search)

    fun observeSaleLines(workspaceId: String, operationId: String): Flow<List<SaleLineDetailRow>> =
        saleRepository.observeSaleLines(workspaceId, operationId)

    fun lookupProductByCode(
        workspaceId: String,
        code: String,
        onResult: (Result<ProductEntity?>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching {
                val product = catalogueRepository.findByCode(workspaceId, code)?.product
                require(product == null || !product.isArchived) {
                    "Ce produit est archivé. Restaurez-le avant de l'ajouter à une vente."
                }
                product
            })
        }
    }

    fun loadDraft(workspaceId: String, onResult: (Result<SaleDraftSnapshot?>) -> Unit) {
        viewModelScope.launch { onResult(runCatching { saleRepository.loadSaleDraft(workspaceId) }) }
    }

    fun saveDraft(
        workspaceId: String,
        requestId: String,
        customerName: String,
        note: String,
        lines: List<SaleDraftLineInput>,
        onResult: (Result<Unit>) -> Unit = {}
    ) {
        viewModelScope.launch {
            onResult(runCatching {
                saleRepository.saveSaleDraft(workspaceId, requestId, customerName, note, lines)
            })
        }
    }

    fun loadProducts(
        workspaceId: String,
        productIds: List<String>,
        onResult: (Result<List<ProductEntity>>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching {
                productIds.map { productId ->
                    catalogueRepository.getProduct(workspaceId, productId)
                        ?: throw IllegalArgumentException("A product in this sale no longer belongs to this workspace.")
                }
            })
        }
    }

    fun updateSale(
        workspaceId: String,
        operationId: String,
        lines: List<SaleLineDraft>,
        occurredAt: Long,
        customerName: String,
        note: String,
        requestId: String,
        onResult: (Result<OperationEntity>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching {
                saleRepository.updateSale(
                    workspaceId = workspaceId,
                    operationId = operationId,
                    lines = lines,
                    occurredAt = occurredAt,
                    customerName = customerName,
                    note = note,
                    requestId = requestId
                )
            })
        }
    }

    fun recordSale(
        workspaceId: String,
        lines: List<SaleLineDraft>,
        occurredAt: Long,
        customerName: String,
        note: String,
        requestId: String,
        onResult: (Result<OperationEntity>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching {
                saleRepository.recordSale(
                    workspaceId = workspaceId,
                    lines = lines,
                    occurredAt = occurredAt,
                    customerName = customerName,
                    note = note,
                    requestId = requestId
                )
            })
        }
    }

    fun cancelSale(
        workspaceId: String,
        operationId: String,
        onResult: (Result<OperationEntity>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching { saleRepository.cancelSale(workspaceId, operationId) })
        }
    }
}

class SaleViewModelFactory(
    private val catalogueRepository: CatalogueRepository,
    private val saleRepository: SaleRepository
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass.isAssignableFrom(SaleViewModel::class.java))
        return SaleViewModel(catalogueRepository, saleRepository) as T
    }
}
