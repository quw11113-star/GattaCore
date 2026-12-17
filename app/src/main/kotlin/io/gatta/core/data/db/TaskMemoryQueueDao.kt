package io.gatta.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
internal interface TaskMemoryQueueDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPlan(plan: TaskPlanEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSteps(steps: List<TaskStepEntity>)

    @Update
    suspend fun updatePlan(plan: TaskPlanEntity): Int

    @Update
    suspend fun updateStep(step: TaskStepEntity): Int

    @Query("SELECT * FROM task_plans ORDER BY updated_at DESC, id DESC")
    fun observePlans(): Flow<List<TaskPlanEntity>>

    @Query("SELECT * FROM task_plans WHERE id = :planId LIMIT 1")
    fun observePlan(planId: String): Flow<TaskPlanEntity?>

    @Query("SELECT * FROM task_plan_steps WHERE plan_id = :planId ORDER BY position ASC, id ASC")
    fun observeSteps(planId: String): Flow<List<TaskStepEntity>>

    @Query("SELECT * FROM task_plans ORDER BY updated_at DESC, id DESC")
    suspend fun plans(): List<TaskPlanEntity>

    @Query("SELECT * FROM task_plans WHERE id = :planId LIMIT 1")
    suspend fun plan(planId: String): TaskPlanEntity?

    @Query("SELECT * FROM task_plan_steps WHERE plan_id = :planId ORDER BY position ASC, id ASC")
    suspend fun steps(planId: String): List<TaskStepEntity>

    @Query("SELECT * FROM task_plan_steps WHERE id = :stepId LIMIT 1")
    suspend fun step(stepId: String): TaskStepEntity?
}
