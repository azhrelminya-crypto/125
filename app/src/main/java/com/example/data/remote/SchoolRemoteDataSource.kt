package com.example.data.remote

import android.util.Log
import com.example.domain.model.School
import com.example.domain.model.UserRole
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.security.EmployeeIdAuthMapper
import com.example.security.RemoteUserSnapshotData
import com.example.security.SchoolValidationResult
import com.example.security.SchoolValidator
import com.example.security.UserProfileValidationResult
import com.example.security.UserProfileValidator
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

class SchoolRemotePermissionException(
    message: String,
    val firebaseCode: String? = null
) : SecurityException(message)

class SchoolRemoteValidationException(message: String) : IllegalArgumentException(message)

class SchoolRemoteDuplicateException(message: String) : IllegalArgumentException(message)

class SchoolRemoteNetworkException(
    message: String,
    cause: Throwable? = null,
    val firebaseCode: String? = null
) : Exception(message, cause)

class SchoolRemoteServerException(
    message: String,
    cause: Throwable? = null,
    val firebaseCode: String? = null
) : Exception(message, cause)

internal data class RemoteSchoolServerMetadata(
    val exists: Boolean,
    val schoolId: String?,
    val administrationId: String?,
    val hasCreatedAt: Boolean
)

internal interface SchoolFirestoreGateway {
    suspend fun getCallerProfileDocument(employeeId: String): RemoteUserSnapshotData
    suspend fun listSchools(administrationIdFilter: String?): List<School>
    suspend fun listCachedSchools(administrationIdFilter: String?): List<School> = emptyList()
    suspend fun administrationExists(administrationId: String): Boolean
    suspend fun schoolExistsByQuery(schoolId: String, administrationIdFilter: String?): Boolean
    suspend fun getSchoolMetadata(schoolId: String): RemoteSchoolServerMetadata
    suspend fun createSchool(school: School)
    suspend fun updateSchool(school: School)
}

private class FirebaseSchoolFirestoreGateway(
    private val firestore: FirebaseFirestore
) : SchoolFirestoreGateway {

    override suspend fun getCallerProfileDocument(employeeId: String): RemoteUserSnapshotData {
        val snapshot = firestore.collection("users")
            .document(employeeId)
            .get(Source.SERVER)
            .await()
        return mapSnapshotToRemoteUser(snapshot)
    }

    override suspend fun listSchools(administrationIdFilter: String?): List<School> {
        var query: Query = firestore.collection("schools")
        val cleanFilter = administrationIdFilter?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }
        if (cleanFilter != null) {
            query = query.whereEqualTo("administrationId", cleanFilter)
        }
        val snapshot = try {
            retryOnceOnTransientUnavailable {
                query.get(Source.SERVER).await()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e.hasNetworkFailureInCauseChain()) {
                val cachedSnapshot = runCatching { query.get(Source.CACHE).await() }.getOrNull()
                if (cachedSnapshot != null && !cachedSnapshot.isEmpty) {
                    val cachedMapped = cachedSnapshot.documents.mapNotNull(::mapDocumentToSchool)
                    if (cachedMapped.isNotEmpty()) {
                        Log.w(
                            TAG,
                            "Recovered ${cachedMapped.size} schools from Firestore CACHE after server network failure: administrationId=${cleanFilter ?: "ALL"}"
                        )
                        return cachedMapped
                    }
                }
            }
            throw e
        }
        val mapped = mutableListOf<School>()
        var skippedCount = 0
        for (doc in snapshot.documents) {
            val school = mapDocumentToSchool(doc)
            if (school != null) {
                mapped.add(school)
            } else {
                skippedCount++
            }
        }
        Log.i(
            TAG,
            "Firestore schools query completed: administrationId=${cleanFilter ?: "ALL"}, rawDocs=${snapshot.size()}, mappedSchools=${mapped.size}, skippedMalformed=$skippedCount"
        )
        return mapped
    }

    override suspend fun listCachedSchools(administrationIdFilter: String?): List<School> {
        var query: Query = firestore.collection("schools")
        val cleanFilter = administrationIdFilter?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }
        if (cleanFilter != null) {
            query = query.whereEqualTo("administrationId", cleanFilter)
        }
        val snapshot = query.get(Source.CACHE).await()
        if (snapshot.isEmpty) return emptyList()
        return snapshot.documents.mapNotNull(::mapDocumentToSchool)
    }

    override suspend fun administrationExists(administrationId: String): Boolean {
        val snapshot = firestore.collection("administrations")
            .document(administrationId)
            .get(Source.SERVER)
            .await()
        return snapshot.exists()
    }

    override suspend fun schoolExistsByQuery(schoolId: String, administrationIdFilter: String?): Boolean {
        var query: Query = firestore.collection("schools")
        if (!administrationIdFilter.isNullOrBlank()) {
            query = query.whereEqualTo("administrationId", administrationIdFilter)
        }
        val snapshot = query
            .whereEqualTo("schoolId", schoolId)
            .limit(1)
            .get(Source.SERVER)
            .await()
        return !snapshot.isEmpty
    }

    override suspend fun getSchoolMetadata(schoolId: String): RemoteSchoolServerMetadata {
        val snapshot = firestore.collection("schools")
            .document(schoolId)
            .get(Source.SERVER)
            .await()
        return RemoteSchoolServerMetadata(
            exists = snapshot.exists(),
            schoolId = snapshot.getString("schoolId"),
            administrationId = snapshot.getString("administrationId"),
            hasCreatedAt = snapshot.getTimestamp("createdAt") != null
        )
    }

    override suspend fun createSchool(school: School) {
        val data = hashMapOf<String, Any>(
            "schoolId" to school.schoolId,
            "name" to school.name,
            "type" to school.type,
            "administrationId" to school.administrationId,
            "address" to school.address,
            "latitude" to school.latitude,
            "longitude" to school.longitude,
            "isActive" to school.isActive,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        firestore.collection("schools")
            .document(school.schoolId)
            .set(data)
            .await()
    }

    override suspend fun updateSchool(school: School) {
        // Keep immutable keys (schoolId, administrationId, createdAt) untouched on server update
        val data = hashMapOf<String, Any>(
            "name" to school.name,
            "type" to school.type,
            "address" to school.address,
            "latitude" to school.latitude,
            "longitude" to school.longitude,
            "isActive" to school.isActive,
            "updatedAt" to FieldValue.serverTimestamp()
        )
        firestore.collection("schools")
            .document(school.schoolId)
            .update(data)
            .await()
    }

    private fun mapDocumentToSchool(doc: DocumentSnapshot): School? {
        val id = (doc.get("schoolId") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: doc.id.trim()
        val name = (doc.get("name") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val type = (doc.get("type") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: "SCHOOL"
        val administrationId = (doc.get("administrationId") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val address = (doc.get("address") as? String)?.trim() ?: ""
        val latitude = (doc.get("latitude") as? Number)?.toDouble() ?: 0.0
        val longitude = (doc.get("longitude") as? Number)?.toDouble() ?: 0.0
        val isActive = (doc.get("isActive") as? Boolean) ?: true

        return School(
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

    private companion object {
        private const val TAG = "SchoolRemoteDataSource"
    }
}

class SchoolRemoteDataSource internal constructor(
    private val gateway: SchoolFirestoreGateway,
    private val authSessionProvider: AuthSessionProvider? = null,
    private val connectivityChecker: NetworkConnectivityChecker = NetworkConnectivityChecker.AlwaysAvailable
) {
    constructor(firestore: FirebaseFirestore) : this(
        gateway = FirebaseSchoolFirestoreGateway(firestore),
        authSessionProvider = null,
        connectivityChecker = NetworkConnectivityChecker.AlwaysAvailable
    )

    internal constructor(
        firestore: FirebaseFirestore,
        authSessionProvider: AuthSessionProvider?,
        connectivityChecker: NetworkConnectivityChecker = NetworkConnectivityChecker.AlwaysAvailable
    ) : this(
        gateway = FirebaseSchoolFirestoreGateway(firestore),
        authSessionProvider = authSessionProvider,
        connectivityChecker = connectivityChecker
    )

    suspend fun fetchSchools(administrationIdFilter: String? = null): Result<List<School>> {
        val cleanFilter = administrationIdFilter?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }
        if (!connectivityChecker.isNetworkAvailable()) {
            val cached = try {
                gateway.listCachedSchools(cleanFilter)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            if (cached.isNotEmpty()) {
                Log.w(
                    TAG,
                    "Device offline; returning ${cached.size} schools from cache for administrationId=${cleanFilter ?: "ALL"}"
                )
                return Result.success(cached)
            }
            Log.w(
                TAG,
                "Schools load skipped while offline (no cached schools): administrationId=${cleanFilter ?: "ALL"}"
            )
            return Result.failure(
                SchoolRemoteNetworkException(
                    message = "تعذر الاتصال بالخادم أثناء جلب قائمة المدارس؛ يرجى التحقق من الشبكة والمحاولة مجددًا.",
                    firebaseCode = "UNAVAILABLE"
                )
            )
        }
        Log.i(TAG, "Starting schools load: administrationId=${cleanFilter ?: "ALL"}, source=SERVER")
        return try {
            val list = gateway.listSchools(cleanFilter)
            val activeCount = list.count { it.isActive }
            val inactiveCount = list.size - activeCount
            Log.i(
                TAG,
                "Schools load succeeded: administrationId=${cleanFilter ?: "ALL"}, retrievedCount=${list.size}, activeCount=$activeCount, inactiveCount=$inactiveCount"
            )
            Result.success(list)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, "schools")
            val mapped = mapSanitizedException(e, operationVerbAr = "جلب قائمة المدارس")
            val firebaseCode = extractFirebaseCode(e)
            val logMsg = "Schools load failed: administrationId=${cleanFilter ?: "ALL"}, errorType=${mapped.javaClass.simpleName}, rootErrorType=${e.javaClass.simpleName}, firebaseCode=$firebaseCode"
            if (mapped is SchoolRemoteNetworkException) {
                Log.w(TAG, logMsg)
            } else {
                Log.e(TAG, logMsg)
            }
            Result.failure(mapped)
        }
    }

    suspend fun saveSchool(
        school: School,
        isNew: Boolean,
        callerRole: UserRole? = null,
        callerAdministrationId: String? = null
    ): Result<Unit> {
        val cleanSchool = school.copy(
            schoolId = school.schoolId.trim(),
            name = school.name.trim(),
            type = school.type.trim(),
            administrationId = school.administrationId.trim(),
            address = school.address.trim()
        )

        val validation = SchoolValidator.validate(
            schoolId = cleanSchool.schoolId,
            name = cleanSchool.name,
            type = cleanSchool.type,
            administrationId = cleanSchool.administrationId,
            address = cleanSchool.address,
            latitude = cleanSchool.latitude,
            longitude = cleanSchool.longitude
        )
        if (validation is SchoolValidationResult.Invalid) {
            return Result.failure(SchoolRemoteValidationException(validation.message))
        }

        val operationType = if (isNew) OperationType.CREATE else OperationType.UPDATE
        val path = "schools/${cleanSchool.schoolId}"

        return try {
            val (effectiveRole, effectiveAdminId) = resolveVerifiedCallerAuthority(
                fallbackRole = callerRole,
                fallbackAdministrationId = callerAdministrationId
            )

            when (effectiveRole) {
                UserRole.GENERAL_ADMIN -> Unit
                UserRole.ADMINISTRATION_MANAGER -> {
                    if (effectiveAdminId != cleanSchool.administrationId) {
                        return Result.failure(
                            SchoolRemotePermissionException(
                                "مدير الإدارة يمكنه فقط إدارة المدارس التابعة لإدارته ($effectiveAdminId)."
                            )
                        )
                    }
                }
                UserRole.SUPERVISOR -> {
                    return Result.failure(
                        SchoolRemotePermissionException("الموجهون لا يملكون صلاحية إضافة أو تعديل المدارس.")
                    )
                }
                null -> Unit
            }

            if (!gateway.administrationExists(cleanSchool.administrationId)) {
                return Result.failure(
                    SchoolRemoteValidationException(
                        "الإدارة التعليمية المحددة '${cleanSchool.administrationId}' غير موجودة على الخادم؛ يرجى إضافتها أولًا."
                    )
                )
            }

            if (isNew) {
                val queryScopeAdminId = if (effectiveRole == UserRole.ADMINISTRATION_MANAGER) {
                    cleanSchool.administrationId
                } else {
                    null
                }
                if (gateway.schoolExistsByQuery(cleanSchool.schoolId, queryScopeAdminId)) {
                    return Result.failure(
                        SchoolRemoteDuplicateException(
                            "المدرسة برقم المعرّف '${cleanSchool.schoolId}' موجودة مسبقًا في قاعدة البيانات؛ استخدم معرّفًا آخر أو عدّل السجل الحالي."
                        )
                    )
                }
                gateway.createSchool(cleanSchool)
            } else {
                val existing = gateway.getSchoolMetadata(cleanSchool.schoolId)
                if (!existing.exists) {
                    return Result.failure(
                        SchoolRemoteValidationException(
                            "المدرسة برقم المعرّف '${cleanSchool.schoolId}' غير موجودة على الخادم للتعديل."
                        )
                    )
                }
                if (!existing.administrationId.isNullOrBlank() && existing.administrationId != cleanSchool.administrationId) {
                    return Result.failure(
                        SchoolRemoteValidationException(
                            "لا يمكن نقل المدرسة إلى إدارة تعليمية أخرى بعد إنشائها."
                        )
                    )
                }
                if (!existing.hasCreatedAt || existing.schoolId != cleanSchool.schoolId) {
                    return Result.failure(
                        SchoolRemoteValidationException(
                            "سجل المدرسة على الخادم يفتقد حقولًا إلزامية (schoolId أو createdAt)؛ تعذر تحديثه."
                        )
                    )
                }
                gateway.updateSchool(cleanSchool)
            }

            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SchoolRemotePermissionException) {
            Result.failure(e)
        } catch (e: SchoolRemoteValidationException) {
            Result.failure(e)
        } catch (e: SchoolRemoteDuplicateException) {
            Result.failure(e)
        } catch (e: Exception) {
            handleFirestoreError(e, operationType, path)
            Result.failure(mapSanitizedException(e, operationVerbAr = if (isNew) "إضافة المدرسة" else "تعديل المدرسة"))
        }
    }

    private suspend fun resolveVerifiedCallerAuthority(
        fallbackRole: UserRole?,
        fallbackAdministrationId: String?
    ): Pair<UserRole?, String?> {
        val provider = authSessionProvider ?: return fallbackRole to fallbackAdministrationId
        val session = when (val snapshot = provider.getSessionSnapshot()) {
            is AuthSessionSnapshot.Authenticated -> snapshot.session
            is AuthSessionSnapshot.Blocked -> {
                val msg = when (snapshot.reason) {
                    AuthSessionReadBlockReason.PENDING_VERIFICATION ->
                        "جلسة المصادقة قيد التحقق السحابي حاليًا؛ يرجى الانتظار."
                    AuthSessionReadBlockReason.AUTH_OPERATION_IN_PROGRESS ->
                        "توجد عملية مصادقة قيد التنفيذ حاليًا؛ يرجى المحاولة بعد لحظات."
                    AuthSessionReadBlockReason.UNAUTHENTICATED ->
                        "يجب تسجيل الدخول بحساب معتمد لإدارة المدارس."
                }
                throw SchoolRemotePermissionException(msg)
            }
        }

        val empId = EmployeeIdAuthMapper.extractEmployeeIdFromEmail(session.email)
            ?: throw SchoolRemotePermissionException("بريد جلسة المصادقة غير صالح.")
        val expectedEmail = EmployeeIdAuthMapper.deriveInternalEmail(empId)
        if (EmployeeIdAuthMapper.normalizeEmailOrNull(session.email) != expectedEmail) {
            throw SchoolRemotePermissionException("بريد جلسة المصادقة لا يطابق الصيغة المؤسسية المعتمدة.")
        }

        val snapshotData = gateway.getCallerProfileDocument(empId)
        val validation = UserProfileValidator.validate(
            data = snapshotData,
            expectedAuthUid = session.uid,
            expectedEmployeeId = empId,
            expectedInternalEmail = expectedEmail
        )
        val verifiedUser = when (validation) {
            is UserProfileValidationResult.Valid -> validation.user
            is UserProfileValidationResult.Invalid -> {
                throw SchoolRemotePermissionException(validation.message)
            }
        }
        return verifiedUser.role to verifiedUser.administrationId
    }

    private fun extractFirebaseCode(exception: Throwable): String {
        val causes = generateSequence(exception) { it.cause }
        val firestoreException = causes.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
        val networkException = causes.filterIsInstance<FirebaseNetworkException>().firstOrNull()
        return when {
            firestoreException != null -> firestoreException.code.name
            networkException != null -> "FIREBASE_NETWORK_EXCEPTION"
            else -> exception.javaClass.simpleName
        }
    }

    private fun mapSanitizedException(exception: Throwable, operationVerbAr: String): Exception {
        if (exception is CancellationException) throw exception
        val causes = generateSequence(exception) { it.cause }
        val firestoreException = causes.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
        val networkException = causes.filterIsInstance<FirebaseNetworkException>().firstOrNull()

        return when {
            exception is SchoolRemotePermissionException -> exception
            exception is SchoolRemoteValidationException -> exception
            exception is SchoolRemoteDuplicateException -> exception
            exception is SchoolRemoteNetworkException -> exception
            firestoreException != null -> when (firestoreException.code) {
                FirebaseFirestoreException.Code.PERMISSION_DENIED,
                FirebaseFirestoreException.Code.UNAUTHENTICATED -> {
                    SchoolRemotePermissionException(
                        message = "ليس لديك صلاحية لإتمام $operationVerbAr أو يوجد تعارض مع معرّف مسجل أو بيانات الإدارة على الخادم.",
                        firebaseCode = firestoreException.code.name
                    )
                }
                FirebaseFirestoreException.Code.UNAVAILABLE,
                FirebaseFirestoreException.Code.DEADLINE_EXCEEDED -> {
                    SchoolRemoteNetworkException(
                        message = "تعذر الاتصال بالخادم أثناء $operationVerbAr؛ يرجى التحقق من الشبكة والمحاولة مجددًا.",
                        cause = firestoreException,
                        firebaseCode = firestoreException.code.name
                    )
                }
                FirebaseFirestoreException.Code.ALREADY_EXISTS -> {
                    SchoolRemoteDuplicateException(
                        "المدرسة بهذا المعرّف موجودة مسبقًا في قاعدة البيانات."
                    )
                }
                else -> {
                    SchoolRemoteServerException(
                        message = "تعذر إتمام $operationVerbAr عبر الخادم حاليًا.",
                        cause = firestoreException,
                        firebaseCode = firestoreException.code.name
                    )
                }
            }
            networkException != null -> {
                SchoolRemoteNetworkException(
                    message = "تعذر الاتصال بالخادم أثناء $operationVerbAr؛ يرجى التحقق من الشبكة والمحاولة مجددًا.",
                    cause = networkException,
                    firebaseCode = "FIREBASE_NETWORK_EXCEPTION"
                )
            }
            exception is SecurityException -> {
                SchoolRemotePermissionException(
                    message = "ليس لديك صلاحية لإتمام $operationVerbAr.",
                    firebaseCode = "SECURITY_EXCEPTION"
                )
            }
            else -> {
                SchoolRemoteServerException(
                    message = "تعذر إتمام $operationVerbAr عبر الخادم حاليًا.",
                    cause = exception,
                    firebaseCode = exception.javaClass.simpleName
                )
            }
        }
    }

    private companion object {
        private const val TAG = "SchoolRemoteDataSource"
    }
}
