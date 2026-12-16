package com.example.data.remote

import android.content.Context
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseAuthWeakPasswordException
import com.google.firebase.auth.FirebaseUser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.UUID

internal data class CreatedAuthAccountResult(
    val uid: String,
    val internalEmail: String
)

internal interface SupervisorAuthRollbackHandle {
    suspend fun deleteCreatedUser(): Result<Unit>
    suspend fun cleanup()
}

internal interface SupervisorAuthCreationSession {
    val account: CreatedAuthAccountResult
    val rollbackHandle: SupervisorAuthRollbackHandle
}

internal interface SupervisorAuthProvisioner {
    suspend fun createSupervisorAccount(
        internalEmail: String,
        initialPassword: String
    ): Result<SupervisorAuthCreationSession>
}

class SupervisorCreationValidationException(message: String) : IllegalArgumentException(message)

class SupervisorCreationDuplicateException(message: String) : IllegalStateException(message)

class SupervisorCreationPersistenceException(
    message: String,
    val authRollbackSucceeded: Boolean,
    cause: Throwable? = null
) : Exception(message, cause)

internal class SecondaryFirebaseSupervisorAuthProvisioner(
    context: Context
) : SupervisorAuthProvisioner {

    private val appContext: Context = context.applicationContext

    override suspend fun createSupervisorAccount(
        internalEmail: String,
        initialPassword: String
    ): Result<SupervisorAuthCreationSession> {
        val primaryApp = try {
            FirebaseApp.getInstance()
        } catch (_: IllegalStateException) {
            return Result.failure(
                UserDirectoryServerException("تطبيق Firebase الرئيسي غير مهيأ حاليًا.")
            )
        }

        val secondaryAppName = "supervisor_provisioner_${UUID.randomUUID()}"
        val secondaryApp = try {
            FirebaseApp.initializeApp(appContext, primaryApp.options, secondaryAppName)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize secondary FirebaseApp: type=${e.javaClass.simpleName}")
            return Result.failure(
                UserDirectoryServerException("تعذر تهيئة جلسة الإنشاء المستقلة حاليًا.", e)
            )
        }

        val secondaryAuth = try {
            FirebaseAuth.getInstance(secondaryApp)
        } catch (e: Exception) {
            cleanupSecondaryApp(secondaryAuth = null, secondaryApp = secondaryApp)
            Log.e(TAG, "Failed to obtain secondary FirebaseAuth: type=${e.javaClass.simpleName}")
            return Result.failure(
                UserDirectoryServerException("تعذر تهيئة خدمة المصادقة المستقلة حاليًا.", e)
            )
        }

        var createdUser: FirebaseUser? = null
        return try {
            val authResult = secondaryAuth
                .createUserWithEmailAndPassword(internalEmail, initialPassword)
                .await()
            val user = authResult.user
            createdUser = user
            val uid = user?.uid?.trim().orEmpty()
            if (user == null || uid.length !in 6..128) {
                if (user != null) {
                    runCatching {
                        withContext(NonCancellable) {
                            user.delete().await()
                        }
                    }
                }
                cleanupSecondaryApp(secondaryAuth = secondaryAuth, secondaryApp = secondaryApp)
                return Result.failure(
                    UserDirectoryServerException("فشل استلام معرف الحساب الصالح من خدمة المصادقة.")
                )
            }

            val rollbackHandle = object : SupervisorAuthRollbackHandle {
                @Volatile
                private var cleaned = false

                override suspend fun deleteCreatedUser(): Result<Unit> = withContext(NonCancellable) {
                    try {
                        user.delete().await()
                        Result.success(Unit)
                    } catch (e: Exception) {
                        val code = (e as? FirebaseAuthException)?.errorCode ?: e.javaClass.simpleName
                        Log.e(TAG, "Rollback delete failed after Firestore write failure: code=$code")
                        Result.failure(e)
                    } finally {
                        if (!cleaned) {
                            cleaned = true
                            cleanupSecondaryApp(secondaryAuth = secondaryAuth, secondaryApp = secondaryApp)
                        }
                    }
                }

                override suspend fun cleanup() {
                    if (!cleaned) {
                        cleaned = true
                        cleanupSecondaryApp(secondaryAuth = secondaryAuth, secondaryApp = secondaryApp)
                    }
                }
            }

            Result.success(
                object : SupervisorAuthCreationSession {
                    override val account = CreatedAuthAccountResult(
                        uid = uid,
                        internalEmail = internalEmail
                    )
                    override val rollbackHandle = rollbackHandle
                }
            )
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                createdUser?.let { user ->
                    runCatching { user.delete().await() }
                }
                cleanupSecondaryApp(secondaryAuth = secondaryAuth, secondaryApp = secondaryApp)
            }
            throw e
        } catch (e: Exception) {
            cleanupSecondaryApp(secondaryAuth = secondaryAuth, secondaryApp = secondaryApp)
            logSanitizedAuthFailure(e)
            Result.failure(mapSanitizedAuthException(e))
        }
    }

    private suspend fun cleanupSecondaryApp(
        secondaryAuth: FirebaseAuth?,
        secondaryApp: FirebaseApp?
    ) = withContext(NonCancellable) {
        if (secondaryAuth != null) {
            runCatching { secondaryAuth.signOut() }
        }
        if (secondaryApp != null) {
            runCatching { secondaryApp.delete() }
        }
    }

    private fun logSanitizedAuthFailure(exception: Throwable) {
        val causes = generateSequence(exception) { it.cause }
        val authEx = causes.filterIsInstance<FirebaseAuthException>().firstOrNull()
        if (authEx != null) {
            Log.e(TAG, "Secondary Auth provisioning error: errorCode=${authEx.errorCode}")
        } else {
            Log.e(TAG, "Secondary Auth provisioning error: type=${exception.javaClass.simpleName}")
        }
    }

    private fun mapSanitizedAuthException(exception: Throwable): Exception {
        val causes = generateSequence(exception) { it.cause }
        val collisionEx = causes.filterIsInstance<FirebaseAuthUserCollisionException>().firstOrNull()
        val weakPasswordEx = causes.filterIsInstance<FirebaseAuthWeakPasswordException>().firstOrNull()
        val authEx = causes.filterIsInstance<FirebaseAuthException>().firstOrNull()
        val networkEx = causes.filterIsInstance<FirebaseNetworkException>().firstOrNull()

        return when {
            collisionEx != null -> SupervisorCreationDuplicateException(
                "يوجد حساب مصادقة مسجل مسبقًا لهذا الرقم الوظيفي؛ لا يمكن تكرار الرقم الوظيفي."
            )
            weakPasswordEx != null -> SupervisorCreationValidationException(
                "كلمة المرور الأولية ضعيفة ولا تستوفي متطلبات الأمان (6 أحرف على الأقل)."
            )
            networkEx != null -> UserDirectoryNetworkException(
                "تعذر الاتصال بخادم المصادقة حاليًا؛ يرجى التحقق من اتصال الإنترنت والمحاولة مجددًا.",
                networkEx
            )
            authEx != null && authEx.errorCode == "ERROR_TOO_MANY_REQUESTS" -> UserDirectoryServerException(
                "تم تجاوز حد المحاولات المسموح به مؤقتًا؛ يرجى الانتظار والمحاولة لاحقًا.",
                authEx
            )
            authEx != null -> UserDirectoryServerException(
                "تعذر إنشاء حساب المصادقة للموجه حاليًا.",
                authEx
            )
            else -> UserDirectoryServerException(
                "تعذر إنشاء حساب المصادقة للموجه حاليًا."
            )
        }
    }

    private companion object {
        const val TAG = "SupervisorAuthProvisioner"
    }
}
