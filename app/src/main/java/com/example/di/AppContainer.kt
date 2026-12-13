package com.example.di

import android.content.Context
import androidx.room.Room
import com.example.R
import com.example.data.local.AppDatabase
import com.example.data.local.AuthPreferences
import com.example.data.remote.AuthRemoteDataSource
import com.example.data.remote.AuthSessionTracker
import com.example.data.remote.FirebaseAuthSessionProvider
import com.example.data.repository.AuthRepositoryImpl
import com.example.data.repository.SupervisionRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.domain.repository.AuthRepository
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.SupervisionRepository
import com.example.domain.repository.UserRepository
import com.example.domain.usecase.LoginUseCase
import com.example.domain.usecase.SignOutUseCase
import com.example.domain.usecase.VerifySessionUseCase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore

class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    private val database: AppDatabase by lazy {
        Room.databaseBuilder(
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

    private val authSessionTracker: AuthSessionTracker by lazy {
        AuthSessionTracker(firebaseAuth = firebaseAuth)
    }

    private val authSessionProvider: AuthSessionProvider by lazy {
        FirebaseAuthSessionProvider(auth = firebaseAuth, sessionTracker = authSessionTracker)
    }

    private val authRemoteDataSource: AuthRemoteDataSource by lazy {
        AuthRemoteDataSource(auth = firebaseAuth, db = firestore, sessionTracker = authSessionTracker)
    }

    private val userRepository: UserRepository by lazy {
        UserRepositoryImpl(database.userDao())
    }

    val supervisionRepository: SupervisionRepository by lazy {
        SupervisionRepositoryImpl(
            supervisionDao = database.supervisionDao(),
            userRepository = userRepository,
            authSessionProvider = authSessionProvider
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

    fun dispose() {
        authSessionTracker.dispose()
    }
}
