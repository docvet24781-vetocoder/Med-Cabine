package com.medcabine.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.medcabine.app.data.CatalogueRepository
import com.medcabine.app.data.ProductCodeInput
import com.medcabine.app.data.ProductCodeLookup
import com.medcabine.app.data.local.ProductEntity
import androidx.paging.PagingData
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

class CatalogueViewModel(private val repository: CatalogueRepository) : ViewModel() {
    fun observeCatalogue(
        workspaceId: String,
        query: String,
        includeArchived: Boolean
    ): Flow<List<ProductEntity>> =
        repository.observeCatalogue(workspaceId, query, includeArchived)

    fun observeProducts(workspaceId: String): Flow<List<ProductEntity>> =
        repository.observeProducts(workspaceId)

    fun observeProductCount(workspaceId: String): Flow<Int> =
        repository.observeProductCount(workspaceId)

    fun pagedCatalogue(workspaceId: String, query: String, includeArchived: Boolean): Flow<PagingData<ProductEntity>> =
        repository.pagedCatalogue(workspaceId, query, includeArchived)

    fun lookupCode(workspaceId: String, rawCode: String, onResult: (Result<ProductCodeLookup?>) -> Unit) {
        viewModelScope.launch {
            onResult(runCatching { repository.findByCode(workspaceId, rawCode) })
        }
    }

    fun createProduct(
        workspaceId: String,
        name: String,
        unit: String,
        scannedCode: ProductCodeInput?,
        onResult: (Result<ProductEntity>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching { repository.createProduct(workspaceId, name, unit, scannedCode) })
        }
    }

    fun updateProduct(
        workspaceId: String,
        productId: String,
        name: String,
        unit: String,
        onResult: (Result<ProductEntity>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching { repository.updateProduct(workspaceId, productId, name, unit) })
        }
    }

    fun observeProductCodes(workspaceId: String, productId: String) =
        repository.observeProductCodes(workspaceId, productId)

    fun loadPriceHistory(
        workspaceId: String,
        productId: String,
        onResult: (Result<List<com.medcabine.app.data.local.PriceHistoryEntity>>) -> Unit
    ) {
        viewModelScope.launch { onResult(runCatching { repository.getPriceHistory(workspaceId, productId) }) }
    }

    fun addProductCode(
        workspaceId: String,
        productId: String,
        value: String,
        format: String,
        onResult: (Result<com.medcabine.app.data.local.ProductCodeEntity>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching { repository.addProductCode(workspaceId, productId, value, format) })
        }
    }

    fun removeProductCode(
        workspaceId: String,
        productId: String,
        codeId: String,
        onResult: (Result<Boolean>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching { repository.removeProductCode(workspaceId, productId, codeId) })
        }
    }

    fun setProductArchived(
        workspaceId: String,
        productId: String,
        archived: Boolean,
        onResult: (Result<Unit>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching { repository.setProductArchived(workspaceId, productId, archived) })
        }
    }
}

class CatalogueViewModelFactory(private val repository: CatalogueRepository) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass.isAssignableFrom(CatalogueViewModel::class.java))
        return CatalogueViewModel(repository) as T
    }
}
