package com.example.data.repository

import android.util.Log
import com.example.data.local.AppDatabase
import com.example.data.local.SyncQueueEntityType
import com.example.data.local.SyncQueueStatus
import com.example.data.local.VisitEntity
import com.example.data.remote.VisitFirestoreMapper
import com.example.data.remote.VisitMappingResult
import com.example.data.remote.VisitRemoteDataSource
import com.example.data.remote.VisitWriteAuthorizationResult
import com.example.domain.model.AuthOutcome
import com.example.domain.model.AuthVerificationState
import com.example.domain.model.UserRole
import com.example.domain.model.VisitSyncStatus
import com.example.domain.repository.AuthRemoteGateway
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.security.VisitValidationError
import com.example.security.VisitValidator
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class VisitSyncEngine(
    private val supervisionDao: com.example.data.local.SupervisionDao,
    private val visitRemoteDataSource: VisitRemoteDataSource,
    private val authRemoteGateway: AuthRemoteGateway,
    private val authSessionProvider: AuthSessionProvider,
    private val userRepository: com.example.domain.repository.UserRepository
) {
    private val syncMutex = Mutex()
    private val TAG = "VisitSyncEngine"

    suspend fun syncPendingVisits(): VisitSyncEngineResult = syncMutex.withLock {
        val initialSessionSnapshot = authSessionProvider.getCurrentSession()
        if (initialSessionSnapshot == null) {
            return VisitSyncEngineResult.Unauthenticated
        }
        val expectedUid = initialSessionSnapshot.uid
        val expectedEpoch = initialSessionSnapshot.sessionEpoch

        val unsyncedVisits = supervisionDao.getUnsyncedVisits()
        if (unsyncedVisits.isEmpty()) {
            return VisitSyncEngineResult.Success(0)
        }

        var syncedCount = 0
        for (visitEntity in unsyncedVisits) {
            // Re-verify session before each visit item
            if (!verifySessionOwnership(expectedUid, expectedEpoch)) {
                Log.w(TAG, "Sync aborted: session changed or signed out for visitId=${visitEntity.visitId}")
                break
            }

            val result = processSingleVisitSync(visitEntity, expectedUid, expectedEpoch)
            if (result is VisitSyncItemResult.Synced) {
                syncedCount++
            } else if (result is VisitSyncItemResult.AbortSync) {
                break
            }
        }

        return VisitSyncEngineResult.Success(syncedCount)
    }

    private suspend fun verifySessionOwnership(expectedUid: String, expectedEpoch: Long): Boolean {
        val current = authSessionProvider.getCurrentSession() ?: return false
        if (current.uid != expectedUid || current.sessionEpoch != expectedEpoch) {
            return false
        }
        return authRemoteGateway.isSessionOwnedOrEndedWithoutReplacement(expectedUid, expectedEpoch)
    }

    private sealed interface VisitSyncItemResult {
        object Synced : VisitSyncItemResult
        object FailedRetriable : VisitSyncItemResult
        object AbortSync : VisitSyncItemResult
    }

    private suspend fun processSingleVisitSync(
        visit: VisitEntity,
        expectedUid: String,
        expectedEpoch: Long
    ): VisitSyncItemResult {
        if (!verifySessionOwnership(expectedUid, expectedEpoch)) {
            return VisitSyncItemResult.AbortSync
        }

        // 1. Fetch live server trusted time & server verification
        val trustedTimeMillis = try {
            visitRemoteDataSource.fetchTrustedServerTimeMillis()
        } catch (_: Exception) {
            null
        }

        if (!verifySessionOwnership(expectedUid, expectedEpoch)) return VisitSyncItemResult.AbortSync

        val remoteUser = try {
            authRemoteGateway.verifyCurrentSession()
        } catch (_: Exception) {
            null
        }

        if (!verifySessionOwnership(expectedUid, expectedEpoch)) return VisitSyncItemResult.AbortSync

        val domainVisit = visit.toDomainModel()
        val authOutcome = remoteUser ?: AuthOutcome.Failure(
            com.example.domain.model.AuthFailureReason.NETWORK_UNAVAILABLE,
            "تعذر الاتصال بالخادم للتحقق"
        )

        val assignmentStatus = try {
            val preconditions = visitRemoteDataSource.fetchVisitPreconditionsFromServer(
                schoolId = visit.schoolId,
                planId = visit.planId,
                assignmentId = visit.assignmentId ?: ""
            )
            preconditions.assignmentStatus
        } catch (_: Exception) {
            null
        }

        if (!verifySessionOwnership(expectedUid, expectedEpoch)) return VisitSyncItemResult.AbortSync

        val mappingResult = VisitFirestoreMapper.toFirestorePayload(
            visit = domainVisit,
            authOutcome = authOutcome,
            authSessionProvider = authSessionProvider,
            assignmentStatus = assignmentStatus,
            trustedServerTimeMillis = trustedTimeMillis ?: System.currentTimeMillis()
        )

        if (mappingResult !is VisitMappingResult.Success) {
            val errMessage = (mappingResult as? VisitMappingResult.Rejected)?.message ?: "فشل تجهيز حمولة الزيارة"
            val errors = (mappingResult as? VisitMappingResult.Rejected)?.errors.orEmpty()
            val nextStatus = if (errors.contains(VisitValidationError.CLOCK_SKEW_CREATED_AT) ||
                errors.contains(VisitValidationError.UNVERIFIED_SERVER_TIME) ||
                errors.contains(VisitValidationError.SERVER_REVERIFICATION_REQUIRED)
            ) {
                VisitSyncStatus.RETRY_PENDING
            } else {
                VisitSyncStatus.FAILED
            }
            supervisionDao.recordVisitSyncAttemptFailureAtomically(
                visitId = visit.visitId,
                nextVisitSyncStatus = nextStatus,
                errorMessage = errMessage,
                attemptAtMillis = System.currentTimeMillis(),
                fallbackQueueItem = buildFallbackQueue(visit)
            )
            return VisitSyncItemResult.FailedRetriable
        }

        val authzResult = VisitFirestoreMapper.authorizePayloadForWrite(
            prepared = mappingResult,
            authOutcome = authOutcome,
            authSessionProvider = authSessionProvider
        )

        if (authzResult !is VisitWriteAuthorizationResult.Authorized) {
            val errMessage = (authzResult as? VisitWriteAuthorizationResult.Rejected)?.message ?: "رفض تفويض رفع الزيارة"
            val errors = (authzResult as? VisitWriteAuthorizationResult.Rejected)?.errors.orEmpty()
            val nextStatus = if (errors.contains(VisitValidationError.SERVER_REVERIFICATION_REQUIRED) ||
                errors.contains(VisitValidationError.STALE_AUTH_VERIFICATION)
            ) {
                VisitSyncStatus.RETRY_PENDING
            } else {
                VisitSyncStatus.FAILED
            }
            supervisionDao.recordVisitSyncAttemptFailureAtomically(
                visitId = visit.visitId,
                nextVisitSyncStatus = nextStatus,
                errorMessage = errMessage,
                attemptAtMillis = System.currentTimeMillis(),
                fallbackQueueItem = buildFallbackQueue(visit)
            )
            return VisitSyncItemResult.FailedRetriable
        }

        if (!verifySessionOwnership(expectedUid, expectedEpoch)) return VisitSyncItemResult.AbortSync

        // 2. Execute upload / reconciliation
        try {
            visitRemoteDataSource.createVisitInTransaction(visit.visitId, authzResult.payload)
            if (!verifySessionOwnership(expectedUid, expectedEpoch)) return VisitSyncItemResult.AbortSync

            val queueItem = supervisionDao.getSyncQueueItemByEntity(SyncQueueEntityType.VISIT, visit.visitId)
            supervisionDao.markVisitSyncedAtomically(visit.visitId, queueItem?.queueId ?: "sync_visit_${visit.visitId}")
            return VisitSyncItemResult.Synced
        } catch (e: Exception) {
            if (!verifySessionOwnership(expectedUid, expectedEpoch)) return VisitSyncItemResult.AbortSync

            // Check if already uploaded via reconciliation Source.SERVER
            val reconciled = try {
                visitRemoteDataSource.reconcileVisitFromServer(visit.administrationId, visit.employeeId, visit.visitId)
            } catch (_: Exception) {
                false
            }

            if (reconciled) {
                val queueItem = supervisionDao.getSyncQueueItemByEntity(SyncQueueEntityType.VISIT, visit.visitId)
                supervisionDao.markVisitSyncedAtomically(visit.visitId, queueItem?.queueId ?: "sync_visit_${visit.visitId}")
                return VisitSyncItemResult.Synced
            }

            // Determine if error is PERMISSION_DENIED or network error
            val isPermissionDenied = e is FirebaseFirestoreException && e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
            val isNetworkErr = e is FirebaseNetworkException || (e is FirebaseFirestoreException && e.code == FirebaseFirestoreException.Code.UNAVAILABLE)

            val nextStatus = if (isNetworkErr || isPermissionDenied) VisitSyncStatus.RETRY_PENDING else VisitSyncStatus.FAILED
            val errDesc = if (isPermissionDenied) {
                "تعذر استكمال رفع الزيارة سحابيًا (PERMISSION_DENIED)؛ تم حفظ الحالة كمعلقة لإعادة المحاولة دون حذف الزيارة أو افتراض سبب غير مثبت."
            } else {
                e.message ?: "خطأ في رفع الزيارة"
            }

            supervisionDao.recordVisitSyncAttemptFailureAtomically(
                visitId = visit.visitId,
                nextVisitSyncStatus = nextStatus,
                errorMessage = errDesc,
                attemptAtMillis = System.currentTimeMillis(),
                fallbackQueueItem = buildFallbackQueue(visit)
            )
            return VisitSyncItemResult.FailedRetriable
        }
    }

    private fun buildFallbackQueue(visit: VisitEntity): com.example.data.local.SyncQueueEntity {
        val payloadJson = org.json.JSONObject().apply {
            put("visitId", visit.visitId)
            put("uid", visit.uid ?: "")
            put("employeeId", visit.employeeId)
            put("administrationId", visit.administrationId)
            put("schoolId", visit.schoolId)
            put("planId", visit.planId)
            put("assignmentId", visit.assignmentId ?: "")
            put("visitDate", visit.visitDate)
            put("createdAt", visit.createdAt ?: visit.visitDate)
        }.toString()
        return com.example.data.local.SyncQueueEntity(
            queueId = "sync_visit_${visit.visitId}",
            operationType = com.example.data.local.SyncQueueOperationType.CREATE_VISIT,
            entityType = SyncQueueEntityType.VISIT,
            entityId = visit.visitId,
            payloadJson = payloadJson,
            status = SyncQueueStatus.PENDING,
            retryCount = 0,
            createdAt = visit.createdAt ?: System.currentTimeMillis()
        )
    }

    private fun VisitEntity.toDomainModel(): com.example.domain.model.Visit = com.example.domain.model.Visit(
        visitId = visitId,
        uid = uid,
        employeeId = employeeId,
        supervisorName = supervisorName,
        administrationId = administrationId,
        schoolId = schoolId,
        schoolName = schoolName,
        planId = planId,
        assignmentId = assignmentId,
        visitDate = visitDate,
        latitude = latitude,
        longitude = longitude,
        gpsAccuracyMeters = gpsAccuracyMeters,
        googleMapsUrl = googleMapsUrl,
        notes = notes,
        status = status,
        isExempted = isExempted,
        createdAt = createdAt,
        syncStatus = syncStatus
    )
}

sealed interface VisitSyncEngineResult {
    data class Success(val syncedCount: Int) : VisitSyncEngineResult
    object Unauthenticated : VisitSyncEngineResult
}
