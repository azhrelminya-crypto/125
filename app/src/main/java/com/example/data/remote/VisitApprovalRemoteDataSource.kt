package com.example.data.remote

import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

class VisitApprovalRemoteDataSource(
    private val firestore: FirebaseFirestore
) {
    suspend fun submitVisitDecisionAtomic(
        visitId: String,
        assignmentId: String,
        planId: String,
        schoolId: String,
        supervisorId: String,
        administrationId: String,
        decision: String,
        notes: String?,
        approvedByEmployeeId: String,
        approvedByUid: String,
        approvedByRole: String,
        currentAssignmentVersion: Int
    ): Result<Unit> {
        return try {
            val batch = firestore.batch()

            val approvalRef = firestore.collection("visit_approvals").document(visitId)
            val assignmentRef = firestore.collection("plan_assignments").document(assignmentId)

            val approvalData = mutableMapOf<String, Any>(
                "visitId" to visitId,
                "assignmentId" to assignmentId,
                "planId" to planId,
                "schoolId" to schoolId,
                "supervisorId" to supervisorId,
                "administrationId" to administrationId,
                "decision" to decision,
                "approvedBy" to approvedByEmployeeId,
                "approvedByUid" to approvedByUid,
                "approvedByRole" to approvedByRole,
                "createdAt" to FieldValue.serverTimestamp()
            )
            if (!notes.isNullOrBlank()) {
                approvalData["notes"] = notes
            }

            batch.set(approvalRef, approvalData)

            if (decision == "APPROVED") {
                batch.update(
                    assignmentRef,
                    mapOf(
                        "status" to "COMPLETED",
                        "completedVisitId" to visitId,
                        "version" to currentAssignmentVersion + 1,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }

            // لا تعلن النجاح إلا بعد اكتمال commit بنجاح تام
            batch.commit().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            // إعادة رمي CancellationException دون ابتلاعها لضمان سلامة دورة حياة الكوروتين
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, "visit_approvals/$visitId")
            Result.failure(e)
        }
    }
}
