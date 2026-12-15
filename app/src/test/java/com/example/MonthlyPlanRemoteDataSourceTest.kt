package com.example

import com.example.data.remote.MonthlyPlanRemoteDataSource
import com.example.data.remote.PlanAssignmentRemoteDataSource
import com.example.data.remote.PlanFirestoreGateway
import com.example.data.remote.PlanHistoryRemoteDataSource
import com.example.data.remote.PlanRemoteConflictException
import com.example.data.remote.PlanRemoteNetworkException
import com.example.data.remote.PlanRemotePermissionException
import com.example.data.remote.PlanRemoteValidationException
import com.example.data.remote.PlanTransactionScope
import com.example.data.remote.RawAdministrationReference
import com.example.data.remote.RawMonthlyPlanDocument
import com.example.data.remote.RawPlanAssignmentDocument
import com.example.data.remote.RawPlanHistoryDocument
import com.example.data.remote.RawSchoolReference
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.PlanHistory
import com.example.domain.model.UserRole
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.security.PlanValidationError
import com.example.security.RemoteUserSnapshotData
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Date

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MonthlyPlanRemoteDataSourceTest {

    private data class QueryCall(
        val collection: String,
        val planId: String? = null,
        val administrationId: String? = null,
        val supervisorId: String? = null
    )

    private class FakePlanFirestoreGateway : PlanFirestoreGateway {
        val users = mutableMapOf<String, RemoteUserSnapshotData>()
        val administrations = mutableMapOf<String, RawAdministrationReference>()
        val schools = mutableMapOf<String, RawSchoolReference>()
        val plans = linkedMapOf<String, RawMonthlyPlanDocument>()
        val assignments = linkedMapOf<String, RawPlanAssignmentDocument>()
        val histories = linkedMapOf<String, RawPlanHistoryDocument>()

        val recordedQueries = mutableListOf<QueryCall>()
        val capturedPlanPayloads = mutableListOf<Map<String, Any>>()
        val capturedAssignmentPayloads = mutableListOf<Map<String, Any>>()
        val capturedHistoryPayloads = mutableListOf<Map<String, Any>>()

        var callerProfileError: Throwable? = null
        var listPlansError: Throwable? = null
        var listAssignmentsError: Throwable? = null
        var listHistoryError: Throwable? = null
        var transactionError: Throwable? = null
        var serverClockMillis: Long = 1_785_000_000_000L

        override suspend fun getCallerProfileDocument(employeeId: String): RemoteUserSnapshotData {
            callerProfileError?.let { throw it }
            return users[employeeId] ?: RemoteUserSnapshotData(
                exists = false,
                uid = null,
                employeeId = null,
                fullName = null,
                roleRaw = null,
                administrationId = null,
                specialization = null,
                phone = null,
                internalEmail = null,
                isActive = null,
                isApproved = null,
                rawCreatedAt = null
            )
        }

        override suspend fun getMonthlyPlanDocument(planId: String): RawMonthlyPlanDocument? {
            recordedQueries += QueryCall(collection = "monthly_plans_get", planId = planId)
            listPlansError?.let { throw it }
            return plans[planId]
        }

        override suspend fun listMonthlyPlanDocuments(
            administrationId: String?,
            supervisorId: String?
        ): List<RawMonthlyPlanDocument> {
            recordedQueries += QueryCall(
                collection = "monthly_plans",
                administrationId = administrationId,
                supervisorId = supervisorId
            )
            listPlansError?.let { throw it }
            return plans.values.filter { doc ->
                (administrationId == null || doc.administrationId == administrationId) &&
                    (supervisorId == null || doc.supervisorId == supervisorId)
            }
        }

        override suspend fun getPlanAssignmentDocument(assignmentId: String): RawPlanAssignmentDocument? {
            listAssignmentsError?.let { throw it }
            return assignments[assignmentId]
        }

        override suspend fun listPlanAssignmentDocuments(
            planId: String?,
            administrationId: String?,
            supervisorId: String?
        ): List<RawPlanAssignmentDocument> {
            recordedQueries += QueryCall(
                collection = "plan_assignments",
                planId = planId,
                administrationId = administrationId,
                supervisorId = supervisorId
            )
            listAssignmentsError?.let { throw it }
            return assignments.values.filter { doc ->
                (planId == null || doc.planId == planId) &&
                    (administrationId == null || doc.administrationId == administrationId) &&
                    (supervisorId == null || doc.supervisorId == supervisorId)
            }
        }

        override suspend fun listPlanHistoryDocuments(
            planId: String?,
            administrationId: String?
        ): List<RawPlanHistoryDocument> {
            recordedQueries += QueryCall(
                collection = "plan_history",
                planId = planId,
                administrationId = administrationId
            )
            listHistoryError?.let { throw it }
            return histories.values.filter { doc ->
                (planId == null || doc.planId == planId) &&
                    (administrationId == null || doc.administrationId == administrationId)
            }
        }

        override suspend fun <T> runTransaction(block: (PlanTransactionScope) -> T): T {
            transactionError?.let { throw it }

            val stagedPlans = LinkedHashMap(plans)
            val stagedAssignments = LinkedHashMap(assignments)
            val stagedHistories = LinkedHashMap(histories)
            val stagedPlanPayloads = mutableListOf<Map<String, Any>>()
            val stagedAssignmentPayloads = mutableListOf<Map<String, Any>>()
            val stagedHistoryPayloads = mutableListOf<Map<String, Any>>()

            val scope = object : PlanTransactionScope {
                override fun getMonthlyPlan(planId: String): RawMonthlyPlanDocument? = stagedPlans[planId]
                override fun getPlanAssignment(assignmentId: String): RawPlanAssignmentDocument? = stagedAssignments[assignmentId]
                override fun getPlanHistory(historyId: String): RawPlanHistoryDocument? = stagedHistories[historyId]

                override fun getAdministration(administrationId: String): RawAdministrationReference {
                    return administrations[administrationId] ?: RawAdministrationReference(false, null, null)
                }

                override fun getUser(employeeId: String): RemoteUserSnapshotData {
                    return users[employeeId] ?: RemoteUserSnapshotData(
                        exists = false,
                        uid = null,
                        employeeId = null,
                        fullName = null,
                        roleRaw = null,
                        administrationId = null,
                        specialization = null,
                        phone = null,
                        internalEmail = null,
                        isActive = null,
                        isApproved = null,
                        rawCreatedAt = null
                    )
                }

                override fun getSchool(schoolId: String): RawSchoolReference {
                    return schools[schoolId] ?: RawSchoolReference(false, null, null, null)
                }

                override fun setMonthlyPlan(planId: String, data: Map<String, Any>) {
                    stagedPlanPayloads += LinkedHashMap(data)
                    val resolvedCreatedAt = resolveTimestamp(data["createdAt"])
                    val resolvedUpdatedAt = resolveTimestamp(data["updatedAt"])
                    stagedPlans[planId] = RawMonthlyPlanDocument(
                        documentId = planId,
                        planId = data["planId"] as? String,
                        monthRaw = data["month"],
                        yearRaw = data["year"],
                        administrationId = data["administrationId"] as? String,
                        supervisorId = data["supervisorId"] as? String,
                        status = data["status"] as? String,
                        versionRaw = data["version"],
                        hasAdminNotesField = data.containsKey("adminNotes"),
                        adminNotesRaw = data["adminNotes"],
                        createdBy = data["createdBy"] as? String,
                        rawCreatedAt = resolvedCreatedAt,
                        rawUpdatedAt = resolvedUpdatedAt
                    )
                }

                override fun updateMonthlyPlan(planId: String, data: Map<String, Any>) {
                    stagedPlanPayloads += LinkedHashMap(data)
                    val prev = stagedPlans[planId] ?: error("Missing plan $planId")
                    val resolvedUpdatedAt = resolveTimestamp(data["updatedAt"])
                    val deletesNotes = data["adminNotes"] == FieldValue.delete()
                    val hasNotes = if (deletesNotes) false else if (data.containsKey("adminNotes")) true else prev.hasAdminNotesField
                    val notesVal = if (deletesNotes) null else if (data.containsKey("adminNotes")) data["adminNotes"] else prev.adminNotesRaw
                    stagedPlans[planId] = prev.copy(
                        monthRaw = data["month"] ?: prev.monthRaw,
                        yearRaw = data["year"] ?: prev.yearRaw,
                        supervisorId = (data["supervisorId"] as? String) ?: prev.supervisorId,
                        status = (data["status"] as? String) ?: prev.status,
                        versionRaw = data["version"] ?: prev.versionRaw,
                        hasAdminNotesField = hasNotes,
                        adminNotesRaw = notesVal,
                        rawUpdatedAt = resolvedUpdatedAt
                    )
                }

                override fun setPlanAssignment(assignmentId: String, data: Map<String, Any>) {
                    stagedAssignmentPayloads += LinkedHashMap(data)
                    stagedAssignments[assignmentId] = RawPlanAssignmentDocument(
                        documentId = assignmentId,
                        assignmentId = data["assignmentId"] as? String,
                        planId = data["planId"] as? String,
                        administrationId = data["administrationId"] as? String,
                        supervisorId = data["supervisorId"] as? String,
                        schoolId = data["schoolId"] as? String,
                        targetDateRaw = data["targetDate"],
                        status = data["status"] as? String,
                        versionRaw = data["version"],
                        hasCompletedVisitIdField = data.containsKey("completedVisitId"),
                        completedVisitIdRaw = data["completedVisitId"],
                        rawUpdatedAt = resolveTimestamp(data["updatedAt"])
                    )
                }

                override fun updatePlanAssignment(assignmentId: String, data: Map<String, Any>) {
                    stagedAssignmentPayloads += LinkedHashMap(data)
                    val prev = stagedAssignments[assignmentId] ?: error("Missing assignment $assignmentId")
                    stagedAssignments[assignmentId] = prev.copy(
                        schoolId = (data["schoolId"] as? String) ?: prev.schoolId,
                        supervisorId = (data["supervisorId"] as? String) ?: prev.supervisorId,
                        targetDateRaw = data["targetDate"] ?: prev.targetDateRaw,
                        status = (data["status"] as? String) ?: prev.status,
                        versionRaw = data["version"] ?: prev.versionRaw,
                        rawUpdatedAt = resolveTimestamp(data["updatedAt"])
                    )
                }

                override fun setPlanHistory(historyId: String, data: Map<String, Any>) {
                    stagedHistoryPayloads += LinkedHashMap(data)
                    stagedHistories[historyId] = RawPlanHistoryDocument(
                        documentId = historyId,
                        historyId = data["historyId"] as? String,
                        planId = data["planId"] as? String,
                        administrationId = data["administrationId"] as? String,
                        action = data["action"] as? String,
                        performedBy = data["performedBy"] as? String,
                        details = data["details"] as? String,
                        rawCreatedAt = resolveTimestamp(data["createdAt"])
                    )
                }

                private fun resolveTimestamp(raw: Any?): Any? {
                    return if (raw == FieldValue.serverTimestamp()) {
                        serverClockMillis += 1000L
                        Timestamp(Date(serverClockMillis))
                    } else {
                        raw
                    }
                }
            }

            // Only commit staged changes if block succeeds without throwing
            val result = block(scope)
            plans.clear()
            plans.putAll(stagedPlans)
            assignments.clear()
            assignments.putAll(stagedAssignments)
            histories.clear()
            histories.putAll(stagedHistories)
            capturedPlanPayloads += stagedPlanPayloads
            capturedAssignmentPayloads += stagedAssignmentPayloads
            capturedHistoryPayloads += stagedHistoryPayloads
            return result
        }
    }

    private lateinit var gateway: FakePlanFirestoreGateway
    private var sessionSnapshot: AuthSessionSnapshot =
        AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.UNAUTHENTICATED)

    private val authSessionProvider = object : AuthSessionProvider {
        override fun getCurrentSession(): AuthenticatedAuthSession? =
            (sessionSnapshot as? AuthSessionSnapshot.Authenticated)?.session

        override fun getSessionSnapshot(): AuthSessionSnapshot = sessionSnapshot
    }

    private lateinit var planRemote: MonthlyPlanRemoteDataSource
    private lateinit var assignmentRemote: PlanAssignmentRemoteDataSource
    private lateinit var historyRemote: PlanHistoryRemoteDataSource

    private val tsBase = Timestamp(Date(1_780_000_000_000L))

    @Before
    fun setUp() {
        gateway = FakePlanFirestoreGateway()
        planRemote = MonthlyPlanRemoteDataSource(gateway, authSessionProvider)
        assignmentRemote = PlanAssignmentRemoteDataSource(gateway, authSessionProvider)
        historyRemote = PlanHistoryRemoteDataSource(gateway, authSessionProvider)

        // Seed verified staff profiles and administrations/schools
        seedUser("gen01", "uid_gen01", "المدير العام", UserRole.GENERAL_ADMIN, "ALL")
        seedUser("mgreast", "uid_mgreast", "مدير شرق", UserRole.ADMINISTRATION_MANAGER, "admin_east")
        seedUser("mgrwest", "uid_mgrwest", "مدير غرب", UserRole.ADMINISTRATION_MANAGER, "admin_west")
        seedUser("supeast1", "uid_supeast1", "موجه شرق 1", UserRole.SUPERVISOR, "admin_east")
        seedUser("supeast2", "uid_supeast2", "موجه شرق 2", UserRole.SUPERVISOR, "admin_east")
        seedUser("supwest1", "uid_supwest1", "موجه غرب 1", UserRole.SUPERVISOR, "admin_west")
        seedUser("supinactive", "uid_supinactive", "موجه معطل", UserRole.SUPERVISOR, "admin_east", isActive = false)
        seedUser("supunapproved", "uid_supunapproved", "موجه غير معتمد", UserRole.SUPERVISOR, "admin_east", isApproved = false)

        gateway.administrations["admin_east"] = RawAdministrationReference(true, "admin_east", true)
        gateway.administrations["admin_west"] = RawAdministrationReference(true, "admin_west", true)
        gateway.administrations["admin_disabled"] = RawAdministrationReference(true, "admin_disabled", false)

        gateway.schools["sch_east_1"] = RawSchoolReference(true, "sch_east_1", "admin_east", true)
        gateway.schools["sch_east_2"] = RawSchoolReference(true, "sch_east_2", "admin_east", true)
        gateway.schools["sch_east_inactive"] = RawSchoolReference(true, "sch_east_inactive", "admin_east", false)
        gateway.schools["sch_west_1"] = RawSchoolReference(true, "sch_west_1", "admin_west", true)
    }

    private fun seedUser(
        employeeId: String,
        uid: String,
        fullName: String,
        role: UserRole,
        adminId: String,
        isActive: Boolean = true,
        isApproved: Boolean = true
    ) {
        gateway.users[employeeId] = RemoteUserSnapshotData(
            exists = true,
            uid = uid,
            employeeId = employeeId,
            fullName = fullName,
            roleRaw = role.name,
            administrationId = adminId,
            specialization = null,
            phone = null,
            internalEmail = "emp.$employeeId@system.internal",
            isActive = isActive,
            isApproved = isApproved,
            rawCreatedAt = tsBase
        )
    }

    private fun signInAs(employeeId: String, uid: String, epoch: Long = 10L) {
        sessionSnapshot = AuthSessionSnapshot.Authenticated(
            AuthenticatedAuthSession(
                uid = uid,
                email = "emp.$employeeId@system.internal",
                sessionEpoch = epoch
            )
        )
    }

    private fun seedExistingPlan(
        planId: String,
        adminId: String,
        supervisorId: String,
        month: Int = 5,
        year: Int = 2026,
        status: String = MonthlyPlanStatus.APPROVED,
        version: Int = 1,
        adminNotes: String? = null
    ) {
        gateway.plans[planId] = RawMonthlyPlanDocument(
            documentId = planId,
            planId = planId,
            monthRaw = month.toLong(),
            yearRaw = year.toLong(),
            administrationId = adminId,
            supervisorId = supervisorId,
            status = status,
            versionRaw = version.toLong(),
            hasAdminNotesField = adminNotes != null,
            adminNotesRaw = adminNotes,
            createdBy = if (adminId == "admin_east") "mgreast" else "mgrwest",
            rawCreatedAt = tsBase,
            rawUpdatedAt = tsBase
        )
    }

    private fun seedExistingAssignment(
        assignmentId: String,
        planId: String,
        adminId: String,
        supervisorId: String,
        schoolId: String,
        targetDate: Long = 1_781_000_000_000L,
        status: String = PlanAssignmentStatus.UPCOMING,
        version: Int = 1,
        completedVisitId: String? = null
    ) {
        gateway.assignments[assignmentId] = RawPlanAssignmentDocument(
            documentId = assignmentId,
            assignmentId = assignmentId,
            planId = planId,
            administrationId = adminId,
            supervisorId = supervisorId,
            schoolId = schoolId,
            targetDateRaw = targetDate,
            status = status,
            versionRaw = version.toLong(),
            hasCompletedVisitIdField = completedVisitId != null,
            completedVisitIdRaw = completedVisitId,
            rawUpdatedAt = tsBase
        )
    }

    private fun seedExistingHistory(
        historyId: String,
        planId: String,
        adminId: String,
        action: String = "PLAN_CREATED",
        performedBy: String = "mgreast",
        details: String = "سجل"
    ) {
        gateway.histories[historyId] = RawPlanHistoryDocument(
            documentId = historyId,
            historyId = historyId,
            planId = planId,
            administrationId = adminId,
            action = action,
            performedBy = performedBy,
            details = details,
            rawCreatedAt = tsBase
        )
    }

    @Test
    fun mappingDocuments_toDomainModels_succeedsForValidPlansAssignmentsAndHistory() = runBlocking {
        signInAs("gen01", "uid_gen01")
        seedExistingPlan("plan_e1", "admin_east", "supeast1", month = 6, year = 2026, version = 2, adminNotes = "خطة شهر يونيو")
        seedExistingAssignment(
            assignmentId = "as_e1",
            planId = "plan_e1",
            adminId = "admin_east",
            supervisorId = "supeast1",
            schoolId = "sch_east_1",
            status = PlanAssignmentStatus.COMPLETED,
            version = 3,
            completedVisitId = "visit_101"
        )
        seedExistingHistory("hist_e1", "plan_e1", "admin_east", action = "PLAN_APPROVED", performedBy = "gen01", details = "اعتماد الخطة")

        val plans = planRemote.fetchMonthlyPlans().getOrThrow()
        assertEquals(1, plans.size)
        val p = plans.first()
        assertEquals("plan_e1", p.planId)
        assertEquals(6, p.month)
        assertEquals(2026, p.year)
        assertEquals("admin_east", p.administrationId)
        assertEquals("supeast1", p.supervisorId)
        assertEquals(MonthlyPlanStatus.APPROVED, p.status)
        assertEquals(2, p.version)
        assertEquals("خطة شهر يونيو", p.adminNotes)
        assertEquals("mgreast", p.createdBy)
        assertEquals(1_780_000_000_000L, p.createdAt)
        assertEquals(1_780_000_000_000L, p.updatedAt)
        assertTrue(p.hasCompleteFirestoreFields)

        val assignments = assignmentRemote.fetchAssignments().getOrThrow()
        assertEquals(1, assignments.size)
        val a = assignments.first()
        assertEquals("as_e1", a.assignmentId)
        assertEquals("plan_e1", a.planId)
        assertEquals("admin_east", a.administrationId)
        assertEquals("supeast1", a.supervisorId)
        assertEquals("sch_east_1", a.schoolId)
        assertEquals(1_781_000_000_000L, a.targetDate)
        assertEquals(PlanAssignmentStatus.COMPLETED, a.status)
        assertEquals(3, a.version)
        assertEquals("visit_101", a.completedVisitId)
        assertEquals(1_780_000_000_000L, a.updatedAt)
        assertTrue(a.hasCompleteFirestoreFields)

        val histories = historyRemote.fetchPlanHistory().getOrThrow()
        assertEquals(1, histories.size)
        val h = histories.first()
        assertEquals("hist_e1", h.historyId)
        assertEquals("plan_e1", h.planId)
        assertEquals("admin_east", h.administrationId)
        assertEquals("PLAN_APPROVED", h.action)
        assertEquals("gen01", h.performedBy)
        assertEquals("اعتماد الخطة", h.details)
        assertEquals(1_780_000_000_000L, h.createdAt)
    }

    @Test
    fun optionalFieldsAndTimestamps_handledAccuratelyAcrossTimestampDateAndNumber() = runBlocking {
        signInAs("mgreast", "uid_mgreast")

        // Plan without adminNotes and with Date / Long timestamps
        gateway.plans["plan_ts_mix"] = RawMonthlyPlanDocument(
            documentId = "plan_ts_mix",
            planId = "plan_ts_mix",
            monthRaw = 7L,
            yearRaw = 2026L,
            administrationId = "admin_east",
            supervisorId = "supeast1",
            status = MonthlyPlanStatus.DRAFT,
            versionRaw = 1L,
            hasAdminNotesField = false,
            adminNotesRaw = null,
            createdBy = "mgreast",
            rawCreatedAt = Date(1_782_000_000_000L),
            rawUpdatedAt = 1_782_000_500_000L
        )
        // Assignment without completedVisitId
        gateway.assignments["as_no_visit"] = RawPlanAssignmentDocument(
            documentId = "as_no_visit",
            assignmentId = "as_no_visit",
            planId = "plan_ts_mix",
            administrationId = "admin_east",
            supervisorId = "supeast1",
            schoolId = "sch_east_1",
            targetDateRaw = 1_782_100_000_000L,
            status = PlanAssignmentStatus.DUE_TODAY,
            versionRaw = 1L,
            hasCompletedVisitIdField = false,
            completedVisitIdRaw = null,
            rawUpdatedAt = Timestamp(Date(1_782_000_900_000L))
        )

        val loadedPlan = planRemote.fetchMonthlyPlanById("plan_ts_mix").getOrThrow()!!
        assertNull(loadedPlan.adminNotes)
        assertEquals(1_782_000_000_000L, loadedPlan.createdAt)
        assertEquals(1_782_000_500_000L, loadedPlan.updatedAt)

        val loadedAssign = assignmentRemote.fetchAssignments(planIdFilter = "plan_ts_mix").getOrThrow().single()
        assertNull(loadedAssign.completedVisitId)
        assertEquals(1_782_000_900_000L, loadedAssign.updatedAt)

        // Creating a plan with adminNotes = null omits adminNotes key (matches rules) and writes serverTimestamp
        val newPlanNoNotes = MonthlyPlan(
            planId = "plan_new_no_notes",
            month = 8,
            year = 2026,
            administrationId = "admin_east",
            supervisorId = "supeast2",
            status = MonthlyPlanStatus.DRAFT,
            version = 1,
            adminNotes = null,
            createdBy = "mgreast",
            createdAt = 1_783_000_000_000L,
            updatedAt = 1_783_000_000_000L
        )
        assertTrue(planRemote.createMonthlyPlan(newPlanNoNotes, historyId = "h_nonotes").isSuccess)
        val createPayload = gateway.capturedPlanPayloads.last()
        assertFalse(createPayload.containsKey("adminNotes"))
        assertEquals(FieldValue.serverTimestamp(), createPayload["createdAt"])
        assertEquals(FieldValue.serverTimestamp(), createPayload["updatedAt"])

        // Adding notes then clearing them sends FieldValue.delete() (never null)
        val withNotes = newPlanNoNotes.copy(version = 1, adminNotes = "ملاحظة مؤقتة")
        assertTrue(planRemote.updateMonthlyPlan(withNotes, expectedVersion = 1, historyId = "h_addnote").isSuccess)
        val clearedNotes = withNotes.copy(version = 2, adminNotes = null)
        assertTrue(planRemote.updateMonthlyPlan(clearedNotes, expectedVersion = 2, historyId = "h_clearnote").isSuccess)
        val clearPayload = gateway.capturedPlanPayloads.last()
        assertEquals(FieldValue.delete(), clearPayload["adminNotes"])
        assertNull(planRemote.fetchMonthlyPlanById("plan_new_no_notes").getOrThrow()!!.adminNotes)
    }

    @Test
    fun generalAdmin_readsPlansAssignmentsAndHistoryAcrossAndFilteredByAdministrations() = runBlocking {
        signInAs("gen01", "uid_gen01")
        seedExistingPlan("plan_e", "admin_east", "supeast1")
        seedExistingPlan("plan_w", "admin_west", "supwest1")
        seedExistingAssignment("as_e", "plan_e", "admin_east", "supeast1", "sch_east_1")
        seedExistingAssignment("as_w", "plan_w", "admin_west", "supwest1", "sch_west_1")
        seedExistingHistory("h_e", "plan_e", "admin_east")
        seedExistingHistory("h_w", "plan_w", "admin_west", performedBy = "mgrwest")

        assertEquals(setOf("plan_e", "plan_w"), planRemote.fetchMonthlyPlans().getOrThrow().map { it.planId }.toSet())
        assertEquals(listOf("plan_w"), planRemote.fetchMonthlyPlans(administrationIdFilter = "admin_west").getOrThrow().map { it.planId })

        assertEquals(setOf("as_e", "as_w"), assignmentRemote.fetchAssignments().getOrThrow().map { it.assignmentId }.toSet())
        assertEquals(listOf("as_e"), assignmentRemote.fetchAssignments(administrationIdFilter = "admin_east").getOrThrow().map { it.assignmentId })

        assertEquals(setOf("h_e", "h_w"), historyRemote.fetchPlanHistory().getOrThrow().map { it.historyId }.toSet())
        assertEquals(listOf("h_w"), historyRemote.fetchPlanHistory(administrationIdFilter = "admin_west").getOrThrow().map { it.historyId })
    }

    @Test
    fun administrationManager_scopedToOwnAdministrationForReadsAndWrites() = runBlocking {
        signInAs("mgreast", "uid_mgreast")
        seedExistingPlan("plan_e1", "admin_east", "supeast1")
        seedExistingPlan("plan_w1", "admin_west", "supwest1")
        seedExistingAssignment("as_e1", "plan_e1", "admin_east", "supeast1", "sch_east_1")
        seedExistingAssignment("as_w1", "plan_w1", "admin_west", "supwest1", "sch_west_1")
        seedExistingHistory("h_e1", "plan_e1", "admin_east")
        seedExistingHistory("h_w1", "plan_w1", "admin_west", performedBy = "mgrwest")

        gateway.recordedQueries.clear()
        val plans = planRemote.fetchMonthlyPlans().getOrThrow()
        assertEquals(listOf("plan_e1"), plans.map { it.planId })
        assertTrue(gateway.recordedQueries.any { it.collection == "monthly_plans" && it.administrationId == "admin_east" })

        val assignments = assignmentRemote.fetchAssignments(planIdFilter = "plan_e1").getOrThrow()
        assertEquals(listOf("as_e1"), assignments.map { it.assignmentId })
        assertTrue(gateway.recordedQueries.any { it.collection == "plan_assignments" && it.administrationId == "admin_east" && it.planId == "plan_e1" })

        val histories = historyRemote.fetchPlanHistory().getOrThrow()
        assertEquals(listOf("h_e1"), histories.map { it.historyId })
        assertTrue(gateway.recordedQueries.any { it.collection == "plan_history" && it.administrationId == "admin_east" })

        // Cross-administration reads & writes rejected
        assertTrue(planRemote.fetchMonthlyPlans(administrationIdFilter = "admin_west").exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(planRemote.fetchMonthlyPlanById("plan_w1").exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(assignmentRemote.fetchAssignments(administrationIdFilter = "admin_west").exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(historyRemote.fetchPlanHistory(administrationIdFilter = "admin_west").exceptionOrNull() is PlanRemotePermissionException)

        val crossAdminPlan = MonthlyPlan(
            planId = "plan_cross_west",
            month = 9,
            year = 2026,
            administrationId = "admin_west",
            supervisorId = "supwest1",
            status = MonthlyPlanStatus.DRAFT,
            version = 1,
            adminNotes = null,
            createdBy = "mgreast",
            createdAt = 1_785_000_000_000L,
            updatedAt = 1_785_000_000_000L
        )
        assertTrue(planRemote.createMonthlyPlan(crossAdminPlan).exceptionOrNull() is PlanRemotePermissionException)
        assertNull(gateway.plans["plan_cross_west"])
    }

    @Test
    fun supervisor_scopedToOwnAdminAndEmployeeId_cannotReadHistoryOrPerformAnyWrites() = runBlocking {
        signInAs("supeast1", "uid_supeast1")
        seedExistingPlan("plan_e1", "admin_east", "supeast1")
        seedExistingPlan("plan_e2", "admin_east", "supeast2")
        seedExistingPlan("plan_w1", "admin_west", "supwest1")
        seedExistingAssignment("as_e1", "plan_e1", "admin_east", "supeast1", "sch_east_1")
        seedExistingAssignment("as_e2", "plan_e2", "admin_east", "supeast2", "sch_east_2")
        seedExistingHistory("h_e1", "plan_e1", "admin_east")

        gateway.recordedQueries.clear()
        val myPlans = planRemote.fetchMonthlyPlans().getOrThrow()
        assertEquals(listOf("plan_e1"), myPlans.map { it.planId })
        assertTrue(
            gateway.recordedQueries.any {
                it.collection == "monthly_plans" &&
                    it.administrationId == "admin_east" &&
                    it.supervisorId == "supeast1"
            }
        )

        val myAssignments = assignmentRemote.fetchAssignments().getOrThrow()
        assertEquals(listOf("as_e1"), myAssignments.map { it.assignmentId })
        assertTrue(
            gateway.recordedQueries.any {
                it.collection == "plan_assignments" &&
                    it.administrationId == "admin_east" &&
                    it.supervisorId == "supeast1"
            }
        )

        // Supervisor blocked from requesting another supervisor or administration
        assertTrue(planRemote.fetchMonthlyPlans(supervisorIdFilter = "supeast2").exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(assignmentRemote.fetchAssignments(administrationIdFilter = "admin_west").exceptionOrNull() is PlanRemotePermissionException)
        assertNull(planRemote.fetchMonthlyPlanById("plan_e2").getOrThrow())

        // Supervisor blocked from plan_history (per firestore.rules)
        assertTrue(historyRemote.fetchPlanHistory().exceptionOrNull() is PlanRemotePermissionException)

        // Supervisor blocked from all write operations
        val planAttempt = MonthlyPlan("p_sup", 7, 2026, "admin_east", "supeast1", MonthlyPlanStatus.DRAFT, 1, null, "supeast1", 10L, 10L)
        assertTrue(planRemote.createMonthlyPlan(planAttempt).exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(planRemote.updateMonthlyPlan(planAttempt, expectedVersion = 1).exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(planRemote.changeMonthlyPlanStatus("plan_e1", "admin_east", MonthlyPlanStatus.IN_PROGRESS, 1).exceptionOrNull() is PlanRemotePermissionException)

        val assignAttempt = PlanAssignment("a_sup", "plan_e1", "admin_east", "supeast1", "sch_east_1", 100L, PlanAssignmentStatus.UPCOMING, 1, null, 10L)
        assertTrue(assignmentRemote.createAssignment(assignAttempt).exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(assignmentRemote.updateAssignment(assignAttempt, expectedVersion = 1).exceptionOrNull() is PlanRemotePermissionException)

        val historyAttempt = PlanHistory("h_sup", "plan_e1", "admin_east", "NOTE", "supeast1", "test", 10L)
        assertTrue(historyRemote.recordPlanHistory(historyAttempt).exceptionOrNull() is PlanRemotePermissionException)
    }

    @Test
    fun unauthorizedAndInvalidRelationalWrites_areRejected() = runBlocking {
        signInAs("gen01", "uid_gen01")

        // 1. Inactive administration
        val planInactiveAdmin = MonthlyPlan("p_inact_admin", 5, 2026, "admin_disabled", "supeast1", MonthlyPlanStatus.DRAFT, 1, null, "gen01", 10L, 10L)
        assertTrue(planRemote.createMonthlyPlan(planInactiveAdmin).exceptionOrNull() is PlanRemoteValidationException)

        // 2. Inactive / unapproved / wrong-admin supervisor
        val planInactiveSup = MonthlyPlan("p_inact_sup", 5, 2026, "admin_east", "supinactive", MonthlyPlanStatus.DRAFT, 1, null, "gen01", 10L, 10L)
        assertTrue(planRemote.createMonthlyPlan(planInactiveSup).exceptionOrNull() is PlanRemoteValidationException)

        val planUnapprovedSup = MonthlyPlan("p_unapp_sup", 5, 2026, "admin_east", "supunapproved", MonthlyPlanStatus.DRAFT, 1, null, "gen01", 10L, 10L)
        assertTrue(planRemote.createMonthlyPlan(planUnapprovedSup).exceptionOrNull() is PlanRemoteValidationException)

        val planWrongAdminSup = MonthlyPlan("p_wrong_sup", 5, 2026, "admin_east", "supwest1", MonthlyPlanStatus.DRAFT, 1, null, "gen01", 10L, 10L)
        assertTrue(planRemote.createMonthlyPlan(planWrongAdminSup).exceptionOrNull() is PlanRemoteValidationException)

        // 3. Duplicate active plan for same supervisor/month/year
        seedExistingPlan("plan_dup_base", "admin_east", "supeast1", month = 10, year = 2026, status = MonthlyPlanStatus.DRAFT)
        val duplicatePlan = MonthlyPlan("plan_dup_second", 10, 2026, "admin_east", "supeast1", MonthlyPlanStatus.DRAFT, 1, null, "gen01", 10L, 10L)
        assertTrue(planRemote.createMonthlyPlan(duplicatePlan).exceptionOrNull() is PlanRemoteConflictException)

        // 4. Invalid status transition (COMPLETED plan cannot change status)
        seedExistingPlan("plan_done", "admin_east", "supeast2", month = 4, year = 2026, status = MonthlyPlanStatus.COMPLETED, version = 3)
        assertTrue(planRemote.changeMonthlyPlanStatus("plan_done", "admin_east", MonthlyPlanStatus.IN_PROGRESS, expectedVersion = 3).exceptionOrNull() is PlanRemoteValidationException)

        // 5. Assignment checks: inactive school, cross-admin school, mismatched plan supervisor, duplicate (plan, school, targetDate), direct COMPLETED
        val badSchoolAssign = PlanAssignment("as_bad_sch", "plan_dup_base", "admin_east", "supeast1", "sch_west_1", 1_790_000_000_000L, PlanAssignmentStatus.UPCOMING, 1, null, 10L)
        assertTrue(assignmentRemote.createAssignment(badSchoolAssign).exceptionOrNull() is PlanRemoteValidationException)

        val inactiveSchoolAssign = PlanAssignment("as_inact_sch", "plan_dup_base", "admin_east", "supeast1", "sch_east_inactive", 1_790_000_000_000L, PlanAssignmentStatus.UPCOMING, 1, null, 10L)
        assertTrue(assignmentRemote.createAssignment(inactiveSchoolAssign).exceptionOrNull() is PlanRemoteValidationException)

        val wrongSupAssign = PlanAssignment("as_wrong_sup", "plan_dup_base", "admin_east", "supeast2", "sch_east_1", 1_790_000_000_000L, PlanAssignmentStatus.UPCOMING, 1, null, 10L)
        assertTrue(assignmentRemote.createAssignment(wrongSupAssign).exceptionOrNull() is PlanRemoteValidationException)

        val directCompletedAssign = PlanAssignment("as_direct_comp", "plan_dup_base", "admin_east", "supeast1", "sch_east_1", 1_790_000_000_000L, PlanAssignmentStatus.COMPLETED, 1, "visit_x", 10L)
        val directCompEx = assignmentRemote.createAssignment(directCompletedAssign).exceptionOrNull() as PlanRemoteValidationException
        assertTrue(directCompEx.validationErrors.contains(PlanValidationError.DIRECT_COMPLETION_NOT_ALLOWED))

        // Duplicate (planId, schoolId, targetDate)
        seedExistingAssignment("as_orig", "plan_dup_base", "admin_east", "supeast1", "sch_east_1", targetDate = 1_790_000_000_000L)
        val dupAssign = PlanAssignment("as_dup_target", "plan_dup_base", "admin_east", "supeast1", "sch_east_1", 1_790_000_000_000L, PlanAssignmentStatus.UPCOMING, 1, null, 10L)
        assertTrue(assignmentRemote.createAssignment(dupAssign).exceptionOrNull() is PlanRemoteConflictException)

        // Modifying COMPLETED assignment is rejected
        seedExistingAssignment("as_completed", "plan_dup_base", "admin_east", "supeast1", "sch_east_2", targetDate = 1_790_100_000_000L, status = PlanAssignmentStatus.COMPLETED, version = 2, completedVisitId = "v1")
        val editCompleted = PlanAssignment("as_completed", "plan_dup_base", "admin_east", "supeast1", "sch_east_2", 1_790_200_000_000L, PlanAssignmentStatus.UPCOMING, 2, null, 10L)
        assertTrue(assignmentRemote.updateAssignment(editCompleted, expectedVersion = 2).exceptionOrNull() is PlanRemoteValidationException)
    }

    @Test
    fun optimisticConcurrency_enforcesVersionOnCreateUpdateAndRejectsStaleConflict() = runBlocking {
        signInAs("mgreast", "uid_mgreast")

        // Create rejects version != 1
        val badVersionPlan = MonthlyPlan("p_ver2", 5, 2026, "admin_east", "supeast1", MonthlyPlanStatus.DRAFT, 2, null, "mgreast", 10L, 10L)
        assertTrue(planRemote.createMonthlyPlan(badVersionPlan).exceptionOrNull() is PlanRemoteValidationException)

        // Valid create -> version = 1
        val validPlan = badVersionPlan.copy(version = 1)
        assertEquals(1, planRemote.createMonthlyPlan(validPlan, historyId = "h_v1").getOrThrow().version)

        // Manager A updates version 1 -> 2
        val updatedV2 = planRemote.changeMonthlyPlanStatus(
            planId = "p_ver2",
            expectedAdministrationId = "admin_east",
            targetStatus = MonthlyPlanStatus.PENDING_APPROVAL,
            expectedVersion = 1,
            historyId = "h_v2"
        ).getOrThrow()
        assertEquals(2, updatedV2.version)

        // Stale update with expectedVersion = 1 fails with conflict and does NOT overwrite v2
        val staleUpdate = planRemote.changeMonthlyPlanStatus(
            planId = "p_ver2",
            expectedAdministrationId = "admin_east",
            targetStatus = MonthlyPlanStatus.CANCELLED,
            expectedVersion = 1,
            historyId = "h_stale"
        )
        assertTrue(staleUpdate.exceptionOrNull() is PlanRemoteConflictException)
        val serverPlan = planRemote.fetchMonthlyPlanById("p_ver2").getOrThrow()!!
        assertEquals(2, serverPlan.version)
        assertEquals(MonthlyPlanStatus.PENDING_APPROVAL, serverPlan.status)
        assertNull(gateway.histories["h_stale"])

        // Assignment optimistic concurrency
        val assign1 = PlanAssignment("as_v1", "p_ver2", "admin_east", "supeast1", "sch_east_1", 1_786_000_000_000L, PlanAssignmentStatus.UPCOMING, 1, null, 10L)
        assertEquals(1, assignmentRemote.createAssignment(assign1, historyId = "ha_1").getOrThrow().version)

        val assign2 = assignmentRemote.updateAssignment(
            assign1.copy(status = PlanAssignmentStatus.DUE_TODAY),
            expectedVersion = 1,
            historyId = "ha_2"
        ).getOrThrow()
        assertEquals(2, assign2.version)

        val staleAssign = assignmentRemote.updateAssignment(
            assign1.copy(targetDate = 1_786_500_000_000L),
            expectedVersion = 1,
            historyId = "ha_stale"
        )
        assertTrue(staleAssign.exceptionOrNull() is PlanRemoteConflictException)
        assertEquals(2, (gateway.assignments["as_v1"]!!.versionRaw as Number).toInt())
        assertEquals(PlanAssignmentStatus.DUE_TODAY, gateway.assignments["as_v1"]!!.status)
        assertNull(gateway.histories["ha_stale"])
    }

    @Test
    fun planHistory_isRecordedAtomicallyWithMutationsAndRolledBackOnFailure() = runBlocking {
        signInAs("mgreast", "uid_mgreast")

        val plan = MonthlyPlan("p_atom", 11, 2026, "admin_east", "supeast1", MonthlyPlanStatus.DRAFT, 1, null, "mgreast", 10L, 10L)
        assertTrue(planRemote.createMonthlyPlan(plan, details = "إنشاء أولي", historyId = "hist_create_1").isSuccess)
        val createHist = gateway.histories["hist_create_1"]
        assertNotNull(createHist)
        assertEquals("PLAN_CREATED", createHist!!.action)
        assertEquals("mgreast", createHist.performedBy)

        // Failed update (e.g., invalid supervisor) MUST NOT write plan update OR plan_history
        val brokenUpdate = plan.copy(supervisorId = "supinactive", version = 1)
        assertTrue(planRemote.updateMonthlyPlan(brokenUpdate, expectedVersion = 1, historyId = "hist_fail_1").isFailure)
        assertNull(gateway.histories["hist_fail_1"])
        assertEquals(1, (gateway.plans["p_atom"]!!.versionRaw as Number).toInt())

        // Valid assignment create writes assignment + history atomically
        val assign = PlanAssignment("as_atom", "p_atom", "admin_east", "supeast1", "sch_east_1", 1_791_000_000_000L, PlanAssignmentStatus.UPCOMING, 1, null, 10L)
        assertTrue(assignmentRemote.createAssignment(assign, details = "تكليف مدرسة", historyId = "hist_as_1").isSuccess)
        assertNotNull(gateway.assignments["as_atom"])
        assertEquals("ASSIGNMENT_CREATED", gateway.histories["hist_as_1"]!!.action)

        // Failed assignment update (inactive school) rolls back both assignment & history
        val brokenAssignUpdate = assign.copy(schoolId = "sch_east_inactive")
        assertTrue(assignmentRemote.updateAssignment(brokenAssignUpdate, expectedVersion = 1, historyId = "hist_as_fail").isFailure)
        assertNull(gateway.histories["hist_as_fail"])
        assertEquals("sch_east_1", gateway.assignments["as_atom"]!!.schoolId)
    }

    @Test
    fun legacyIncompleteRecords_areRejectedOnWriteAndIgnoredOnReadWithoutFabrication() = runBlocking {
        signInAs("mgreast", "uid_mgreast")

        // Legacy MonthlyPlan missing createdBy / createdAt / updatedAt
        val legacyPlan = MonthlyPlan(
            planId = "plan_legacy_incomplete",
            month = 5,
            year = 2026,
            administrationId = "admin_east",
            supervisorId = "supeast1",
            status = MonthlyPlanStatus.APPROVED,
            version = 1,
            adminNotes = "خطة قديمة",
            createdBy = null,
            createdAt = null,
            updatedAt = null
        )
        assertFalse(legacyPlan.hasCompleteFirestoreFields)
        val createLegacyPlanRes = planRemote.createMonthlyPlan(legacyPlan)
        assertTrue(createLegacyPlanRes.exceptionOrNull() is PlanRemoteValidationException)
        assertEquals(
            listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD),
            (createLegacyPlanRes.exceptionOrNull() as PlanRemoteValidationException).validationErrors
        )
        val updateLegacyPlanRes = planRemote.updateMonthlyPlan(legacyPlan, expectedVersion = 1)
        assertTrue(updateLegacyPlanRes.exceptionOrNull() is PlanRemoteValidationException)

        // Legacy PlanAssignment missing administrationId / supervisorId / version / updatedAt
        val legacyAssignment = PlanAssignment(
            assignmentId = "as_legacy_incomplete",
            planId = "plan_legacy_incomplete",
            administrationId = null,
            supervisorId = null,
            schoolId = "sch_east_1",
            targetDate = 1_780_000_000_000L,
            status = PlanAssignmentStatus.UPCOMING,
            version = null,
            completedVisitId = null,
            updatedAt = null
        )
        assertFalse(legacyAssignment.hasCompleteFirestoreFields)
        assertTrue(assignmentRemote.createAssignment(legacyAssignment).exceptionOrNull() is PlanRemoteValidationException)
        assertTrue(assignmentRemote.updateAssignment(legacyAssignment, expectedVersion = 1).exceptionOrNull() is PlanRemoteValidationException)
        assertTrue(gateway.plans.isEmpty())
        assertTrue(gateway.assignments.isEmpty())

        // Malformed / incomplete cloud doc missing createdBy/createdAt is skipped on read (no dummy fallback)
        gateway.plans["plan_corrupted"] = RawMonthlyPlanDocument(
            documentId = "plan_corrupted",
            planId = "plan_corrupted",
            monthRaw = 5L,
            yearRaw = 2026L,
            administrationId = "admin_east",
            supervisorId = "supeast1",
            status = MonthlyPlanStatus.DRAFT,
            versionRaw = 1L,
            hasAdminNotesField = false,
            adminNotesRaw = null,
            createdBy = null,
            rawCreatedAt = null,
            rawUpdatedAt = null
        )
        gateway.assignments["as_corrupted"] = RawPlanAssignmentDocument(
            documentId = "as_corrupted",
            assignmentId = "as_corrupted",
            planId = "plan_corrupted",
            administrationId = "admin_east",
            supervisorId = null,
            schoolId = "sch_east_1",
            targetDateRaw = 1_780_000_000_000L,
            status = PlanAssignmentStatus.UPCOMING,
            versionRaw = null,
            hasCompletedVisitIdField = false,
            completedVisitIdRaw = null,
            rawUpdatedAt = null
        )
        assertTrue(planRemote.fetchMonthlyPlans().getOrThrow().isEmpty())
        assertTrue(assignmentRemote.fetchAssignments().getOrThrow().isEmpty())
    }

    @Test
    fun errorHandling_mapsPermissionsNetworkConflictsSanitizedAndRethrowsCancellation() = runBlocking {
        // Blocked / unauthenticated session
        sessionSnapshot = AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.PENDING_VERIFICATION)
        assertTrue(planRemote.fetchMonthlyPlans().exceptionOrNull() is PlanRemotePermissionException)

        signInAs("mgreast", "uid_mgreast")

        // PERMISSION_DENIED sanitized
        gateway.listPlansError = FirebaseFirestoreException(
            "PERMISSION_DENIED at /monthly_plans/secret_id uid_12345 emp.mgreast@system.internal",
            FirebaseFirestoreException.Code.PERMISSION_DENIED
        )
        val permEx = planRemote.fetchMonthlyPlans().exceptionOrNull()
        assertTrue(permEx is PlanRemotePermissionException)
        assertFalse(permEx!!.message!!.contains("secret_id"))
        assertFalse(permEx.message!!.contains("system.internal"))
        gateway.listPlansError = null

        // UNAVAILABLE & FirebaseNetworkException -> PlanRemoteNetworkException
        gateway.listAssignmentsError = FirebaseFirestoreException("UNAVAILABLE", FirebaseFirestoreException.Code.UNAVAILABLE)
        assertTrue(assignmentRemote.fetchAssignments().exceptionOrNull() is PlanRemoteNetworkException)
        gateway.listAssignmentsError = FirebaseNetworkException("No network")
        assertTrue(assignmentRemote.fetchAssignments().exceptionOrNull() is PlanRemoteNetworkException)
        gateway.listAssignmentsError = null

        // ABORTED transaction -> PlanRemoteConflictException
        seedExistingPlan("plan_tx_err", "admin_east", "supeast1")
        gateway.transactionError = FirebaseFirestoreException("ABORTED", FirebaseFirestoreException.Code.ABORTED)
        assertTrue(
            planRemote.changeMonthlyPlanStatus("plan_tx_err", "admin_east", MonthlyPlanStatus.IN_PROGRESS, expectedVersion = 1)
                .exceptionOrNull() is PlanRemoteConflictException
        )
        gateway.transactionError = null

        // CancellationException must NEVER be swallowed
        gateway.listHistoryError = CancellationException("Coroutine cancelled")
        var cancelledThrown = false
        try {
            historyRemote.fetchPlanHistory()
        } catch (_: CancellationException) {
            cancelledThrown = true
        }
        assertTrue(cancelledThrown)
    }
}
