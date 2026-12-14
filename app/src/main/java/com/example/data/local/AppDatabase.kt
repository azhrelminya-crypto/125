package com.example.data.local

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Dao
internal interface UserDao {
    @Query("SELECT * FROM users WHERE employeeId = :employeeId")
    suspend fun getUser(employeeId: String): UserEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertUser(user: UserEntity)

    @Query("UPDATE users SET isActive = :isActive, isApproved = :isApproved WHERE employeeId = :employeeId")
    suspend fun updateVerificationFlags(employeeId: String, isActive: Boolean, isApproved: Boolean)
}

@Dao
internal interface SupervisionDao {
    @Query("SELECT * FROM visits ORDER BY visitDate DESC")
    fun getAllVisits(): Flow<List<VisitEntity>>

    @Query("SELECT * FROM visits WHERE visitId = :visitId LIMIT 1")
    suspend fun getVisitById(visitId: String): VisitEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertVisit(visit: VisitEntity)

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

    @Query("SELECT * FROM sync_queue")
    suspend fun getSyncQueue(): List<SyncQueueEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSyncQueue(item: SyncQueueEntity)

    @Query("DELETE FROM sync_queue WHERE queueId = :queueId")
    suspend fun deleteSyncQueueItem(queueId: String)
}

@Database(
    entities = [
        UserEntity::class,
        AdministrationEntity::class,
        SchoolEntity::class,
        MonthlyPlanEntity::class,
        PlanAssignmentEntity::class,
        VisitEntity::class,
        SyncQueueEntity::class
    ],
    version = 2,
    exportSchema = false
)
internal abstract class AppDatabase : RoomDatabase() {
    abstract fun userDao(): UserDao
    abstract fun supervisionDao(): SupervisionDao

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
    }
}
