package com.example.data.remote

import android.util.Log
import com.example.domain.model.Administration
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

class AdministrationRemoteDataSource(
    private val firestore: FirebaseFirestore,
    private val connectivityChecker: NetworkConnectivityChecker = NetworkConnectivityChecker.AlwaysAvailable
) {
    suspend fun fetchAdministrations(administrationIdFilter: String? = null): Result<List<Administration>> {
        val cleanFilter = administrationIdFilter?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }
        val query: Query = if (cleanFilter != null) {
            firestore.collection("administrations").whereEqualTo("administrationId", cleanFilter)
        } else {
            firestore.collection("administrations")
        }

        if (!connectivityChecker.isNetworkAvailable()) {
            val cached = runCatching { query.get(Source.CACHE).await() }.getOrNull()
            if (cached != null && !cached.isEmpty) {
                Log.w("AdministrationRemoteDS", "Offline; returning administrations from Firestore CACHE")
                return Result.success(mapSnapshots(cached.documents))
            }
            return Result.failure(FirebaseNetworkException("Offline: network unavailable"))
        }

        return try {
            val snapshot = try {
                retryOnceOnTransientUnavailable {
                    query.get(Source.SERVER).await()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e.hasNetworkFailureInCauseChain()) {
                    val cached = runCatching { query.get(Source.CACHE).await() }.getOrNull()
                    if (cached != null && !cached.isEmpty) {
                        Log.w("AdministrationRemoteDS", "Recovered administrations from CACHE after network failure")
                        return Result.success(mapSnapshots(cached.documents))
                    }
                }
                throw e
            }

            Result.success(mapSnapshots(snapshot.documents))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, "administrations")
            Result.failure(e)
        }
    }

    private fun mapSnapshots(documents: List<com.google.firebase.firestore.DocumentSnapshot>): List<Administration> {
        return documents.mapNotNull { doc ->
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
