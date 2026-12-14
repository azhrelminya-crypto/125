package com.example.di

import android.content.Context
import androidx.room.Room
import com.example.R
import com.example.data.local.AppDatabase
import com.example.data.local.AuthPreferences
import com.example.data.remote.AdministrationRemoteDataSource
import com.example.data.remote.AuthBackendClient
import com.example.data.remote.AuthRemoteDataSource
import com.example.data.remote.AuthSdkOperationCoordinator
import com.example.data.remote.AuthSessionTracker
import com.example.data.remote.AuthStateListenable
import com.example.data.remote.FirebaseAuthBackendClient
import com.example.data.remote.FirebaseAuthSessionProvider
import com.example.data.remote.SchoolRemoteDataSource
import com.example.data.remote.UserProfileServerSource
import com.example.data.repository.AuthRepositoryImpl
import com.example.data.repository.SupervisionRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.domain.repository.AuthRepository
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.SupervisionRepository
import com.example.domain.repository.UserRepository
import com.example.domain.usecase.GetAdministrationsUseCase
import com.example.domain.usecase.GetSchoolsUseCase
import com.example.domain.usecase.LoginUseCase
import com.example.domain.usecase.RefreshAdministrationsUseCase
import com.example.domain.usecase.RefreshSchoolsUseCase
import com.example.domain.usecase.SaveAdministrationUseCase
import com.example.domain.usecase.SaveSchoolUseCase
import com.example.domain.usecase.SignOutUseCase
import com.example.domain.usecase.VerifySessionUseCase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore

class AppContainer internal constructor(
    context: Context,
    private val customDatabase: AppDatabase? = null,
    private val customAuthStateListenable: AuthStateListenable? = null,
    private val customAuthBackendClient: AuthBackendClient? = null,
    private val customProfileServerSource: UserProfileServerSource? = null,
    private val customAdministrationRemoteDataSource: AdministrationRemoteDataSource? = null,
    private val customSchoolRemoteDataSource: SchoolRemoteDataSource? = null
) {
    constructor(context: Context) : this(
        context = context,
        customDatabase = null,
        customAuthStateListenable = null,
        customAuthBackendClient = null,
        customProfileServerSource = null,
        customAdministrationRemoteDataSource = null,
        customSchoolRemoteDataSource = null
    )

    private val appContext = context.applicationContext

    private val database: AppDatabase by lazy {
        customDatabase ?: Room.databaseBuilder(
            appContext,
            AppDatabase::class.java,
            "supervision_db"
        )
            .addMigrations(AppDatabase.MIGRATION_1_2)
            .build()
    }

    private val firebaseAuth: FirebaseAuth by lazy {
        FirebaseAuth.getInstance()
    }

    private val firestore: FirebaseFirestore by lazy {
        val databaseId = appContext.getString(R.string.firestore_database_id)
        FirebaseFirestore.getInstance(databaseId)
    }

    private val authPreferences: AuthPreferences by lazy {
        AuthPreferences(appContext)
    }

    private val sessionTrackerLazy = lazy {
        if (customAuthStateListenable != null) {
            AuthSessionTracker(authStateListenable = customAuthStateListenable)
        } else {
            AuthSessionTracker(firebaseAuth = firebaseAuth)
        }
    }

    internal val sessionTracker: AuthSessionTracker by sessionTrackerLazy

    internal val authSessionProvider: AuthSessionProvider by lazy {
        if (customAuthBackendClient != null) {
            FirebaseAuthSessionProvider(
                sessionReader = {
                    customAuthBackendClient.currentUser?.let { user -> user.uid to user.email }
                },
                sessionTracker = sessionTracker
            )
        } else {
            FirebaseAuthSessionProvider(auth = firebaseAuth, sessionTracker = sessionTracker)
        }
    }

    private val authSdkCoordinatorLazy = lazy {
        val client = customAuthBackendClient ?: FirebaseAuthBackendClient(firebaseAuth)
        AuthSdkOperationCoordinator(
            authClient = client,
            sessionTracker = sessionTracker
        )
    }

    internal val authSdkCoordinator: AuthSdkOperationCoordinator by authSdkCoordinatorLazy

    internal val authRemoteDataSource: AuthRemoteDataSource by lazy {
        if (customAuthBackendClient != null && customProfileServerSource != null) {
            AuthRemoteDataSource(
                profileSource = customProfileServerSource,
                sessionTracker = sessionTracker,
                coordinator = authSdkCoordinator
            )
        } else {
            AuthRemoteDataSource(
                auth = firebaseAuth,
                db = firestore,
                sessionTracker = sessionTracker,
                coordinator = authSdkCoordinator
            )
        }
    }

    private val administrationRemoteDataSource: AdministrationRemoteDataSource by lazy {
        customAdministrationRemoteDataSource ?: AdministrationRemoteDataSource(firestore)
    }

    private val schoolRemoteDataSource: SchoolRemoteDataSource by lazy {
        customSchoolRemoteDataSource ?: SchoolRemoteDataSource(firestore)
    }

    private val userRepository: UserRepository by lazy {
        UserRepositoryImpl(database.userDao())
    }

    val supervisionRepository: SupervisionRepository by lazy {
        SupervisionRepositoryImpl(
            supervisionDao = database.supervisionDao(),
            userRepository = userRepository,
            authSessionProvider = authSessionProvider,
            administrationRemoteDataSource = administrationRemoteDataSource,
            schoolRemoteDataSource = schoolRemoteDataSource
        )
    }

    val authRepository: AuthRepository by lazy {
        AuthRepositoryImpl(
            remoteDataSource = authRemoteDataSource,
            userRepository = userRepository,
            authPreferences = authPreferences
        )
    }

    val loginUseCase: LoginUseCase by lazy { LoginUseCase(authRepository) }
    val verifySessionUseCase: VerifySessionUseCase by lazy { VerifySessionUseCase(authRepository) }
    val signOutUseCase: SignOutUseCase by lazy { SignOutUseCase(authRepository) }
    val getAdministrationsUseCase: GetAdministrationsUseCase by lazy { GetAdministrationsUseCase(supervisionRepository) }
    val refreshAdministrationsUseCase: RefreshAdministrationsUseCase by lazy { RefreshAdministrationsUseCase(supervisionRepository) }
    val saveAdministrationUseCase: SaveAdministrationUseCase by lazy { SaveAdministrationUseCase(supervisionRepository) }
    val getSchoolsUseCase: GetSchoolsUseCase by lazy { GetSchoolsUseCase(supervisionRepository) }
    val refreshSchoolsUseCase: RefreshSchoolsUseCase by lazy { RefreshSchoolsUseCase(supervisionRepository) }
    val saveSchoolUseCase: SaveSchoolUseCase by lazy { SaveSchoolUseCase(supervisionRepository) }

    fun dispose() {
        if (authSdkCoordinatorLazy.isInitialized()) {
            authSdkCoordinator.dispose()
        }
        if (sessionTrackerLazy.isInitialized()) {
            sessionTracker.dispose()
        }
    }
}
