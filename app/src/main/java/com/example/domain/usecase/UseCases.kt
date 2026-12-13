package com.example.domain.usecase

import com.example.domain.model.Administration
import com.example.domain.model.AuthOutcome
import com.example.domain.model.Visit
import com.example.domain.repository.AuthRepository
import com.example.domain.repository.SupervisionRepository
import kotlinx.coroutines.flow.Flow

class LoginUseCase(
    private val authRepository: AuthRepository
) {
    suspend operator fun invoke(
        employeeId: String,
        password: String,
        rememberEmployeeId: Boolean,
        keepSignedIn: Boolean
    ): AuthOutcome {
        return authRepository.login(
            employeeId = employeeId,
            password = password,
            rememberEmployeeId = rememberEmployeeId,
            keepSignedIn = keepSignedIn
        )
    }
}

class VerifySessionUseCase(
    private val authRepository: AuthRepository
) {
    suspend operator fun invoke(): AuthOutcome? {
        return authRepository.restorePersistentSession()
    }
}

class SignOutUseCase(
    private val authRepository: AuthRepository
) {
    suspend operator fun invoke() {
        authRepository.signOut()
    }
}

class GetVisitsUseCase(
    private val supervisionRepository: SupervisionRepository
) {
    operator fun invoke(): Flow<List<Visit>> {
        return supervisionRepository.getVisits()
    }
}

class GetAdministrationsUseCase(
    private val supervisionRepository: SupervisionRepository
) {
    operator fun invoke(): Flow<List<Administration>> {
        return supervisionRepository.getAdministrations()
    }
}
