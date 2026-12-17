package com.example.data.local

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Dao
internal interface UserDao {
    @Query("SELECT * FROM users WHERE employeeId = :employeeId")
    suspend fun getUser(employeeId: String): UserEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertUser(user: UserEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertUsers(users: List<UserEntity>)

    @Query("UPDATE users SET isActive = :isActive, isApproved = :isApproved WHERE employeeId = :employeeId")
    suspend fun updateVerificationFlags(employeeId: String, isActive: Boolean, isApproved: Boolean)

    @Query("SELECT * FROM users")
    fun getAllUsers(): Flow<List<UserEntity>>

    @Query("SELECT * FROM users WHERE administrationId = :administrationId")
    fun getUsersByAdministration(administrationId: String): Flow<List<UserEntity>>

    @Query("DELETE FROM users")
    suspend fun deleteAllUsers()

    @Query("DELETE FROM users WHERE role = 'SUPERVISOR' AND administrationId = :administrationId")
    suspend fun deleteSupervisorsByAdministration(administrationId: String)

    @Transaction
    suspend fun replaceAllUsers(users: List<UserEntity>) {
        deleteAllUsers()
        if (users.isNotEmpty()) {
            insertUsers(users)
        }
    }

    @Transaction
    suspend fun replaceSupervisorsForAdministration(administrationId: String, supervisors: List<UserEntity>) {
        deleteSupervisorsByAdministration(administrationId)
        if (supervisors.isNotEmpty()) {
            insertUsers(supervisors)
        }
    }
}

@Dao
interface SupervisionDao {
    @Query("SELECT * FROM visits ORDER BY visitDate DESC")
    fun getAllVisits(): Flow<List<VisitEntity>>

    @Query("SELECT * FROM visits WHERE visitId = :visitId LIMIT 1")
    suspend fun getVisitById(visitId: String): VisitEntity?

    @Query("SELECT * FROM visits WHERE syncStatus != 'SYNCED' ORDER BY COALESCE(createdAt, visitDate) ASC, visitId ASC")
    suspend fun getUnsyncedVisits(): List<VisitEntity>

    @Query("SELECT * FROM visits WHERE syncStatus != 'SYNCED' ORDER BY COALESCE(createdAt, visitDate) ASC, visitId ASC")
    fun observeUnsyncedVisits(): Flow<List<VisitEntity>>

    @Query("UPDATE visits SET syncStatus = :syncStatus WHERE visitId = :visitId")
    suspend fun updateVisitSyncStatus(visitId: String, syncStatus: String): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertVisit(visit: VisitEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSyncQueueAbort(item: SyncQueueEntity)

    @Transaction
    suspend fun insertVisitWithSyncQueue(visit: VisitEntity, queueItem: SyncQueueEntity) {
        insertVisit(visit)
        insertSyncQueueAbort(queueItem)
    }

    @Query("SELECT * FROM administrations")
    fun getAdministrations(): Flow<List<AdministrationEntity>>

    @Query("SELECT * FROM administrations WHERE administrationId = :administrationId LIMIT 1")
    suspend fun getAdministrationById(administrationId: String): AdministrationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAdministration(admin: AdministrationEntity)

    @Query("SELECT * FROM schools WHERE administrationId = :administrationId")
    fun getSchools(administrationId: String): Flow<List<SchoolEntity>>

    @Query("SELECT * FROM schools")
    fun getAllSchools(): Flow<List<SchoolEntity>>

    @Query("SELECT * FROM schools WHERE schoolId = :schoolId LIMIT 1")
    suspend fun getSchoolById(schoolId: String): SchoolEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSchool(school: SchoolEntity)

    @Query("SELECT * FROM monthly_plans WHERE administrationId = :administrationId")
    fun getMonthlyPlans(administrationId: String): Flow<List<MonthlyPlanEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMonthlyPlan(plan: MonthlyPlanEntity)

    @Query("SELECT * FROM sync_queue ORDER BY createdAt ASC, queueId ASC")
    suspend fun getSyncQueue(): List<SyncQueueEntity>

    @Query("SELECT * FROM sync_queue WHERE entityType = :entityType AND entityId = :entityId LIMIT 1")
    suspend fun getSyncQueueItemByEntity(entityType: String, entityId: String): SyncQueueEntity?

    @Query("SELECT * FROM sync_queue WHERE status != 'COMPLETED' ORDER BY createdAt ASC, queueId ASC")
    suspend fun getPendingSyncQueueItems(): List<SyncQueueEntity>

    @Query(
        """
        UPDATE sync_queue
        SET status = :status,
            retryCount = :retryCount,
            lastError = :lastError,
            lastAttemptAt = :lastAttemptAt
        WHERE queueId = :queueId
        """
    )
    suspend fun updateSyncQueueAttempt(
        queueId: String,
        status: String,
        retryCount: Int,
        lastError: String?,
        lastAttemptAt: Long?
    ): Int

    @Transaction
    suspend fun recordVisitSyncRetryState(
        visitId: String,
        visitSyncStatus: String,
        queueId: String,
        queueStatus: String,
        retryCount: Int,
        lastError: String?,
        lastAttemptAt: Long?
    ) {
        val updatedVisitRows = updateVisitSyncStatus(visitId = visitId, syncStatus = visitSyncStatus)
        if (updatedVisitRows <= 0) {
            throw IllegalStateException("Failed to update visit status for visitId: $visitId")
        }
        val updatedQueueRows = updateSyncQueueAttempt(
            queueId = queueId,
            status = queueStatus,
            retryCount = retryCount,
            lastError = lastError,
            lastAttemptAt = lastAttemptAt
        )
        if (updatedQueueRows <= 0) {
            throw IllegalStateException("Failed to update sync queue attempt for queueId: $queueId")
        }
    }

    @Transaction
    suspend fun markVisitSyncedAtomically(visitId: String, queueId: String) {
        val updatedVisit = updateVisitSyncStatus(visitId, "SYNCED")
        if (updatedVisit <= 0) {
            throw IllegalStateException("Failed to mark visit synced for visitId: $visitId")
        }
        deleteSyncQueueItem(queueId)
    }

    @Transaction
    suspend fun recordVisitSyncAttemptFailureAtomically(
        visitId: String,
        nextVisitSyncStatus: String,
        errorMessage: String,
        attemptAtMillis: Long,
        fallbackQueueItem: SyncQueueEntity
    ) {
        val updatedVisit = updateVisitSyncStatus(visitId, nextVisitSyncStatus)
        if (updatedVisit <= 0) {
            throw IllegalStateException("Failed to update visit status for visitId: $visitId")
        }
        val existingQueue = getSyncQueueItemByEntity("VISIT", visitId)
        if (existingQueue != null) {
            val updatedQueue = updateSyncQueueAttempt(
                queueId = existingQueue.queueId,
                status = "FAILED",
                retryCount = existingQueue.retryCount + 1,
                lastError = errorMessage,
                lastAttemptAt = attemptAtMillis
            )
            if (updatedQueue <= 0) {
                throw IllegalStateException("Failed to update sync queue attempt for queueId: ${existingQueue.queueId}")
            }
        } else {
            insertSyncQueue(
                fallbackQueueItem.copy(
                    status = "FAILED",
                    retryCount = 1,
                    lastError = errorMessage,
                    lastAttemptAt = attemptAtMillis
                )
            )
        }
    }

    @Transaction
    suspend fun resetVisitForRetryAtomically(
        visitId: String,
        fallbackQueueItem: SyncQueueEntity
    ) {
        val updatedVisit = updateVisitSyncStatus(visitId, "RETRY_PENDING")
        if (updatedVisit <= 0) {
            throw IllegalStateException("Failed to update visit status for retry for visitId: $visitId")
        }
        val existingQueue = getSyncQueueItemByEntity("VISIT", visitId)
        if (existingQueue != null) {
            val updatedQueue = updateSyncQueueAttempt(
                queueId = existingQueue.queueId,
                status = "PENDING",
                retryCount = existingQueue.retryCount,
                lastError = existingQueue.lastError,
                lastAttemptAt = existingQueue.lastAttemptAt
            )
            if (updatedQueue <= 0) {
                throw IllegalStateException("Failed to update sync queue attempt for retry for queueId: ${existingQueue.queueId}")
            }
        } else {
            insertSyncQueue(fallbackQueueItem.copy(status = "PENDING"))
        }
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSyncQueue(item: SyncQueueEntity)

    @Query("DELETE FROM sync_queue WHERE queueId = :queueId")
    suspend fun deleteSyncQueueItem(queueId: String)
}

@Dao
internal interface MonthlyPlanDao {
    @Query("SELECT * FROM monthly_plans ORDER BY year DESC, month DESC, planId ASC")
    fun getAllMonthlyPlans(): Flow<List<MonthlyPlanEntity>>

    @Query("SELECT * FROM monthly_plans WHERE administrationId = :administrationId ORDER BY year DESC, month DESC, planId ASC")
    fun getMonthlyPlansByAdministration(administrationId: String): Flow<List<MonthlyPlanEntity>>

    @Query("SELECT * FROM monthly_plans WHERE administrationId = :administrationId AND supervisorId = :supervisorId ORDER BY year DESC, month DESC, planId ASC")
    fun getMonthlyPlansBySupervisor(administrationId: String, supervisorId: String): Flow<List<MonthlyPlanEntity>>

    @Query("SELECT * FROM monthly_plans WHERE planId = :planId LIMIT 1")
    fun observeMonthlyPlanById(planId: String): Flow<MonthlyPlanEntity?>

    @Query("SELECT * FROM monthly_plans WHERE planId = :planId LIMIT 1")
    suspend fun getMonthlyPlanById(planId: String): MonthlyPlanEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMonthlyPlan(plan: MonthlyPlanEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMonthlyPlans(plans: List<MonthlyPlanEntity>)

    @Query("DELETE FROM monthly_plans")
    suspend fun deleteAllMonthlyPlans()

    @Query("DELETE FROM monthly_plans WHERE administrationId = :administrationId")
    suspend fun deleteMonthlyPlansByAdministration(administrationId: String)

    @Query("DELETE FROM monthly_plans WHERE administrationId = :administrationId AND supervisorId = :supervisorId")
    suspend fun deleteMonthlyPlansBySupervisor(administrationId: String, supervisorId: String)

    @Transaction
    suspend fun replaceAllMonthlyPlans(plans: List<MonthlyPlanEntity>) {
        deleteAllMonthlyPlans()
        if (plans.isNotEmpty()) {
            insertMonthlyPlans(plans)
        }
    }

    @Transaction
    suspend fun replaceMonthlyPlansForAdministration(administrationId: String, plans: List<MonthlyPlanEntity>) {
        deleteMonthlyPlansByAdministration(administrationId)
        if (plans.isNotEmpty()) {
            insertMonthlyPlans(plans)
        }
    }

    @Query("DELETE FROM monthly_plans WHERE supervisorId = :supervisorId")
    suspend fun deleteMonthlyPlansBySupervisorOnly(supervisorId: String)

    @Transaction
    suspend fun replaceMonthlyPlansBySupervisorOnly(
        supervisorId: String,
        plans: List<MonthlyPlanEntity>
    ) {
        deleteMonthlyPlansBySupervisorOnly(supervisorId)
        if (plans.isNotEmpty()) {
            insertMonthlyPlans(plans)
        }
    }

    @Transaction
    suspend fun replaceMonthlyPlansForSupervisor(
        administrationId: String,
        supervisorId: String,
        plans: List<MonthlyPlanEntity>
    ) {
        deleteMonthlyPlansBySupervisor(administrationId, supervisorId)
        if (plans.isNotEmpty()) {
            insertMonthlyPlans(plans)
        }
    }
}

@Dao
internal interface PlanAssignmentDao {
    @Query("SELECT * FROM plan_assignments ORDER BY targetDate ASC, assignmentId ASC")
    fun getAllAssignments(): Flow<List<PlanAssignmentEntity>>

    @Query("SELECT * FROM plan_assignments WHERE planId = :planId ORDER BY targetDate ASC, assignmentId ASC")
    fun getAssignmentsByPlan(planId: String): Flow<List<PlanAssignmentEntity>>

    @Query("SELECT * FROM plan_assignments WHERE administrationId = :administrationId ORDER BY targetDate ASC, assignmentId ASC")
    fun getAssignmentsByAdministration(administrationId: String): Flow<List<PlanAssignmentEntity>>

    @Query("SELECT * FROM plan_assignments WHERE administrationId = :administrationId AND supervisorId = :supervisorId ORDER BY targetDate ASC, assignmentId ASC")
    fun getAssignmentsBySupervisor(administrationId: String, supervisorId: String): Flow<List<PlanAssignmentEntity>>

    @Query("SELECT * FROM plan_assignments WHERE assignmentId = :assignmentId LIMIT 1")
    suspend fun getAssignmentById(assignmentId: String): PlanAssignmentEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAssignment(assignment: PlanAssignmentEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAssignments(assignments: List<PlanAssignmentEntity>)

    @Query("DELETE FROM plan_assignments")
    suspend fun deleteAllAssignments()

    @Query("DELETE FROM plan_assignments WHERE planId = :planId")
    suspend fun deleteAssignmentsByPlan(planId: String)

    @Query("DELETE FROM plan_assignments WHERE administrationId = :administrationId")
    suspend fun deleteAssignmentsByAdministration(administrationId: String)

    @Query("DELETE FROM plan_assignments WHERE administrationId = :administrationId AND supervisorId = :supervisorId")
    suspend fun deleteAssignmentsBySupervisor(administrationId: String, supervisorId: String)

    @Transaction
    suspend fun replaceAllAssignments(assignments: List<PlanAssignmentEntity>) {
        deleteAllAssignments()
        if (assignments.isNotEmpty()) {
            insertAssignments(assignments)
        }
    }

    @Transaction
    suspend fun replaceAssignmentsForPlan(planId: String, assignments: List<PlanAssignmentEntity>) {
        deleteAssignmentsByPlan(planId)
        if (assignments.isNotEmpty()) {
            insertAssignments(assignments)
        }
    }

    @Transaction
    suspend fun replaceAssignmentsForAdministration(administrationId: String, assignments: List<PlanAssignmentEntity>) {
        deleteAssignmentsByAdministration(administrationId)
        if (assignments.isNotEmpty()) {
            insertAssignments(assignments)
        }
    }

    @Query("DELETE FROM plan_assignments WHERE supervisorId = :supervisorId")
    suspend fun deleteAssignmentsBySupervisorOnly(supervisorId: String)

    @Query("DELETE FROM plan_assignments WHERE planId = :planId AND administrationId = :administrationId")
    suspend fun deleteAssignmentsByPlanAndAdministration(planId: String, administrationId: String)

    @Query("DELETE FROM plan_assignments WHERE planId = :planId AND supervisorId = :supervisorId")
    suspend fun deleteAssignmentsByPlanAndSupervisor(planId: String, supervisorId: String)

    @Query("DELETE FROM plan_assignments WHERE planId = :planId AND administrationId = :administrationId AND supervisorId = :supervisorId")
    suspend fun deleteAssignmentsByPlanInAdministrationForSupervisor(
        planId: String,
        administrationId: String,
        supervisorId: String
    )

    @Transaction
    suspend fun replaceAssignmentsForSupervisor(
        administrationId: String,
        supervisorId: String,
        assignments: List<PlanAssignmentEntity>
    ) {
        deleteAssignmentsBySupervisor(administrationId, supervisorId)
        if (assignments.isNotEmpty()) {
            insertAssignments(assignments)
        }
    }

    @Transaction
    suspend fun replaceAssignmentsBySupervisorOnly(
        supervisorId: String,
        assignments: List<PlanAssignmentEntity>
    ) {
        deleteAssignmentsBySupervisorOnly(supervisorId)
        if (assignments.isNotEmpty()) {
            insertAssignments(assignments)
        }
    }

    @Transaction
    suspend fun replaceAssignmentsForPlanInAdministration(
        planId: String,
        administrationId: String,
        assignments: List<PlanAssignmentEntity>
    ) {
        deleteAssignmentsByPlanAndAdministration(planId, administrationId)
        if (assignments.isNotEmpty()) {
            insertAssignments(assignments)
        }
    }

    @Transaction
    suspend fun replaceAssignmentsForPlanAndSupervisor(
        planId: String,
        supervisorId: String,
        assignments: List<PlanAssignmentEntity>
    ) {
        deleteAssignmentsByPlanAndSupervisor(planId, supervisorId)
        if (assignments.isNotEmpty()) {
            insertAssignments(assignments)
        }
    }

    @Transaction
    suspend fun replaceAssignmentsForPlanInAdministrationForSupervisor(
        planId: String,
        administrationId: String,
        supervisorId: String,
        assignments: List<PlanAssignmentEntity>
    ) {
        deleteAssignmentsByPlanInAdministrationForSupervisor(planId, administrationId, supervisorId)
        if (assignments.isNotEmpty()) {
            insertAssignments(assignments)
        }
    }
}

@Dao
internal interface PlanHistoryDao {
    @Query("SELECT * FROM plan_history ORDER BY createdAt DESC, historyId DESC")
    fun getAllPlanHistory(): Flow<List<PlanHistoryEntity>>

    @Query("SELECT * FROM plan_history WHERE planId = :planId ORDER BY createdAt DESC, historyId DESC")
    fun getHistoryByPlan(planId: String): Flow<List<PlanHistoryEntity>>

    @Query("SELECT * FROM plan_history WHERE administrationId = :administrationId ORDER BY createdAt DESC, historyId DESC")
    fun getHistoryByAdministration(administrationId: String): Flow<List<PlanHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlanHistory(entry: PlanHistoryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlanHistories(entries: List<PlanHistoryEntity>)

    @Query("DELETE FROM plan_history")
    suspend fun deleteAllPlanHistory()

    @Query("DELETE FROM plan_history WHERE planId = :planId")
    suspend fun deleteHistoryByPlan(planId: String)

    @Query("DELETE FROM plan_history WHERE administrationId = :administrationId")
    suspend fun deleteHistoryByAdministration(administrationId: String)

    @Query("DELETE FROM plan_history WHERE planId = :planId AND administrationId = :administrationId")
    suspend fun deleteHistoryByPlanAndAdministration(planId: String, administrationId: String)

    @Transaction
    suspend fun replaceAllHistory(entries: List<PlanHistoryEntity>) {
        deleteAllPlanHistory()
        if (entries.isNotEmpty()) {
            insertPlanHistories(entries)
        }
    }

    @Transaction
    suspend fun replaceHistoryForPlan(planId: String, entries: List<PlanHistoryEntity>) {
        deleteHistoryByPlan(planId)
        if (entries.isNotEmpty()) {
            insertPlanHistories(entries)
        }
    }

    @Transaction
    suspend fun replaceHistoryForAdministration(administrationId: String, entries: List<PlanHistoryEntity>) {
        deleteHistoryByAdministration(administrationId)
        if (entries.isNotEmpty()) {
            insertPlanHistories(entries)
        }
    }

    @Transaction
    suspend fun replaceHistoryForPlanInAdministration(
        planId: String,
        administrationId: String,
        entries: List<PlanHistoryEntity>
    ) {
        deleteHistoryByPlanAndAdministration(planId, administrationId)
        if (entries.isNotEmpty()) {
            insertPlanHistories(entries)
        }
    }
}

@Database(
    entities = [
        UserEntity::class,
        AdministrationEntity::class,
        SchoolEntity::class,
        MonthlyPlanEntity::class,
        PlanAssignmentEntity::class,
        PlanHistoryEntity::class,
        VisitEntity::class,
        SyncQueueEntity::class
    ],
    version = 4,
    exportSchema = false
)
internal abstract class AppDatabase : RoomDatabase() {
    abstract fun userDao(): UserDao
    abstract fun supervisionDao(): SupervisionDao
    abstract fun monthlyPlanDao(): MonthlyPlanDao
    abstract fun planAssignmentDao(): PlanAssignmentDao
    abstract fun planHistoryDao(): PlanHistoryDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE visits ADD COLUMN uid TEXT")
                db.execSQL("ALTER TABLE visits ADD COLUMN assignmentId TEXT")
                db.execSQL("ALTER TABLE visits ADD COLUMN status TEXT")
                db.execSQL("ALTER TABLE visits ADD COLUMN isExempted INTEGER")
                db.execSQL("ALTER TABLE visits ADD COLUMN createdAt INTEGER")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE monthly_plans ADD COLUMN createdBy TEXT")
                db.execSQL("ALTER TABLE monthly_plans ADD COLUMN createdAt INTEGER")
                db.execSQL("ALTER TABLE monthly_plans ADD COLUMN updatedAt INTEGER")

                db.execSQL("ALTER TABLE plan_assignments ADD COLUMN administrationId TEXT")
                db.execSQL("ALTER TABLE plan_assignments ADD COLUMN supervisorId TEXT")
                db.execSQL("ALTER TABLE plan_assignments ADD COLUMN version INTEGER")
                db.execSQL("ALTER TABLE plan_assignments ADD COLUMN completedVisitId TEXT")
                db.execSQL("ALTER TABLE plan_assignments ADD COLUMN updatedAt INTEGER")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `plan_history` (
                        `historyId` TEXT NOT NULL,
                        `planId` TEXT NOT NULL,
                        `administrationId` TEXT NOT NULL,
                        `action` TEXT NOT NULL,
                        `performedBy` TEXT NOT NULL,
                        `details` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`historyId`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sync_queue ADD COLUMN entityId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE sync_queue ADD COLUMN status TEXT NOT NULL DEFAULT 'PENDING'")
                db.execSQL("ALTER TABLE sync_queue ADD COLUMN lastError TEXT")
                db.execSQL("ALTER TABLE sync_queue ADD COLUMN lastAttemptAt INTEGER")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_sync_queue_entityType_entityId ON sync_queue(entityType, entityId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_sync_queue_status ON sync_queue(status)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_visits_syncStatus ON visits(syncStatus)")
            }
        }
    }
}
