package com.medcabine.app.data.backup
import org.junit.Assert.assertEquals
import org.junit.Test
class RestoreJournalRecoveryPlannerTest {
 private val base=RestoreJournalRecord("123e4567-e89b-42d3-a456-426614174000",RestoreJournalPhase.PREPARED,1800000000000L,"med-cabine-restore-123e4567-e89b-42d3-a456-426614174000.db","med-cabine-rollback-123e4567-e89b-42d3-a456-426614174000.db")
 private fun a(p:RestoreJournalPhase?=RestoreJournalPhase.PREPARED,l:Boolean=false,s:Boolean=false,r:Boolean=false)=RestoreJournalRecoveryPlanner.decide(RestoreRecoverySnapshot(p?.let{base.copy(phase=it)},l,s,r)).action
 @Test fun emptyNoJournal(){assertEquals(RestoreRecoveryAction.NO_PENDING_RESTORE,a(p=null))}
 @Test fun existingLiveDatabaseWithoutRestoreArtifactsIsNormalStartup(){assertEquals(RestoreRecoveryAction.NO_PENDING_RESTORE,a(p=null,l=true))}
 @Test fun orphanFilesPreserved(){assertEquals(RestoreRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW,a(p=null,l=true,s=true))}
 @Test fun preparedOriginalIntact(){assertEquals(RestoreRecoveryAction.ABORT_PREPARED_RESTORE,a(l=true,s=true))}
 @Test fun preparedStageMissing(){assertEquals(RestoreRecoveryAction.ABORT_PREPARED_RESTORE,a(l=true))}
 @Test fun preparedOriginalAlreadyMoved(){assertEquals(RestoreRecoveryAction.RESTORE_ORIGINAL_DATABASE,a(s=true,r=true))}
 @Test fun preparedNoOriginal(){assertEquals(RestoreRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW,a(s=true))}
 @Test fun movedStageMustBeRevalidatedBeforeInstall(){assertEquals(RestoreRecoveryAction.VALIDATE_STAGED_DATABASE,a(RestoreJournalPhase.ORIGINAL_MOVED,s=true,r=true))}
 @Test fun movedLiveNeedsValidation(){assertEquals(RestoreRecoveryAction.VALIDATE_INSTALLED_DATABASE,a(RestoreJournalPhase.ORIGINAL_MOVED,l=true,r=true))}
 @Test fun movedWithoutStageRestoresOriginal(){assertEquals(RestoreRecoveryAction.RESTORE_ORIGINAL_DATABASE,a(RestoreJournalPhase.ORIGINAL_MOVED,r=true))}
 @Test fun movedWithoutRollbackPreserves(){assertEquals(RestoreRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW,a(RestoreJournalPhase.ORIGINAL_MOVED,s=true))}
 @Test fun installedNeedsValidation(){assertEquals(RestoreRecoveryAction.VALIDATE_INSTALLED_DATABASE,a(RestoreJournalPhase.RESTORE_INSTALLED,l=true,r=true))}
 @Test fun installedMissingLiveRestoresOriginal(){assertEquals(RestoreRecoveryAction.RESTORE_ORIGINAL_DATABASE,a(RestoreJournalPhase.RESTORE_INSTALLED,r=true))}
 @Test fun rollbackStartedPreservesCandidatesUntilMoveLedgersAreReconciled(){
  assertEquals(RestoreRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW,a(RestoreJournalPhase.ROLLBACK_STARTED,l=true,r=true))
 }
 @Test fun failedInstallStagedPreservesCandidatesUntilMoveLedgersAreReconciled(){
  assertEquals(RestoreRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW,a(RestoreJournalPhase.FAILED_INSTALL_STAGED,l=false,s=true,r=true))
 }
 @Test fun committedWithLiveFinalizes(){assertEquals(RestoreRecoveryAction.FINALIZE_COMMITTED_RESTORE,a(RestoreJournalPhase.COMMITTED,l=true,r=true))}
 @Test fun committedAfterRollbackCleanupFinalizes(){assertEquals(RestoreRecoveryAction.FINALIZE_COMMITTED_RESTORE,a(RestoreJournalPhase.COMMITTED,l=true))}
 @Test fun committedWithoutLivePreserves(){assertEquals(RestoreRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW,a(RestoreJournalPhase.COMMITTED,r=true))}
 @Test fun rolledBackWithLiveFinalizes(){assertEquals(RestoreRecoveryAction.FINALIZE_ROLLED_BACK_RESTORE,a(RestoreJournalPhase.ROLLED_BACK,l=true,s=true))}
 @Test fun rolledBackOriginalStillInRollbackRestores(){assertEquals(RestoreRecoveryAction.RESTORE_ORIGINAL_DATABASE,a(RestoreJournalPhase.ROLLED_BACK,r=true))}
 @Test fun inconsistentRolledBackPreserves(){assertEquals(RestoreRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW,a(RestoreJournalPhase.ROLLED_BACK,l=true,r=true))}
}
