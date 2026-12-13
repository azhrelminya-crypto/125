package com.example

import com.example.data.remote.OperationType
import com.example.data.remote.extractTargetCollection
import com.example.data.remote.handleFirestoreError
import com.example.data.remote.sanitizeErrorCode
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FirestoreErrorHandlerTest {

    @Test
    fun extractTargetCollection_stripsAllDocumentIdsAndSubpaths() {
        assertEquals("users", extractTargetCollection("users/supa001"))
        assertEquals("visits", extractTargetCollection("/visits/visit_12345/evidence"))
        assertEquals("schools", extractTargetCollection("schools/school_east_01"))
        assertEquals("visit_approvals", extractTargetCollection("/visit_approvals/visit_999"))
        assertEquals("unknown", extractTargetCollection(null))
        assertEquals("unknown", extractTargetCollection(""))
    }

    @Test
    fun sanitizeErrorCode_returnsStandardErrorName() {
        val customEx = IllegalStateException("Something failed with phone 01012345678 and id 99999")
        assertEquals("IllegalStateException", sanitizeErrorCode(customEx))
    }

    @Test
    fun handleFirestoreError_neverLogsOrOutputsPiiOrSensitiveData() {
        val sensitivePath = "users/emp_secret_99887766/sensitive_subdoc"
        val exceptionWithSensitiveData = RuntimeException(
            "Critical crash for UID uid_abcdef123456, email emp.hacker@system.internal, phone 01099887766"
        )

        val resultJsonString = handleFirestoreError(
            exception = exceptionWithSensitiveData,
            operationType = OperationType.GET,
            path = sensitivePath
        )

        val json = JSONObject(resultJsonString)

        // Must only contain safe fields
        assertTrue(json.has("code"))
        assertTrue(json.has("operationType"))
        assertTrue(json.has("collection"))
        assertTrue(json.has("authStatus"))

        // Assert strictly NO sensitive keys or values
        assertEquals("users", json.getString("collection"))
        assertEquals("RuntimeException", json.getString("code"))
        assertEquals("get", json.getString("operationType"))

        // Confirm absence of sensitive strings anywhere in the JSON output
        assertFalse(resultJsonString.contains("emp_secret_99887766"))
        assertFalse(resultJsonString.contains("sensitive_subdoc"))
        assertFalse(resultJsonString.contains("uid_abcdef123456"))
        assertFalse(resultJsonString.contains("emp.hacker@system.internal"))
        assertFalse(resultJsonString.contains("01099887766"))
    }
}
