package com.medcabine.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.medcabine.app.data.CatalogueRepository
import com.medcabine.app.data.ProductCodeLookup
import com.medcabine.app.data.local.ProductEntity
import com.medcabine.app.ui.scanner.ScannedProductCode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

class CatalogueViewModel(private val repository: CatalogueRepository) : ViewModel() {
    fun observeProducts(workspaceId: String): Flow<List<ProductEntity>> =
        repository.observeProducts(workspaceId)

    fun lookupCode(workspaceId: String, rawCode: String, onResult: (Result<ProductCodeLookup?>) -> Unit) {
        viewModelScope.launch {
            onResult(runCatching { repository.findByCode(workspaceId, rawCode) })
        }
    }

    fun createProduct(
        workspaceId: String,
        name: String,
        unit: String,
        scannedCode: ScannedProductCode?,
        onResult: (Result<ProductEntity>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching { repository.createProduct(workspaceId, name, unit, scannedCode) })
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
