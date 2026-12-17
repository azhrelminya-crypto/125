package com.example.data.remote

import android.content.Context
import android.util.Log
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.security.EmployeeIdAuthMapper
import com.example.security.RemoteUserSnapshotData
import com.example.security.ValidatedSupervisorInput
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.Locale

class UserDirectoryPermissionException(message: String) : SecurityException(message)

class UserDirectoryNetworkException(message: String, cause: Throwable? = null) : Exception(message, cause)

class UserDirectoryServerException(message: String, cause: Throwable? = null) : Exception(message, cause)

internal data class RawUserDocument(
    val documentId: String,
    val uid: String?,
    val employeeId: String?,
    val fullName: String?,
    val roleRaw: String?,
    val administrationId: String?,
    val specialization: String?,
    val phone: String?,
    val internalEmail: String?,
    val isActive: Boolean?,
    val isApproved: Boolean?,
    val rawCreatedAt: Any?,
    val rawUpdatedAt: Any? = null
)

internal interface UserDirectoryRemoteSource {
    suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData>
    suspend fun fetchUsers(
        requesterRole: UserRole,
        requesterAdministrationId: String
    ): Result<List<User>>
}

internal interface SupervisorCreationRemoteSource {
    suspend fun createSupervisor(
        requesterRole: UserRole,
        input: ValidatedSupervisorInput
    ): Result<User>
}

internal interface UserDirectoryFirestoreGateway {
    suspend fun getCallerProfileDocument(employeeId: String): RemoteUserSnapshotData
    suspend fun listAllUserDocuments(): List<RawUserDocument>
    suspend fun listUserDocumentsByAdministration(administrationId: String): List<RawUserDocument>
}

internal interface SupervisorProvisioningFirestoreGateway {
    suspend fun userDocumentExists(employeeId: String): Boolean
    suspend fun isAdministrationActive(administrationId: String): Boolean?
    suspend fun createSupervisorDocument(input: ValidatedSupervisorInput, uid: String): User
}

private class FirebaseUserDirectoryFirestoreGateway(
    private val firestore: FirebaseFirestore
) : UserDirectoryFirestoreGateway, SupervisorProvisioningFirestoreGateway {

    override suspend fun getCallerProfileDocument(employeeId: String): RemoteUserSnapshotData {
        val snapshot = retryOnceOnTransientUnavailable {
            firestore.collection("users")
                .document(employeeId)
                .get(Source.SERVER)
                .await()
        }

        return RemoteUserSnapshotData(
            exists = snapshot.exists(),
            uid = snapshot.get("uid") as? String,
            employeeId = snapshot.get("employeeId") as? String,
            fullName = snapshot.get("fullName"),
            roleRaw = snapshot.get("role") as? String,
            administrationId = snapshot.get("administrationId") as? String,
            specialization = snapshot.get("specialization"),
            phone = snapshot.get("phone"),
            internalEmail = snapshot.get("internalEmail") as? String,
            isActive = snapshot.get("isActive") as? Boolean,
            isApproved = snapshot.get("isApproved") as? Boolean,
            rawCreatedAt = snapshot.get("createdAt"),
            rawUpdatedAt = snapshot.get("updatedAt")
        )
    }

    override suspend fun listAllUserDocuments(): List<RawUserDocument> {
        val snapshot = retryOnceOnTransientUnavailable {
            firestore.collection("users")
                .get(Source.SERVER)
                .await()
        }
        return snapshot.documents.map { doc ->
            mapSnapshotToRawDoc(doc)
        }
    }

    override suspend fun listUserDocumentsByAdministration(administrationId: String): List<RawUserDocument> {
        val snapshot = retryOnceOnTransientUnavailable {
            firestore.collection("users")
                .whereEqualTo("administrationId", administrationId)
                .get(Source.SERVER)
                .await()
        }
        return snapshot.documents.map { doc ->
            mapSnapshotToRawDoc(doc)
        }
    }

    override suspend fun userDocumentExists(employeeId: String): Boolean {
        val snapshot = firestore.collection("users")
            .document(employeeId)
            .get(Source.SERVER)
            .await()
        return snapshot.exists()
    }

    override suspend fun isAdministrationActive(administrationId: String): Boolean? {
        val snapshot = firestore.collection("administrations")
            .document(administrationId)
            .get(Source.SERVER)
            .await()
        return snapshot.exists() && snapshot.getBoolean("isActive") == true
    }

    override suspend fun createSupervisorDocument(input: ValidatedSupervisorInput, uid: String): User {
        val docRef = firestore.collection("users").document(input.employeeId)
        val payload = hashMapOf<String, Any?>(
            "employeeId" to input.employeeId,
            "uid" to uid,
            "fullName" to input.fullName,
            "role" to UserRole.SUPERVISOR.name,
            "administrationId" to input.administrationId,
            "internalEmail" to input.internalEmail,
            "isActive" to input.isActive,
            "isApproved" to input.isApproved,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        if (input.specialization != null) {
            payload["specialization"] = input.specialization
        }
        if (input.phone != null) {
            payload["phone"] = input.phone
        }

        docRef.set(payload).await()

        val createdAtMillis = runCatching {
            val savedSnap = docRef.get(Source.SERVER).await()
            val ts = savedSnap.get("createdAt") as? Timestamp
            ts?.toDate()?.time
        }.getOrNull()?.takeIf { it > 0L } ?: System.currentTimeMillis()

        return User(
            uid = uid,
            employeeId = input.employeeId,
            fullName = input.fullName,
            role = UserRole.SUPERVISOR,
            administrationId = input.administrationId,
            specialization = input.specialization,
            phone = input.phone,
            internalEmail = input.internalEmail,
            isActive = input.isActive,
            isApproved = input.isApproved,
            createdAt = createdAtMillis
        )
    }

    private fun mapSnapshotToRawDoc(doc: com.google.firebase.firestore.DocumentSnapshot): RawUserDocument {
        return RawUserDocument(
            documentId = doc.id,
            uid = doc.get("uid") as? String,
            employeeId = doc.get("employeeId") as? String,
            fullName = doc.get("fullName") as? String,
            roleRaw = doc.get("role") as? String,
            administrationId = doc.get("administrationId") as? String,
            specialization = (doc.get("specialization") as? String)?.trim()?.ifEmpty { null },
            phone = (doc.get("phone") as? String)?.trim()?.ifEmpty { null },
            internalEmail = doc.get("internalEmail") as? String,
            isActive = doc.get("isActive") as? Boolean,
            isApproved = doc.get("isApproved") as? Boolean,
            rawCreatedAt = doc.get("createdAt"),
            rawUpdatedAt = doc.get("updatedAt")
        )
    }
}

class UserRemoteDataSource internal constructor(
    private val gateway: UserDirectoryFirestoreGateway,
    private val provisioningGateway: SupervisorProvisioningFirestoreGateway? = gateway as? SupervisorProvisioningFirestoreGateway,
    private val supervisorAuthProvisioner: SupervisorAuthProvisioner? = null,
    private val connectivityChecker: NetworkConnectivityChecker = NetworkConnectivityChecker.AlwaysAvailable
) : UserDirectoryRemoteSource, SupervisorCreationRemoteSource {

    constructor(firestore: FirebaseFirestore) : this(
        gateway = FirebaseUserDirectoryFirestoreGateway(firestore),
        supervisorAuthProvisioner = null,
        connectivityChecker = NetworkConnectivityChecker.AlwaysAvailable
    )

    internal constructor(
        firestore: FirebaseFirestore,
        supervisorAuthProvisioner: SupervisorAuthProvisioner,
        connectivityChecker: NetworkConnectivityChecker = NetworkConnectivityChecker.AlwaysAvailable
    ) : this(
        gateway = FirebaseUserDirectoryFirestoreGateway(firestore),
        supervisorAuthProvisioner = supervisorAuthProvisioner,
        connectivityChecker = connectivityChecker
    )

    constructor(
        firestore: FirebaseFirestore,
        context: Context,
        connectivityChecker: NetworkConnectivityChecker = AndroidNetworkConnectivityChecker(context)
    ) : this(
        gateway = FirebaseUserDirectoryFirestoreGateway(firestore),
        supervisorAuthProvisioner = SecondaryFirebaseSupervisorAuthProvisioner(context),
        connectivityChecker = connectivityChecker
    )

    override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> {
        val normalizedId = EmployeeIdAuthMapper.normalize(employeeId)
        if (!EmployeeIdAuthMapper.isValidNormalizedId(normalizedId)) {
            return Result.failure(
                UserDirectoryPermissionException("رقم السجل الوظيفي للجلسة الحالية غير صالح.")
            )
        }

        if (!connectivityChecker.isNetworkAvailable()) {
            Log.w("UserRemoteDataSource", "Offline fast-path for fetchCallerProfile; skipping Source.SERVER read")
            return Result.failure(
                UserDirectoryNetworkException(
                    "تعذر الاتصال بالخادم حاليًا؛ يرجى التحقق من اتصال الإنترنت والمحاولة مجددًا."
                )
            )
        }

        return try {
            val snapshotData = gateway.getCallerProfileDocument(normalizedId)
            Result.success(snapshotData)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, "users")
            Result.failure(mapSanitizedException(e))
        }
    }

    override suspend fun fetchUsers(
        requesterRole: UserRole,
        requesterAdministrationId: String
    ): Result<List<User>> {
        if (requesterRole == UserRole.SUPERVISOR) {
            return Result.failure(
                UserDirectoryPermissionException("الموجه لا يملك صلاحية عرض دليل المستخدمين.")
            )
        }

        val normalizedAdminId = requesterAdministrationId.trim()
        if (!EmployeeIdAuthMapper.isValidAdministrationBinding(requesterRole, normalizedAdminId)) {
            return Result.failure(
                UserDirectoryPermissionException("معرّف الإدارة التعليمية للمستخدم الحالي غير صالح.")
            )
        }

        if (!connectivityChecker.isNetworkAvailable()) {
            Log.w("UserRemoteDataSource", "Offline fast-path for fetchUsers; skipping Source.SERVER read")
            return Result.failure(
                UserDirectoryNetworkException(
                    "تعذر الاتصال بالخادم حاليًا؛ يرجى التحقق من اتصال الإنترنت والمحاولة مجددًا."
                )
            )
        }

        return try {
            val rawDocs = when (requesterRole) {
                UserRole.GENERAL_ADMIN -> gateway.listAllUserDocuments()
                UserRole.ADMINISTRATION_MANAGER -> gateway.listUserDocumentsByAdministration(normalizedAdminId)
                UserRole.SUPERVISOR -> return Result.failure(
                    UserDirectoryPermissionException("الموجه لا يملك صلاحية عرض دليل المستخدمين.")
                )
            }

            val mappedUsers = rawDocs.mapNotNull(::mapDocumentToUser)
            val scopedUsers = enforceScope(
                users = mappedUsers,
                requesterRole = requesterRole,
                requesterAdministrationId = normalizedAdminId
            )
            Result.success(scopedUsers)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, "users")
            Result.failure(mapSanitizedException(e))
        }
    }

    override suspend fun createSupervisor(
        requesterRole: UserRole,
        input: ValidatedSupervisorInput
    ): Result<User> {
        if (requesterRole != UserRole.GENERAL_ADMIN) {
            return Result.failure(
                UserDirectoryPermissionException("فقط المدير العام يملك صلاحية إضافة موجه جديد.")
            )
        }
        if (input.role != UserRole.SUPERVISOR) {
            return Result.failure(
                SupervisorCreationValidationException("لا يُسمح إلا بإنشاء حسابات بدور موجه (SUPERVISOR) من هذه الشاشة.")
            )
        }

        val provisioner = supervisorAuthProvisioner
            ?: return Result.failure(
                UserDirectoryServerException("خدمة إنشاء حسابات المصادقة المستقلة غير متاحة حاليًا.")
            )
        val firestoreGateway = provisioningGateway
            ?: return Result.failure(
                UserDirectoryServerException("بوابة حفظ ملفات المستخدمين غير متاحة حاليًا.")
            )

        // 1. Pre-check server existence & administration status BEFORE touching Firebase Auth
        val preCheckFailure = try {
            if (firestoreGateway.userDocumentExists(input.employeeId)) {
                SupervisorCreationDuplicateException("الرقم الوظيفي مسجل مسبقًا في قاعدة البيانات؛ لا يمكن تكراره.")
            } else {
                val adminActive = firestoreGateway.isAdministrationActive(input.administrationId)
                if (adminActive == false) {
                    SupervisorCreationValidationException("الإدارة التعليمية المحددة غير موجودة أو معطلة حاليًا.")
                } else {
                    null
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, "users/${input.employeeId}")
            mapSanitizedException(e)
        }
        if (preCheckFailure != null) {
            return Result.failure(preCheckFailure)
        }

        // 2. Create Auth account on an independent secondary FirebaseApp so active GENERAL_ADMIN session stays intact
        val authResult = provisioner.createSupervisorAccount(
            internalEmail = input.internalEmail,
            initialPassword = input.initialPassword
        )
        if (authResult.isFailure) {
            return Result.failure(
                authResult.exceptionOrNull()
                    ?: UserDirectoryServerException("تعذر إنشاء حساب المصادقة للموجه حاليًا.")
            )
        }

        val authSession = authResult.getOrThrow()
        var firestoreSucceeded = false
        return try {
            val createdUser = firestoreGateway.createSupervisorDocument(
                input = input,
                uid = authSession.account.uid
            )
            firestoreSucceeded = true
            authSession.rollbackHandle.cleanup()
            Result.success(createdUser)
        } catch (e: CancellationException) {
            if (!firestoreSucceeded) {
                withContext(NonCancellable) {
                    authSession.rollbackHandle.deleteCreatedUser()
                }
            } else {
                withContext(NonCancellable) {
                    authSession.rollbackHandle.cleanup()
                }
            }
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, "users/${input.employeeId}")
            val rollbackResult = withContext(NonCancellable) {
                authSession.rollbackHandle.deleteCreatedUser()
            }
            val mapped = mapSanitizedException(e)
            val baseMessage = when (mapped) {
                is UserDirectoryPermissionException ->
                    "رفضت قاعدة البيانات إنشاء ملف الموجه (تحقق من الصلاحيات أو البيانات)."
                is UserDirectoryNetworkException ->
                    "تعذر الاتصال بقاعدة البيانات أثناء حفظ ملف الموجه."
                else ->
                    "تعذر حفظ ملف الموجه في قاعدة البيانات."
            }
            val rollbackMessage = if (rollbackResult.isSuccess) {
                "$baseMessage تم التراجع عن حساب المصادقة لتفادي ترك حساب يتيم."
            } else {
                "$baseMessage تعذر حذف حساب المصادقة المؤقت تلقائيًا؛ يرجى تنظيف الحساب يدويًا من لوحة Firebase."
            }
            Result.failure(
                SupervisorCreationPersistenceException(
                    message = rollbackMessage,
                    authRollbackSucceeded = rollbackResult.isSuccess,
                    cause = mapped
                )
            )
        }
    }

    internal fun mapDocumentToUser(doc: RawUserDocument): User? {
        val docId = doc.documentId.trim().lowercase(Locale.ROOT)
        val rawEmployeeId = doc.employeeId?.trim()?.lowercase(Locale.ROOT) ?: return null
        if (docId != rawEmployeeId || !EmployeeIdAuthMapper.isValidNormalizedId(rawEmployeeId)) {
            return null
        }

        val uid = doc.uid?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val fullName = doc.fullName?.trim()?.takeIf { it.length in 2..100 } ?: return null
        val role = UserRole.entries.firstOrNull { it.name == doc.roleRaw } ?: return null
        val administrationId = doc.administrationId?.trim() ?: return null
        if (!EmployeeIdAuthMapper.isValidAdministrationBinding(role, administrationId)) {
            return null
        }

        val internalEmail = EmployeeIdAuthMapper.normalizeEmailOrNull(doc.internalEmail) ?: return null
        if (internalEmail != EmployeeIdAuthMapper.deriveInternalEmail(rawEmployeeId)) {
            return null
        }

        val isActive = doc.isActive ?: return null
        val isApproved = doc.isApproved ?: return null

        val createdAt = when (val ts = doc.rawCreatedAt) {
            is Timestamp -> ts.toDate().time
            is Number -> ts.toLong()
            else -> 0L
        }
        if (createdAt <= 0L) {
            return null
        }

        return User(
            uid = uid,
            employeeId = rawEmployeeId,
            fullName = fullName,
            role = role,
            administrationId = administrationId,
            specialization = doc.specialization?.trim()?.takeIf { it.isNotEmpty() && it.length <= 100 },
            phone = doc.phone?.trim()?.takeIf { it.isNotEmpty() && it.length <= 30 },
            internalEmail = internalEmail,
            isActive = isActive,
            isApproved = isApproved,
            createdAt = createdAt
        )
    }

    internal fun enforceScope(
        users: List<User>,
        requesterRole: UserRole,
        requesterAdministrationId: String
    ): List<User> {
        return when (requesterRole) {
            UserRole.GENERAL_ADMIN -> users
            UserRole.ADMINISTRATION_MANAGER -> users.filter { user ->
                user.role == UserRole.SUPERVISOR && user.administrationId == requesterAdministrationId
            }
            UserRole.SUPERVISOR -> emptyList()
        }
    }

    internal fun mapSanitizedException(exception: Throwable): Exception {
        val causes = generateSequence(exception) { it.cause }
        val firestoreException = causes.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
        val networkException = causes.filterIsInstance<FirebaseNetworkException>().firstOrNull()

        return when {
            firestoreException != null -> when (firestoreException.code) {
                FirebaseFirestoreException.Code.PERMISSION_DENIED,
                FirebaseFirestoreException.Code.UNAUTHENTICATED -> {
                    UserDirectoryPermissionException(
                        "ليس لديك صلاحية للوصول إلى دليل المستخدمين أو انتهت صلاحية الجلسة."
                    )
                }
                FirebaseFirestoreException.Code.UNAVAILABLE,
                FirebaseFirestoreException.Code.DEADLINE_EXCEEDED -> {
                    UserDirectoryNetworkException(
                        "تعذر الاتصال بالخادم حاليًا؛ يرجى التحقق من اتصال الإنترنت والمحاولة مجددًا.",
                        firestoreException
                    )
                }
                else -> {
                    UserDirectoryServerException(
                        "تعذر تحديث دليل المستخدمين من الخادم حاليًا.",
                        firestoreException
                    )
                }
            }
            networkException != null -> {
                UserDirectoryNetworkException(
                    "تعذر الاتصال بالخادم حاليًا؛ يرجى التحقق من اتصال الإنترنت والمحاولة مجددًا.",
                    networkException
                )
            }
            exception is UserDirectoryPermissionException -> exception
            exception is UserDirectoryNetworkException -> exception
            exception is SecurityException -> {
                UserDirectoryPermissionException("ليس لديك صلاحية للوصول إلى دليل المستخدمين.")
            }
            else -> {
                UserDirectoryServerException("تعذر تحديث دليل المستخدمين من الخادم حاليًا.")
            }
        }
    }
}
