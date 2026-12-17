package com.example.data.remote

import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await

open class VisitRemoteDataSource internal constructor(
    private val firestore: FirebaseFirestore,
    private val tokenTimeProvider: suspend () -> Long? = { null },
    private val connectivityChecker: NetworkConnectivityChecker = NetworkConnectivityChecker.AlwaysAvailable
) {
    open suspend fun createVisitInTransaction(visitId: String, payload: Map<String, Any>) {
        val docRef = firestore.collection("visits").document(visitId)
        firestore.runTransaction { tx ->
            tx.set(docRef, payload)
            null
        }.await()
    }

    open suspend fun reconcileVisitFromServer(administrationId: String, employeeId: String, visitId: String): Boolean {
        val snapshot = firestore.collection("visits")
            .whereEqualTo("administrationId", administrationId)
            .whereEqualTo("employeeId", employeeId)
            .whereEqualTo("visitId", visitId)
            .limit(1)
            .get(Source.SERVER)
            .await()
        return !snapshot.isEmpty
    }

    open suspend fun fetchVisitPreconditionsFromServer(schoolId: String, planId: String, assignmentId: String): VisitPreconditionsResult {
        val schoolSnap = firestore.collection("schools").document(schoolId).get(Source.SERVER).await()
        val planSnap = firestore.collection("monthly_plans").document(planId).get(Source.SERVER).await()
        val assignmentSnap = firestore.collection("plan_assignments").document(assignmentId).get(Source.SERVER).await()

        return VisitPreconditionsResult(
            schoolExists = schoolSnap.exists(),
            schoolAdministrationId = schoolSnap.getString("administrationId"),
            schoolIsActive = schoolSnap.getBoolean("isActive") ?: false,
            planExists = planSnap.exists(),
            planAdministrationId = planSnap.getString("administrationId"),
            planSupervisorId = planSnap.getString("supervisorId"),
            assignmentExists = assignmentSnap.exists(),
            assignmentAdministrationId = assignmentSnap.getString("administrationId"),
            assignmentSupervisorId = assignmentSnap.getString("supervisorId"),
            assignmentPlanId = assignmentSnap.getString("planId"),
            assignmentSchoolId = assignmentSnap.getString("schoolId"),
            assignmentStatus = assignmentSnap.getString("status")
        )
    }

    open suspend fun fetchTrustedServerTimeMillis(): Long? {
        return tokenTimeProvider.invoke()
    }
}

data class VisitPreconditionsResult(
    val schoolExists: Boolean,
    val schoolAdministrationId: String?,
    val schoolIsActive: Boolean,
    val planExists: Boolean,
    val planAdministrationId: String?,
    val planSupervisorId: String?,
    val assignmentExists: Boolean,
    val assignmentAdministrationId: String?,
    val assignmentSupervisorId: String?,
    val assignmentPlanId: String?,
    val assignmentSchoolId: String?,
    val assignmentStatus: String?
)
