package com.example.data.remote

import com.example.domain.model.Administration
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import java.util.Date

class AdministrationRemoteDataSource(
    private val firestore: FirebaseFirestore
) {
    suspend fun fetchAdministrations(administrationIdFilter: String? = null): Result<List<Administration>> {
        return try {
            val cleanFilter = administrationIdFilter?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }
            val query = if (cleanFilter != null) {
                firestore.collection("administrations").whereEqualTo("administrationId", cleanFilter)
            } else {
                firestore.collection("administrations")
            }
            val snapshot = query
                .get(Source.SERVER)
                .await()

            val list = snapshot.documents.mapNotNull { doc ->
                val id = doc.getString("administrationId") ?: doc.id
                val name = doc.getString("name") ?: return@mapNotNull null
                val managerName = doc.getString("managerName") ?: ""
                val contactInfo = doc.getString("contactInfo") ?: ""
                val isActive = doc.getBoolean("isActive") ?: true
                Administration(
                    administrationId = id,
                    name = name,
                    managerName = managerName,
                    contactInfo = contactInfo,
                    isActive = isActive
                )
            }
            Result.success(list)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, "administrations")
            Result.failure(e)
        }
    }

    suspend fun saveAdministration(admin: Administration, isNew: Boolean): Result<Unit> {
        return try {
            val docRef = firestore.collection("administrations").document(admin.administrationId)
            val data = mutableMapOf<String, Any>(
                "administrationId" to admin.administrationId,
                "name" to admin.name.trim(),
                "managerName" to admin.managerName.trim(),
                "contactInfo" to admin.contactInfo.trim(),
                "isActive" to admin.isActive,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (isNew) {
                data["createdAt"] = FieldValue.serverTimestamp()
                docRef.set(data).await()
            } else {
                docRef.update(data).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, "administrations/${admin.administrationId}")
            Result.failure(e)
        }
    }
}
