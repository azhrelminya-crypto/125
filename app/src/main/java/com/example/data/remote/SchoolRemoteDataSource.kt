package com.example.data.remote

import com.example.domain.model.School
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

class SchoolRemoteDataSource(
    private val firestore: FirebaseFirestore
) {
    suspend fun fetchSchools(): Result<List<School>> {
        return try {
            val snapshot = firestore.collection("schools")
                .get(Source.SERVER)
                .await()

            val list = snapshot.documents.mapNotNull { doc ->
                val id = doc.getString("schoolId") ?: doc.id
                val name = doc.getString("name") ?: return@mapNotNull null
                val type = doc.getString("type") ?: "SCHOOL"
                val administrationId = doc.getString("administrationId") ?: return@mapNotNull null
                val address = doc.getString("address") ?: ""
                val latitude = doc.getDouble("latitude") ?: 0.0
                val longitude = doc.getDouble("longitude") ?: 0.0
                val isActive = doc.getBoolean("isActive") ?: true

                School(
                    schoolId = id,
                    name = name,
                    type = type,
                    administrationId = administrationId,
                    address = address,
                    latitude = latitude,
                    longitude = longitude,
                    isActive = isActive
                )
            }
            Result.success(list)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, "schools")
            Result.failure(e)
        }
    }

    suspend fun saveSchool(school: School, isNew: Boolean): Result<Unit> {
        return try {
            val docRef = firestore.collection("schools").document(school.schoolId)
            val data = mutableMapOf<String, Any>(
                "schoolId" to school.schoolId,
                "name" to school.name.trim(),
                "type" to school.type,
                "administrationId" to school.administrationId.trim(),
                "address" to school.address.trim(),
                "latitude" to school.latitude,
                "longitude" to school.longitude,
                "isActive" to school.isActive,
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
            handleFirestoreError(e, OperationType.WRITE, "schools/${school.schoolId}")
            Result.failure(e)
        }
    }
}
