package com.medcabine.app.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
class CrossModuleRegressionBatchTest {
    private lateinit var db: MedCabineDatabase
    private lateinit var ops: OperationRepository
    private lateinit var stock: InventoryRepository
    private lateinit var dash: DashboardRepository
    private var seq = 0

    @Before fun setup() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MedCabineDatabase::class.java)
            .setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()
        listOf(S, O, D).forEach { db.workspaceDao().insert(WorkspaceEntity(it, it, "wallet", "green", "DZD", T, T)) }
        db.productDao().insertProduct(ProductEntity(P, S, P, null, "unit", null, null, T, T))
        db.productDao().insertProduct(ProductEntity(OP, O, OP, null, "unit", null, null, T, T))
        ops = OperationRepository(db, db.operationDao(), db.productDao()) { T }
        stock = InventoryRepository(db, db.productDao(), db.stockMovementDao()) { T }
        dash = DashboardRepository(db.operationDao(), ZoneOffset.UTC)
    }
    @After fun close() { if (::db.isInitialized) db.close() }

    // 20 inventory ledger scenarios
    @Test fun inv01_positiveAdjustmentWritesCorrectBeforeAfter() = runBlocking {
        val m=stock.adjustStock(S,P,1250,"Opening","i01"); assertEquals(0L,m.quantityBeforeMilli); assertEquals(1250L,m.quantityAfterMilli)
    }
    @Test fun inv02_negativeAdjustmentConsumesStock() = runBlocking {
        stock.adjustStock(S,P,2000,"In","i02a"); val m=stock.adjustStock(S,P,-750,"Out","i02b"); assertEquals(1250L,m.quantityAfterMilli)
    }
    @Test fun inv03_rejectsNegativeResultAtomically() = runBlocking {
        stock.adjustStock(S,P,500,"In","i03a"); assertTrue(runCatching{stock.adjustStock(S,P,-501,"Out","i03b")}.isFailure); assertEquals(500L,db.stockMovementDao().getBalance(S,P))
    }
    @Test fun inv04_rejectsUnknownWorkspace() = runBlocking {
        assertTrue(runCatching{stock.adjustStock("missing",P,1,"x","i04")}.isFailure); assertEquals(0,db.readInt("SELECT COUNT(*) FROM stock_movements"))
    }
    @Test fun inv05_rejectsUnknownProduct() = runBlocking {
        assertTrue(runCatching{stock.adjustStock(S,"missing",1,"x","i05")}.isFailure); assertEquals(0,db.readInt("SELECT COUNT(*) FROM stock_movements"))
    }
    @Test fun inv06_rejectsForeignWorkspaceProduct() = runBlocking {
        assertTrue(runCatching{stock.adjustStock(S,OP,1,"x","i06")}.isFailure); assertEquals(0,db.readInt("SELECT COUNT(*) FROM stock_movements"))
    }
    @Test fun inv07_rejectsArchivedWorkspace() = runBlocking {
        db.workspaceDao().archive(S,T+1); assertTrue(runCatching{stock.adjustStock(S,P,1,"x","i07")}.isFailure)
    }
    @Test fun inv08_rejectsArchivedProduct() = runBlocking {
        db.productDao().setArchived(S,P,true,T+1); assertTrue(runCatching{stock.adjustStock(S,P,1,"x","i08")}.isFailure)
    }
    @Test fun inv09_acceptsRequestIdAtMaximumLength() = runBlocking {
        assertEquals(1L,stock.adjustStock(S,P,1,"x","r".repeat(120)).quantityAfterMilli)
    }
    @Test fun inv10_rejectsRequestIdAboveMaximumLength() = runBlocking {
        assertTrue(runCatching{stock.adjustStock(S,P,1,"x","r".repeat(121))}.isFailure); assertEquals(0,db.readInt("SELECT COUNT(*) FROM stock_movements"))
    }
    @Test fun inv11_rejectsBlankRequestId() = runBlocking {
        assertTrue(runCatching{stock.adjustStock(S,P,1,"x"," ")}.isFailure)
    }
    @Test fun inv12_exactReplayIsIdempotent() = runBlocking {
        val a=stock.adjustStock(S,P,250,"Count","i12"); val b=stock.adjustStock(S,P,250,"Count","i12"); assertEquals(a.id,b.id); assertEquals(1,db.readInt("SELECT COUNT(*) FROM stock_movements"))
    }
    @Test fun inv13_requestIdentifiersAreScopedPerWorkspace() = runBlocking {
        stock.adjustStock(S,P,250,"Count","i13")
        val other=stock.adjustStock(O,OP,250,"Count","i13")
        assertEquals(250L,db.stockMovementDao().getBalance(S,P))
        assertEquals(250L,db.stockMovementDao().getBalance(O,OP))
        assertEquals(250L,other.quantityAfterMilli)
    }
    @Test fun inv14_replayRejectsDifferentQuantity() = runBlocking {
        stock.adjustStock(S,P,250,"Count","i14"); assertTrue(runCatching{stock.adjustStock(S,P,251,"Count","i14")}.isFailure); assertEquals(250L,db.stockMovementDao().getBalance(S,P))
    }
    @Test fun inv15_replayRejectsDifferentReason() = runBlocking {
        stock.adjustStock(S,P,250,"A","i15"); assertTrue(runCatching{stock.adjustStock(S,P,250,"B","i15")}.isFailure)
    }
    @Test fun inv16_trimsAuditReason() = runBlocking {
        assertEquals("Shelf count",stock.adjustStock(S,P,1,"  Shelf count  ","i16").note)
    }
    @Test fun inv17_rejectsPositiveLongOverflow() = runBlocking {
        stock.adjustStock(S,P,Long.MAX_VALUE,"Huge","i17a"); assertTrue(runCatching{stock.adjustStock(S,P,1,"Overflow","i17b")}.isFailure); assertEquals(Long.MAX_VALUE,db.stockMovementDao().getBalance(S,P))
    }
    @Test fun inv18_rejectsMinimumLongRemovalWithoutMutation() = runBlocking {
        stock.adjustStock(S,P,1,"In","i18a"); assertTrue(runCatching{stock.adjustStock(S,P,Long.MIN_VALUE,"Out","i18b")}.isFailure); assertEquals(1L,db.stockMovementDao().getBalance(S,P))
    }
    @Test fun inv19_movementSnapshotsFormContinuousChain() = runBlocking {
        stock.adjustStock(S,P,100,"A","i19a"); stock.adjustStock(S,P,200,"B","i19b"); val m=stock.adjustStock(S,P,-50,"C","i19c"); assertEquals(300L,m.quantityBeforeMilli); assertEquals(250L,m.quantityAfterMilli)
    }
    @Test fun inv20_balanceProjectionMatchesLedger() = runBlocking {
        stock.adjustStock(S,P,1000,"In","i20a"); stock.adjustStock(S,P,-300,"Out","i20b"); assertEquals(700L,stock.observeBalances(S).first().single().quantityMilli)
    }

    // 15 dashboard totals and outstanding-balance scenarios
    @Test fun dash21_separatesFinancialCategories() = runBlocking {
        add(S,"PURCHASE",1000,N); add(S,"EXPENSE",200,N+1); add(S,"INCOME",300,N+2); add(S,"PAYMENT",400,N+3); add(S,"SALE",500,N+4)
        val m=dash.observeDashboard(S,3,NOW).first().currentMonth
        assertEquals(1000L,m.purchaseAmountMinor); assertEquals(200L,m.expenseAmountMinor); assertEquals(300L,m.incomeAmountMinor); assertEquals(400L,m.paymentAmountMinor); assertEquals(500L,m.saleAmountMinor)
    }
    @Test fun dash22_isolatesWorkspaceTotals() = runBlocking {
        add(S,"INCOME",1200,N); add(O,"INCOME",9900,N); assertEquals(1200L,dash.observeDashboard(S,3,NOW).first().currentMonth.incomeAmountMinor)
    }
    @Test fun dash23_excludesTransfersFromCategoryTotals() = runBlocking {
        add(S,"TRANSFER",7800,N); val m=dash.observeDashboard(S,3,NOW).first().currentMonth; assertEquals(0L,m.incomeAmountMinor+m.expenseAmountMinor+m.saleAmountMinor+m.purchaseAmountMinor)
    }
    @Test fun dash24_excludesVoidedSale() = runBlocking {
        add(S,"SALE",800,N,true); assertEquals(0L,dash.observeDashboard(S,3,NOW).first().currentMonth.saleAmountMinor)
    }
    @Test fun dash25_excludesVoidedIncome() = runBlocking {
        add(S,"INCOME",800,N,true); assertEquals(0L,dash.observeDashboard(S,3,NOW).first().currentMonth.incomeAmountMinor)
    }
    @Test fun dash26_includesFirstInstantOfMonth() = runBlocking {
        val start=java.time.Instant.parse("2026-12-01T00:00:00Z").toEpochMilli(); add(S,"INCOME",1234,start); assertEquals(1234L,dash.observeDashboard(S,3,NOW).first().currentMonth.incomeAmountMinor)
    }
    @Test fun dash27_includesLastMillisecondOfMonth() = runBlocking {
        val end=java.time.Instant.parse("2026-12-31T23:59:59.999Z").toEpochMilli(); add(S,"SALE",4321,end); assertEquals(4321L,dash.observeDashboard(S,3,NOW).first().currentMonth.saleAmountMinor)
    }
    @Test fun dash28_excludesNextMonthBoundary() = runBlocking {
        val next=java.time.Instant.parse("2027-01-01T00:00:00Z").toEpochMilli(); add(S,"SALE",4321,next); assertEquals(0L,dash.observeDashboard(S,3,NOW).first().currentMonth.saleAmountMinor)
    }
    @Test fun dash29_countsUnpaidPurchaseAsOutstanding() = runBlocking {
        add(S,"PURCHASE",2345,N); assertEquals(2345L,dash.observeDashboard(S,3,NOW).first().outstandingPurchaseBalanceMinor)
    }
    @Test fun dash30_fullPaymentSettlesOutstandingPurchase() = runBlocking {
        val p=add(S,"PURCHASE",2345,N); val pay=add(S,"PAYMENT",2345,N+1); db.operationDao().insertAllocation(PaymentAllocationEntity("a30",S,pay.id,p.id,2345)); assertEquals(0L,dash.observeDashboard(S,3,NOW).first().outstandingPurchaseBalanceMinor)
    }
    @Test fun dash31_voidedPaymentDoesNotReduceOutstanding() = runBlocking {
        val p=add(S,"PURCHASE",2345,N); val pay=add(S,"PAYMENT",2345,N+1,true); db.operationDao().insertAllocation(PaymentAllocationEntity("a31",S,pay.id,p.id,2345)); assertEquals(2345L,dash.observeDashboard(S,3,NOW).first().outstandingPurchaseBalanceMinor)
    }
    @Test fun dash32_multiplePartialPaymentsAccumulate() = runBlocking {
        val p=add(S,"PURCHASE",5000,N); val a=add(S,"PAYMENT",1200,N+1); val b=add(S,"PAYMENT",800,N+2); db.operationDao().insertAllocation(PaymentAllocationEntity("a32a",S,a.id,p.id,1200)); db.operationDao().insertAllocation(PaymentAllocationEntity("a32b",S,b.id,p.id,800)); assertEquals(3000L,dash.observeDashboard(S,3,NOW).first().outstandingPurchaseBalanceMinor)
    }
    @Test fun dash33_databaseRejectsCrossWorkspacePaymentAllocation() = runBlocking {
        val p=add(S,"PURCHASE",5000,N); val pay=add(O,"PAYMENT",4000,N+1)
        assertTrue(runCatching{db.operationDao().insertAllocation(PaymentAllocationEntity("a33",S,pay.id,p.id,4000))}.isFailure)
        assertEquals(5000L,dash.observeDashboard(S,3,NOW).first().outstandingPurchaseBalanceMinor)
    }
    @Test fun dash34_sumsSeveralOpenPurchases() = runBlocking {
        add(S,"PURCHASE",5000,N); add(S,"PURCHASE",7000,N+1); assertEquals(12000L,dash.observeDashboard(S,3,NOW).first().outstandingPurchaseBalanceMinor)
    }
    @Test fun dash35_voidedPurchaseIsRemovedFromOutstanding() = runBlocking {
        val p=add(S,"PURCHASE",5000,N); db.operationDao().setVoided(S,p.id,true); assertEquals(0L,dash.observeDashboard(S,3,NOW).first().outstandingPurchaseBalanceMinor)
    }

    // 15 operation-history filters, sorting and paging scenarios
    @Test fun hist36_defaultsToNewestFirst() = runBlocking {
        add(S,"INCOME",10,N); val newer=add(S,"EXPENSE",20,N+1); assertEquals(newer.id,ops.observeHistory(S,OperationHistoryFilter()).first().first().id)
    }
    @Test fun hist37_dateAscendingReturnsOldestFirst() = runBlocking {
        val old=add(S,"INCOME",10,N); add(S,"EXPENSE",20,N+1); assertEquals(old.id,ops.observeHistory(S,OperationHistoryFilter(sortOrder=OperationHistorySort.DATE_ASC)).first().first().id)
    }
    @Test fun hist38_amountAscendingReturnsSmallestFirst() = runBlocking {
        add(S,"INCOME",900,N); val small=add(S,"EXPENSE",100,N+1); assertEquals(small.id,ops.observeHistory(S,OperationHistoryFilter(sortOrder=OperationHistorySort.AMOUNT_ASC)).first().first().id)
    }
    @Test fun hist39_amountDescendingReturnsLargestFirst() = runBlocking {
        val large=add(S,"INCOME",900,N); add(S,"EXPENSE",100,N+1); assertEquals(large.id,ops.observeHistory(S,OperationHistoryFilter(sortOrder=OperationHistorySort.AMOUNT_DESC)).first().first().id)
    }
    @Test fun hist40_filtersByOperationType() = runBlocking {
        add(S,"INCOME",10,N); val expense=add(S,"EXPENSE",20,N+1); assertEquals(listOf(expense.id),ops.observeHistory(S,OperationHistoryFilter(operationType=OperationType.EXPENSE)).first().map{it.id})
    }
    @Test fun hist41_searchesNotesCaseInsensitively() = runBlocking {
        val match=add(S,"EXPENSE",20,N,note="Electricity bill"); add(S,"EXPENSE",30,N+1,note="Water"); assertEquals(listOf(match.id),ops.observeHistory(S,OperationHistoryFilter(search="ELECTRIC")).first().map{it.id})
    }
    @Test fun hist42_trimsSearchQuery() = runBlocking {
        val match=add(S,"INCOME",20,N,note="Consultation"); assertEquals(listOf(match.id),ops.observeHistory(S,OperationHistoryFilter(search="  sult  ")).first().map{it.id})
    }
    @Test fun hist43_fromBoundaryIsInclusive() = runBlocking {
        val match=add(S,"INCOME",20,N); add(S,"INCOME",30,N-1); assertEquals(listOf(match.id),ops.observeHistory(S,OperationHistoryFilter(fromInclusive=N)).first().map{it.id})
    }
    @Test fun hist44_toBoundaryIsExclusive() = runBlocking {
        val match=add(S,"INCOME",20,N); add(S,"INCOME",30,N+1); assertEquals(listOf(match.id),ops.observeHistory(S,OperationHistoryFilter(toExclusive=N+1)).first().map{it.id})
    }
    @Test fun hist45_equalDateBoundsReturnEmptyRange() = runBlocking {
        add(S,"INCOME",20,N); assertTrue(ops.observeHistory(S,OperationHistoryFilter(fromInclusive=N,toExclusive=N)).first().isEmpty())
    }
    @Test fun hist46_limitRestrictsPageSize() = runBlocking {
        repeat(4){add(S,"INCOME",10L+it,N+it)}; assertEquals(2,ops.observeHistory(S,OperationHistoryFilter(limit=2)).first().size)
    }
    @Test fun hist47_offsetSkipsFirstSortedRow() = runBlocking {
        repeat(3){add(S,"INCOME",10L+it,N+it)}
        val complete=ops.observeHistory(S,OperationHistoryFilter(limit=10)).first()
        val page=ops.observeHistory(S,OperationHistoryFilter(offset=1,limit=2)).first()
        assertEquals(2,page.size); assertEquals(complete[1].id,page.first().id)
    }
    @Test fun hist48_scopesRowsToRequestedWorkspace() = runBlocking {
        val local=add(S,"INCOME",20,N); add(O,"INCOME",30,N+1); assertEquals(listOf(local.id),ops.observeHistory(S,OperationHistoryFilter()).first().map{it.id})
    }
    @Test fun hist49_rejectsNegativeOffset() {
        assertTrue(runCatching{ops.observeHistory(S,OperationHistoryFilter(offset=-1))}.isFailure)
    }
    @Test fun hist50_rejectsReversedDateRange() {
        assertTrue(runCatching{ops.observeHistory(S,OperationHistoryFilter(fromInclusive=N+10,toExclusive=N))}.isFailure)
    }

    // 10 inventory read-contract boundary scenarios
    @Test fun inv21_balanceObservationRejectsBlankWorkspace() {
        assertTrue(runCatching { stock.observeBalances(" ") }.isFailure)
    }
    @Test fun inv22_balanceObservationRejectsQueryAboveMaximumLength() {
        assertTrue(runCatching { stock.observeBalances(S, "q".repeat(101)) }.isFailure)
    }
    @Test fun inv23_balanceObservationAcceptsMaximumQueryLength() = runBlocking {
        assertTrue(stock.observeBalances(S, "q".repeat(100)).first().isEmpty())
    }
    @Test fun inv24_balanceObservationTrimsSearchQuery() = runBlocking {
        val rows = stock.observeBalances(S, "  batch-product  ").first()
        assertEquals(listOf(P), rows.map { it.productId })
    }
    @Test fun inv25_movementObservationRejectsBlankWorkspace() {
        assertTrue(runCatching { stock.observeMovements(" ", P) }.isFailure)
    }
    @Test fun inv26_movementObservationRejectsBlankProduct() {
        assertTrue(runCatching { stock.observeMovements(S, " ") }.isFailure)
    }
    @Test fun inv27_movementObservationRejectsZeroLimit() {
        assertTrue(runCatching { stock.observeMovements(S, P, 0) }.isFailure)
    }
    @Test fun inv28_movementObservationRejectsLimitAboveMaximum() {
        assertTrue(runCatching { stock.observeMovements(S, P, 101) }.isFailure)
    }
    @Test fun inv29_movementObservationAcceptsMinimumLimit() = runBlocking {
        stock.adjustStock(S, P, 10, "Minimum page", "inv29")
        assertEquals(1, stock.observeMovements(S, P, 1).first().size)
    }
    @Test fun inv30_movementObservationAcceptsMaximumLimit() = runBlocking {
        stock.adjustStock(S, P, 10, "Maximum page", "inv30")
        assertEquals(1, stock.observeMovements(S, P, 100).first().size)
    }

    private suspend fun add(workspace:String,type:String,amount:Long,at:Long,voided:Boolean=false,note:String?=null):OperationEntity {
        val row=OperationEntity("op-"+(++seq),workspace,type,amount,at,T,note,isVoided=voided)
        db.operationDao().insert(row); return row
    }
    private companion object {
        const val S="batch-source"; const val O="batch-other"; const val D="batch-destination"
        const val P="batch-product"; const val OP="batch-other-product"
        const val T=1_800_000_100_000L
        const val NOW=1_798_000_000_000L
        const val N=1_797_000_000_000L
    }
}
