package com.example.security

import com.example.domain.model.UserRole

object UserAccountCreationPolicy {
    const val NEW_SUPERVISOR_IS_ACTIVE = true
    const val NEW_SUPERVISOR_IS_APPROVED = false
}

data class CreateSupervisorRequest(
    val employeeId: String,
    val fullName: String,
    val administrationId: String,
    val specialization: String?,
    val phone: String?,
    val initialPassword: String
) {
    override fun toString(): String =
        "CreateSupervisorRequest(employeeId=$employeeId, fullName=$fullName, administrationId=$administrationId, specialization=$specialization, phone=$phone, initialPassword=[REDACTED])"
}

data class ValidatedSupervisorInput(
    val employeeId: String,
    val internalEmail: String,
    val fullName: String,
    val role: UserRole = UserRole.SUPERVISOR,
    val administrationId: String,
    val specialization: String?,
    val phone: String?,
    val initialPassword: String,
    val isActive: Boolean = UserAccountCreationPolicy.NEW_SUPERVISOR_IS_ACTIVE,
    val isApproved: Boolean = UserAccountCreationPolicy.NEW_SUPERVISOR_IS_APPROVED
) {
    override fun toString(): String =
        "ValidatedSupervisorInput(employeeId=$employeeId, role=$role, administrationId=$administrationId, isActive=$isActive, isApproved=$isApproved, initialPassword=[REDACTED])"
}

enum class UserCreationFieldError {
    INVALID_EMPLOYEE_ID,
    INVALID_FULL_NAME,
    INVALID_ADMINISTRATION_ID,
    INVALID_SPECIALIZATION,
    INVALID_PHONE,
    INVALID_PASSWORD
}

sealed interface UserCreationValidationResult {
    data class Valid(val input: ValidatedSupervisorInput) : UserCreationValidationResult
    data class Invalid(
        val fieldErrors: Map<UserCreationFieldError, String>,
        val message: String
    ) : UserCreationValidationResult
}

object UserCreationValidator {
    private const val MIN_PASSWORD_LENGTH = 6
    private const val MAX_PASSWORD_LENGTH = 128
    private const val MAX_SPECIALIZATION_LENGTH = 100
    private const val MAX_PHONE_LENGTH = 30
    private val PHONE_ALLOWED_REGEX = Regex("""^[+0-9()\s\-]{6,30}$""")

    fun validate(
        request: CreateSupervisorRequest,
        validActiveAdministrationIds: Set<String>? = null
    ): UserCreationValidationResult {
        val errors = linkedMapOf<UserCreationFieldError, String>()

        val normalizedEmployeeId = EmployeeIdAuthMapper.normalize(request.employeeId)
        if (!EmployeeIdAuthMapper.isValidNormalizedId(normalizedEmployeeId)) {
            errors[UserCreationFieldError.INVALID_EMPLOYEE_ID] =
                "الرقم الوظيفي يجب أن يتكون من 3 إلى 40 حرفًا إنجليزيًا صغيرًا أو رقمًا أو (- أو _)."
        }

        val trimmedFullName = request.fullName.trim()
        if (trimmedFullName.length !in 2..100) {
            errors[UserCreationFieldError.INVALID_FULL_NAME] =
                "الاسم الكامل يجب أن يكون بين حرفين و100 حرف."
        }

        val trimmedAdminId = request.administrationId.trim()
        if (!EmployeeIdAuthMapper.isValidAdministrationBinding(UserRole.SUPERVISOR, trimmedAdminId)) {
            errors[UserCreationFieldError.INVALID_ADMINISTRATION_ID] =
                "يرجى اختيار إدارة تعليمية صالحة للموجه."
        } else if (validActiveAdministrationIds != null && trimmedAdminId !in validActiveAdministrationIds) {
            errors[UserCreationFieldError.INVALID_ADMINISTRATION_ID] =
                "الإدارة التعليمية المحددة غير نشطة أو غير مسجلة."
        }

        val trimmedSpec = request.specialization?.trim()?.ifEmpty { null }
        if (trimmedSpec != null && trimmedSpec.length > MAX_SPECIALIZATION_LENGTH) {
            errors[UserCreationFieldError.INVALID_SPECIALIZATION] =
                "التخصص يجب ألا يتجاوز $MAX_SPECIALIZATION_LENGTH حرفًا."
        }

        val trimmedPhone = request.phone?.trim()?.ifEmpty { null }
        if (trimmedPhone != null) {
            val digitCount = trimmedPhone.count { it.isDigit() }
            if (trimmedPhone.length > MAX_PHONE_LENGTH ||
                !PHONE_ALLOWED_REGEX.matches(trimmedPhone) ||
                digitCount < 6
            ) {
                errors[UserCreationFieldError.INVALID_PHONE] =
                    "رقم الهاتف غير صالح (من 6 إلى $MAX_PHONE_LENGTH رقمًا/رمز اتصال)."
            }
        }

        val password = request.initialPassword
        if (password.isBlank()) {
            errors[UserCreationFieldError.INVALID_PASSWORD] =
                "يرجى إدخال كلمة المرور الأولية."
        } else if (password.length < MIN_PASSWORD_LENGTH) {
            errors[UserCreationFieldError.INVALID_PASSWORD] =
                "كلمة المرور الأولية يجب أن تكون $MIN_PASSWORD_LENGTH أحرف على الأقل."
        } else if (password.length > MAX_PASSWORD_LENGTH) {
            errors[UserCreationFieldError.INVALID_PASSWORD] =
                "كلمة المرور الأولية طويلة جدًا (الحد الأقصى $MAX_PASSWORD_LENGTH حرفًا)."
        }

        if (errors.isNotEmpty()) {
            return UserCreationValidationResult.Invalid(
                fieldErrors = errors,
                message = errors.values.first()
            )
        }

        val internalEmail = EmployeeIdAuthMapper.deriveInternalEmail(normalizedEmployeeId)
        return UserCreationValidationResult.Valid(
            ValidatedSupervisorInput(
                employeeId = normalizedEmployeeId,
                internalEmail = internalEmail,
                fullName = trimmedFullName,
                role = UserRole.SUPERVISOR,
                administrationId = trimmedAdminId,
                specialization = trimmedSpec,
                phone = trimmedPhone,
                initialPassword = password,
                isActive = UserAccountCreationPolicy.NEW_SUPERVISOR_IS_ACTIVE,
                isApproved = UserAccountCreationPolicy.NEW_SUPERVISOR_IS_APPROVED
            )
        )
    }
}
