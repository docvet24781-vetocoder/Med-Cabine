package com.medcabine.app.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.OperationEntity
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Independent history-query regression scenarios covering combined filters,
 * search semantics, workspace isolation, stable ordering and pagination.
 */
@RunWith(AndroidJUnit4::class)
class OperationHistoryAdvancedRegressionBatchTest {
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(), MedCabineDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

    private val repository = OperationRepository(database, database.operationDao(), database.productDao())

    @After fun closeDatabase() = database.close()

    private data class Fixture(
        val id: String,
        val type: String = OperationType.EXPENSE.name,
        val amount: Long = 100L,
        val occurredAt: Long = BASE,
        val createdAt: Long = CREATED,
        val note: String? = null,
        val supplier: String? = null,
        val workspace: String = WS,
        val voided: Boolean = false
    )

    private suspend fun seed() {
        database.workspaceDao().insert(WorkspaceEntity(WS, "Main", "wallet", "green", "DZD", CREATED, CREATED))
        database.workspaceDao().insert(WorkspaceEntity(OTHER, "Other", "wallet", "green", "DZD", CREATED, CREATED))
    }

    private suspend fun assertIds(
        filter: OperationHistoryFilter,
        expected: List<String>,
        vararg fixtures: Fixture
    ) {
        seed()
        fixtures.forEach { f ->
            database.operationDao().insert(OperationEntity(
                id = f.id,
                workspaceId = f.workspace,
                operationType = f.type,
                amountMinor = f.amount,
                occurredAt = f.occurredAt,
                createdAt = f.createdAt,
                note = f.note,
                supplierName = f.supplier,
                isVoided = f.voided
            ))
        }
        val actual = repository.observeHistory(WS, filter).first().map { it.id }
        assertEquals(expected, actual)
    }

    @Test fun noteSearchFindsSubstringInsideLongDescription() = runBlocking {
        assertIds(OperationHistoryFilter(search = "restock"), listOf("a"),
            Fixture("a", note = "Urgent medicine restock needed"),
            Fixture("b", note = "Routine clinic expense"))
    }

    @Test fun noteSearchIgnoresAsciiLetterCase() = runBlocking {
        assertIds(OperationHistoryFilter(search = "VACCINE"), listOf("a"),
            Fixture("a", note = "Cold-chain vaccine delivery"),
            Fixture("b", note = "Transport"))
    }

    @Test fun supplierSearchFindsPartialSupplierName() = runBlocking {
        assertIds(OperationHistoryFilter(search = "pharma"), listOf("a"),
            Fixture("a", supplier = "Hikma Pharma Distribution"),
            Fixture("b", supplier = "Local Market"))
    }

    @Test fun searchInputIsTrimmedBeforeQueryExecution() = runBlocking {
        assertIds(OperationHistoryFilter(search = "  fuel  "), listOf("a"),
            Fixture("a", note = "Fuel for delivery"))
    }

    @Test fun searchMatchesNoteOrSupplierWithoutDuplicatingRows() = runBlocking {
        assertIds(OperationHistoryFilter(search = "clinic"), listOf("a", "b"),
            Fixture("a", note = "Clinic rent"),
            Fixture("b", supplier = "Clinic Supplies"),
            Fixture("c", note = "Unrelated"))
    }

    @Test fun emptySearchReturnsAllRowsIncludingVoidedAuditRecords() = runBlocking {
        assertIds(OperationHistoryFilter(search = ""), listOf("void", "b", "a"),
            Fixture("a", occurredAt = BASE),
            Fixture("b", occurredAt = BASE + 1),
            Fixture("void", occurredAt = BASE + 2, voided = true))
    }

    @Test fun nullNoteAndSupplierDoNotMatchNonEmptySearch() = runBlocking {
        assertIds(OperationHistoryFilter(search = "missing"), emptyList(),
            Fixture("a", note = null, supplier = null))
    }

    @Test fun unmatchedSearchReturnsEmptyResult() = runBlocking {
        assertIds(OperationHistoryFilter(search = "no-such-reference"), emptyList(),
            Fixture("a", note = "Purchase"),
            Fixture("b", supplier = "Supplier"))
    }

    @Test fun historyNeverLeaksRowsFromAnotherWorkspace() = runBlocking {
        assertIds(OperationHistoryFilter(), listOf("local"),
            Fixture("local"),
            Fixture("foreign", workspace = OTHER, occurredAt = BASE + 100))
    }

    @Test fun searchIncludesVoidedRowsForAuditCompleteness() = runBlocking {
        assertIds(OperationHistoryFilter(search = "fuel"), listOf("active", "voided"),
            Fixture("active", note = "Fuel"),
            Fixture("voided", note = "Fuel", voided = true))
    }

    @Test fun voidedAuditRowsAreIncludedBeforePageLimitIsApplied() = runBlocking {
        assertIds(OperationHistoryFilter(limit = 2), listOf("void-new", "active-new"),
            Fixture("void-new", occurredAt = BASE + 3, voided = true),
            Fixture("active-new", occurredAt = BASE + 2),
            Fixture("void-old", occurredAt = BASE + 1, voided = true),
            Fixture("active-old", occurredAt = BASE))
    }

    @Test fun incomeTypeFilterDoesNotReturnExpenseRows() = runBlocking {
        assertIds(OperationHistoryFilter(operationType = OperationType.INCOME), listOf("income"),
            Fixture("income", type = OperationType.INCOME.name),
            Fixture("expense", type = OperationType.EXPENSE.name))
    }

    @Test fun saleTypeFilterIsWorkspaceScoped() = runBlocking {
        assertIds(OperationHistoryFilter(operationType = OperationType.SALE), listOf("sale"),
            Fixture("sale", type = OperationType.SALE.name),
            Fixture("foreign-sale", type = OperationType.SALE.name, workspace = OTHER))
    }

    @Test fun purchaseTypeFilterExcludesPayments() = runBlocking {
        assertIds(OperationHistoryFilter(operationType = OperationType.PURCHASE), listOf("purchase"),
            Fixture("purchase", type = OperationType.PURCHASE.name),
            Fixture("payment", type = OperationType.PAYMENT.name))
    }

    @Test fun paymentTypeFilterExcludesPurchases() = runBlocking {
        assertIds(OperationHistoryFilter(operationType = OperationType.PAYMENT), listOf("payment"),
            Fixture("purchase", type = OperationType.PURCHASE.name),
            Fixture("payment", type = OperationType.PAYMENT.name))
    }

    @Test fun transferTypeFilterReturnsOnlyTransferOperations() = runBlocking {
        assertIds(OperationHistoryFilter(operationType = OperationType.TRANSFER), listOf("transfer"),
            Fixture("transfer", type = OperationType.TRANSFER.name),
            Fixture("income", type = OperationType.INCOME.name))
    }

    @Test fun operationTypeAndSearchFiltersAreAppliedTogether() = runBlocking {
        assertIds(OperationHistoryFilter(operationType = OperationType.EXPENSE, search = "fuel"), listOf("expense-fuel"),
            Fixture("expense-fuel", note = "Fuel", type = OperationType.EXPENSE.name),
            Fixture("income-fuel", note = "Fuel", type = OperationType.INCOME.name),
            Fixture("expense-rent", note = "Rent", type = OperationType.EXPENSE.name))
    }

    @Test fun fromInclusiveBoundaryWorksAlongsideTypeFilter() = runBlocking {
        assertIds(OperationHistoryFilter(operationType = OperationType.INCOME, fromInclusive = BASE),
            listOf("at-start"),
            Fixture("before", type = OperationType.INCOME.name, occurredAt = BASE - 1),
            Fixture("at-start", type = OperationType.INCOME.name, occurredAt = BASE),
            Fixture("expense", occurredAt = BASE + 1))
    }

    @Test fun toExclusiveBoundaryWorksAlongsideTypeFilter() = runBlocking {
        assertIds(OperationHistoryFilter(operationType = OperationType.EXPENSE, toExclusive = BASE + 2),
            listOf("inside"),
            Fixture("inside", occurredAt = BASE + 1),
            Fixture("at-end", occurredAt = BASE + 2),
            Fixture("income", type = OperationType.INCOME.name, occurredAt = BASE))
    }

    @Test fun boundedDateRangeIncludesOnlyRowsInsideBothEdges() = runBlocking {
        assertIds(OperationHistoryFilter(fromInclusive = BASE + 1, toExclusive = BASE + 4),
            listOf("three", "two", "one"),
            Fixture("before", occurredAt = BASE),
            Fixture("one", occurredAt = BASE + 1),
            Fixture("two", occurredAt = BASE + 2),
            Fixture("three", occurredAt = BASE + 3),
            Fixture("end", occurredAt = BASE + 4))
    }

    @Test fun dateRangeWithNoMatchingRowsReturnsEmptyHistory() = runBlocking {
        assertIds(OperationHistoryFilter(fromInclusive = BASE + 10, toExclusive = BASE + 20), emptyList(),
            Fixture("early", occurredAt = BASE),
            Fixture("late", occurredAt = BASE + 30))
    }

    @Test fun dateAscendingSortReversesDefaultChronologicalDirection() = runBlocking {
        assertIds(OperationHistoryFilter(sortOrder = OperationHistorySort.DATE_ASC), listOf("old", "middle", "new"),
            Fixture("new", occurredAt = BASE + 2),
            Fixture("old", occurredAt = BASE),
            Fixture("middle", occurredAt = BASE + 1))
    }

    @Test fun dateAscendingUsesCreationTimeAsStableSecondarySort() = runBlocking {
        assertIds(OperationHistoryFilter(sortOrder = OperationHistorySort.DATE_ASC), listOf("created-new", "created-old"),
            Fixture("created-old", occurredAt = BASE, createdAt = CREATED),
            Fixture("created-new", occurredAt = BASE, createdAt = CREATED + 1))
    }

    @Test fun amountAscendingUsesStableDateOrderForEqualAmounts() = runBlocking {
        assertIds(OperationHistoryFilter(sortOrder = OperationHistorySort.AMOUNT_ASC), listOf("newer", "older"),
            Fixture("newer", amount = 50, occurredAt = BASE + 1),
            Fixture("older", amount = 50, occurredAt = BASE))
    }

    @Test fun amountDescendingUsesStableDateOrderForEqualAmounts() = runBlocking {
        assertIds(OperationHistoryFilter(sortOrder = OperationHistorySort.AMOUNT_DESC), listOf("newer", "older"),
            Fixture("newer", amount = 500, occurredAt = BASE + 1),
            Fixture("older", amount = 500, occurredAt = BASE))
    }

    @Test fun firstPageReturnsNewestRowsOnly() = runBlocking {
        assertIds(OperationHistoryFilter(limit = 2), listOf("c", "b"),
            Fixture("a", occurredAt = BASE),
            Fixture("b", occurredAt = BASE + 1),
            Fixture("c", occurredAt = BASE + 2))
    }

    @Test fun pageSizeThreeReturnsExactlyThreeRowsWhenAvailable() = runBlocking {
        assertIds(OperationHistoryFilter(limit = 3), listOf("e", "d", "c"),
            Fixture("a", occurredAt = BASE),
            Fixture("b", occurredAt = BASE + 1),
            Fixture("c", occurredAt = BASE + 2),
            Fixture("d", occurredAt = BASE + 3),
            Fixture("e", occurredAt = BASE + 4))
    }

    @Test fun offsetSkipsNewestRowsAfterDefaultSort() = runBlocking {
        assertIds(OperationHistoryFilter(limit = 2, offset = 1), listOf("c", "b"),
            Fixture("a", occurredAt = BASE),
            Fixture("b", occurredAt = BASE + 1),
            Fixture("c", occurredAt = BASE + 2),
            Fixture("d", occurredAt = BASE + 3))
    }

    @Test fun offsetBeyondResultReturnsEmptyPage() = runBlocking {
        assertIds(OperationHistoryFilter(limit = 2, offset = 50), emptyList(),
            Fixture("a"), Fixture("b"))
    }

    @Test fun secondPageContainsNoRowsFromFirstPage() = runBlocking {
        assertIds(OperationHistoryFilter(limit = 2, offset = 2), listOf("b", "a"),
            Fixture("a", occurredAt = BASE),
            Fixture("b", occurredAt = BASE + 1),
            Fixture("c", occurredAt = BASE + 2),
            Fixture("d", occurredAt = BASE + 3))
    }

    @Test fun searchIsAppliedBeforePagination() = runBlocking {
        assertIds(OperationHistoryFilter(search = "target", limit = 2), listOf("new-target", "old-target"),
            Fixture("old-target", note = "target", occurredAt = BASE),
            Fixture("unrelated", note = "other", occurredAt = BASE + 1),
            Fixture("new-target", note = "target", occurredAt = BASE + 2))
    }

    @Test fun typeFilterIsAppliedBeforePagination() = runBlocking {
        assertIds(OperationHistoryFilter(operationType = OperationType.INCOME, limit = 1), listOf("income-new"),
            Fixture("expense-new", occurredAt = BASE + 3),
            Fixture("income-old", type = OperationType.INCOME.name, occurredAt = BASE + 1),
            Fixture("income-new", type = OperationType.INCOME.name, occurredAt = BASE + 2))
    }

    @Test fun dateFilterIsAppliedBeforePagination() = runBlocking {
        assertIds(OperationHistoryFilter(fromInclusive = BASE + 2, toExclusive = BASE + 5, limit = 1), listOf("in-range-new"),
            Fixture("outside-new", occurredAt = BASE + 5),
            Fixture("in-range-new", occurredAt = BASE + 4),
            Fixture("in-range-old", occurredAt = BASE + 2))
    }

    @Test fun combinedSearchAndOffsetReturnCorrectMatchingPage() = runBlocking {
        assertIds(OperationHistoryFilter(search = "invoice", limit = 1, offset = 1), listOf("invoice-middle"),
            Fixture("invoice-old", note = "Invoice", occurredAt = BASE),
            Fixture("invoice-middle", note = "Invoice", occurredAt = BASE + 1),
            Fixture("invoice-new", note = "Invoice", occurredAt = BASE + 2),
            Fixture("other", note = "Other", occurredAt = BASE + 3))
    }

    @Test fun maximumSupportedPageSizeCanBeRequested() = runBlocking {
        val rows = (1..105).map { i -> Fixture("row-${i.toString().padStart(3, '0')}", occurredAt = BASE + i) }
        seed()
        rows.forEach { f ->
            database.operationDao().insert(OperationEntity(
                id = f.id, workspaceId = WS, operationType = f.type, amountMinor = f.amount,
                occurredAt = f.occurredAt, createdAt = f.createdAt, note = f.note, supplierName = f.supplier
            ))
        }
        assertEquals(100, repository.observeHistory(WS, OperationHistoryFilter(limit = 100)).first().size)
    }

    @Test fun typeFilterWithNoMatchesReturnsEmptyPage() = runBlocking {
        assertIds(OperationHistoryFilter(operationType = OperationType.SALE), emptyList(),
            Fixture("expense", type = OperationType.EXPENSE.name),
            Fixture("income", type = OperationType.INCOME.name))
    }

    @Test fun searchIncludesSupplierNameMatches() = runBlocking {
        assertIds(OperationHistoryFilter(search = "paracetamol"), listOf("a"),
            Fixture("a", supplier = "Paracetamol Distributor"))
    }

    @Test fun searchIncludesNoteMatches() = runBlocking {
        assertIds(OperationHistoryFilter(search = "supplier-x"), listOf("a"),
            Fixture("a", note = "supplier-x was mentioned nowhere in supplier field"))
    }

    @Test fun mixedCaseSearchMatchesMixedCaseStoredText() = runBlocking {
        assertIds(OperationHistoryFilter(search = "hIkMa"), listOf("a"),
            Fixture("a", supplier = "HIKMA Pharma"))
    }

    @Test fun duplicateMatchingRowsAreEachReturnedOnce() = runBlocking {
        assertIds(OperationHistoryFilter(search = "clinic"), listOf("a", "b"),
            Fixture("a", note = "Clinic", supplier = "Clinic supplier"),
            Fixture("b", note = "Clinic"))
    }

    @Test fun defaultOrderingUsesIdAsFinalDeterministicTieBreaker() = runBlocking {
        assertIds(OperationHistoryFilter(), listOf("a-id", "b-id", "c-id"),
            Fixture("c-id", occurredAt = BASE, createdAt = CREATED),
            Fixture("a-id", occurredAt = BASE, createdAt = CREATED),
            Fixture("b-id", occurredAt = BASE, createdAt = CREATED))
    }

    @Test fun dateAscendingUsesIdAsFinalDeterministicTieBreaker() = runBlocking {
        assertIds(OperationHistoryFilter(sortOrder = OperationHistorySort.DATE_ASC), listOf("a-id", "b-id"),
            Fixture("b-id", occurredAt = BASE, createdAt = CREATED),
            Fixture("a-id", occurredAt = BASE, createdAt = CREATED))
    }

    @Test fun amountAscendingIncludesZeroValueRowsInCorrectPosition() = runBlocking {
        assertIds(OperationHistoryFilter(sortOrder = OperationHistorySort.AMOUNT_ASC), listOf("zero", "small", "large"),
            Fixture("large", amount = 900),
            Fixture("zero", amount = 0),
            Fixture("small", amount = 10))
    }

    @Test fun amountDescendingIncludesZeroValueRowsAtEnd() = runBlocking {
        assertIds(OperationHistoryFilter(sortOrder = OperationHistorySort.AMOUNT_DESC), listOf("large", "small", "zero"),
            Fixture("zero", amount = 0),
            Fixture("small", amount = 10),
            Fixture("large", amount = 900))
    }

    @Test fun searchWithPercentCharacterIsTreatedAsLiteralText() = runBlocking {
        assertIds(OperationHistoryFilter(search = "%"), listOf("literal"),
            Fixture("literal", note = "Discount 10%"),
            Fixture("wildcard", note = "Discount ten percent"))
    }

    @Test fun searchWithUnderscoreCharacterIsTreatedAsLiteralText() = runBlocking {
        assertIds(OperationHistoryFilter(search = "_"), listOf("literal"),
            Fixture("literal", note = "batch_code"),
            Fixture("other", note = "batch code"))
    }

    @Test fun searchWithDotCharacterMatchesLiteralPunctuation() = runBlocking {
        assertIds(OperationHistoryFilter(search = "v2.1"), listOf("literal"),
            Fixture("literal", note = "Version v2.1"),
            Fixture("other", note = "Version v2x1"))
    }

    @Test fun punctuationSearchDoesNotBecomeSqlWildcardExpression() = runBlocking {
        assertIds(OperationHistoryFilter(search = "a+b"), listOf("literal"),
            Fixture("literal", note = "Code a+b"),
            Fixture("other", note = "Code aaab"))
    }

    @Test fun combinedDateAndSearchFiltersExcludeMatchingTextOutsideDateWindow() = runBlocking {
        assertIds(OperationHistoryFilter(search = "stock", fromInclusive = BASE + 10, toExclusive = BASE + 20),
            listOf("inside"),
            Fixture("before", note = "stock", occurredAt = BASE + 9),
            Fixture("inside", note = "stock", occurredAt = BASE + 10),
            Fixture("end", note = "stock", occurredAt = BASE + 20))
    }

    @Test fun combinedDateTypeAndSearchFiltersReturnOnlyIntersection() = runBlocking {
        assertIds(OperationHistoryFilter(
            operationType = OperationType.EXPENSE, search = "repair",
            fromInclusive = BASE, toExclusive = BASE + 10
        ), listOf("valid"),
            Fixture("valid", note = "repair", occurredAt = BASE + 1),
            Fixture("wrong-type", type = OperationType.INCOME.name, note = "repair", occurredAt = BASE + 2),
            Fixture("wrong-search", note = "fuel", occurredAt = BASE + 3),
            Fixture("outside", note = "repair", occurredAt = BASE + 10))
    }

    @Test fun singleRowPageReturnsOnlyNewestMatchingType() = runBlocking {
        assertIds(OperationHistoryFilter(operationType = OperationType.PURCHASE, limit = 1),
            listOf("new-purchase"),
            Fixture("old-purchase", type = OperationType.PURCHASE.name, occurredAt = BASE),
            Fixture("new-purchase", type = OperationType.PURCHASE.name, occurredAt = BASE + 1),
            Fixture("new-expense", type = OperationType.EXPENSE.name, occurredAt = BASE + 2))
    }

    @Test fun supplierAndNoteSearchRemainWorkspaceIsolatedTogether() = runBlocking {
        assertIds(OperationHistoryFilter(search = "hikma"), listOf("local"),
            Fixture("local", supplier = "Hikma"),
            Fixture("foreign", supplier = "Hikma", workspace = OTHER, occurredAt = BASE + 5))
    }

    @Test fun dateWindowAndOffsetDoNotReturnRowsOutsideTheFilteredPage() = runBlocking {
        assertIds(OperationHistoryFilter(fromInclusive = BASE + 1, toExclusive = BASE + 5, limit = 2, offset = 1),
            listOf("middle", "old"),
            Fixture("before", occurredAt = BASE),
            Fixture("old", occurredAt = BASE + 1),
            Fixture("middle", occurredAt = BASE + 2),
            Fixture("new", occurredAt = BASE + 3),
            Fixture("end", occurredAt = BASE + 5))
    }

    @Test fun searchAndTypeFilteringRetainVoidedAuditRowsInSortOrder() = runBlocking {
        assertIds(OperationHistoryFilter(operationType = OperationType.EXPENSE, search = "fuel"),
            listOf("voided-new", "active"),
            Fixture("voided-new", note = "Fuel", occurredAt = BASE + 2, voided = true),
            Fixture("active", note = "Fuel", occurredAt = BASE + 1),
            Fixture("wrong-type", type = OperationType.INCOME.name, note = "Fuel"))
    }

    @Test fun dateAscendingPaginationReturnsOldestMatchingPage() = runBlocking {
        assertIds(OperationHistoryFilter(sortOrder = OperationHistorySort.DATE_ASC, limit = 2, offset = 1),
            listOf("second", "third"),
            Fixture("third", occurredAt = BASE + 2),
            Fixture("first", occurredAt = BASE),
            Fixture("second", occurredAt = BASE + 1),
            Fixture("fourth", occurredAt = BASE + 3))
    }

    @Test fun amountSortPaginationUsesRequestedDirectionBeforeOffset() = runBlocking {
        assertIds(OperationHistoryFilter(sortOrder = OperationHistorySort.AMOUNT_DESC, limit = 2, offset = 1),
            listOf("middle", "low"),
            Fixture("low", amount = 10),
            Fixture("high", amount = 90),
            Fixture("middle", amount = 50))
    }

    private companion object {
        const val WS = "history-advanced-workspace"
        const val OTHER = "history-advanced-other"
        const val BASE = 1_800_000_000_000L
        const val CREATED = 1_800_000_100_000L
    }
}
