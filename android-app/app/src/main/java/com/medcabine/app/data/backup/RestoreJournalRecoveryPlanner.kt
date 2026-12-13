package com.medcabine.app.data.backup

/** Pure restart-recovery decision model. It never touches files or Room. */
object RestoreJournalRecoveryPlanner {
    fun decide(s: RestoreRecoverySnapshot): RestoreRecoveryDecision {
        val live=s.liveDatabaseExists; val staged=s.stagedDatabaseExists; val rollback=s.rollbackDatabaseExists
        val j=s.journal
        if(j==null) return if(!staged&&!rollback) d(RestoreRecoveryAction.NO_PENDING_RESTORE,"No restore journal or orphaned restore candidates exist; the live database is the normal application database.")
        else p("Restore candidate files exist without a committed journal; ownership is unknown.")
        return when(j.phase) {
            RestoreJournalPhase.PREPARED -> when {
                live&&!rollback -> d(RestoreRecoveryAction.ABORT_PREPARED_RESTORE,"Original remains live; swap did not durably begin.")
                !live&&rollback -> d(RestoreRecoveryAction.RESTORE_ORIGINAL_DATABASE,"Original moved before journal phase advanced.")
                else -> p("PREPARED does not match a unique safe layout.")
            }
            RestoreJournalPhase.ORIGINAL_MOVED -> when {
                !live&&rollback&&staged -> d(RestoreRecoveryAction.VALIDATE_STAGED_DATABASE,"Original retained; staged candidate must be reopened and validated before installation.")
                live&&rollback&&!staged -> d(RestoreRecoveryAction.VALIDATE_INSTALLED_DATABASE,"Live candidate beside rollback copy requires validation.")
                !live&&rollback&&!staged -> d(RestoreRecoveryAction.RESTORE_ORIGINAL_DATABASE,"Staged candidate missing; restore original.")
                else -> p("ORIGINAL_MOVED does not match a unique safe layout.")
            }
            RestoreJournalPhase.ROLLBACK_STARTED,
            RestoreJournalPhase.FAILED_INSTALL_STAGED -> p("Rollback phase requires reconciliation of all four durable move ledgers; preserve every candidate until ledger-aware recovery is available.")
            RestoreJournalPhase.RESTORE_INSTALLED -> when {
                live&&rollback&&!staged -> d(RestoreRecoveryAction.VALIDATE_INSTALLED_DATABASE,"Installed candidate must be reopened and validated.")
                !live&&rollback&&!staged -> d(RestoreRecoveryAction.RESTORE_ORIGINAL_DATABASE,"Installed candidate missing; restore original.")
                else -> p("RESTORE_INSTALLED does not match a unique safe layout.")
            }
            RestoreJournalPhase.COMMITTED -> if(live&&!staged)
                d(RestoreRecoveryAction.FINALIZE_COMMITTED_RESTORE,"Live committed DB exists; cleanup requires prior validation.")
            else p("COMMITTED lacks a live candidate or has unexpected staging.")
            RestoreJournalPhase.ROLLED_BACK -> when {
                live&&!rollback -> d(RestoreRecoveryAction.FINALIZE_ROLLED_BACK_RESTORE,"Original is live; residual staging cleanup may proceed.")
                !live&&rollback -> d(RestoreRecoveryAction.RESTORE_ORIGINAL_DATABASE,"Original remains in rollback storage.")
                else -> p("ROLLED_BACK does not match a unique safe layout.")
            }
        }
    }
    private fun d(a:RestoreRecoveryAction,r:String)=RestoreRecoveryDecision(a,r)
    private fun p(r:String)=d(RestoreRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW,r)
}
data class RestoreRecoverySnapshot(val journal:RestoreJournalRecord?,val liveDatabaseExists:Boolean,val stagedDatabaseExists:Boolean,val rollbackDatabaseExists:Boolean)
data class RestoreRecoveryDecision(val action:RestoreRecoveryAction,val reason:String)
enum class RestoreRecoveryAction { NO_PENDING_RESTORE,ABORT_PREPARED_RESTORE,VALIDATE_STAGED_DATABASE,VALIDATE_INSTALLED_DATABASE,RESTORE_ORIGINAL_DATABASE,FINALIZE_COMMITTED_RESTORE,FINALIZE_ROLLED_BACK_RESTORE,PRESERVE_FILES_AND_REQUIRE_REVIEW }
