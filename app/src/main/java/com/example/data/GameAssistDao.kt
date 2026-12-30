package com.example.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

// [BLOCK: DATA_PERSISTENCE_ROOM_DB]
@Dao
interface GameAssistDao {

    @Transaction
    @Query("SELECT * FROM presets ORDER BY id ASC")
    fun observeAllPresetsWithDetails(): Flow<List<PresetWithDetails>>

    @Transaction
    @Query("SELECT * FROM presets WHERE isActive = 1 LIMIT 1")
    fun observeActivePreset(): Flow<PresetWithDetails?>

    @Query("SELECT * FROM presets ORDER BY id ASC")
    suspend fun getAllPresets(): List<PresetEntity>

    @Transaction
    @Query("SELECT * FROM presets WHERE id = :presetId LIMIT 1")
    suspend fun getPresetWithDetails(presetId: Long): PresetWithDetails?

    @Transaction
    @Query("SELECT * FROM simulation_sequences WHERE id = :simulationId LIMIT 1")
    suspend fun getSimulationWithSteps(simulationId: Long): SimulationWithSteps?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPreset(preset: PresetEntity): Long

    @Update
    suspend fun updatePreset(preset: PresetEntity)

    @Query("DELETE FROM presets WHERE id = :presetId")
    suspend fun deletePresetById(presetId: Long)

    @Query("UPDATE presets SET isActive = CASE WHEN id = :presetId THEN 1 ELSE 0 END, updatedAt = :timestamp")
    suspend fun setActivePreset(presetId: Long, timestamp: Long = System.currentTimeMillis())

    @Query("UPDATE presets SET masterEnabled = :enabled, updatedAt = :timestamp WHERE id = :presetId")
    suspend fun updateMasterEnabled(presetId: Long, enabled: Boolean, timestamp: Long = System.currentTimeMillis())

    @Query("UPDATE presets SET capsuleX = :x, capsuleY = :y, updatedAt = :timestamp WHERE id = :presetId")
    suspend fun updateCapsulePosition(presetId: Long, x: Int, y: Int, timestamp: Long = System.currentTimeMillis())

    @Query("UPDATE presets SET defaultDispatchEngine = :pref, updatedAt = :timestamp WHERE id = :presetId")
    suspend fun updateDispatchEngine(presetId: Long, pref: DispatchEnginePreference, timestamp: Long = System.currentTimeMillis())

    @Query("UPDATE presets SET autoMinimizeToEdge = :enabled, updatedAt = :timestamp WHERE id = :presetId")
    suspend fun updateAutoMinimizeToEdge(presetId: Long, enabled: Boolean, timestamp: Long = System.currentTimeMillis())

    @Query("UPDATE presets SET recordedWidthPx = :widthPx, recordedHeightPx = :heightPx, updatedAt = :timestamp WHERE id = :presetId")
    suspend fun updateRecordedResolution(
        presetId: Long,
        widthPx: Int,
        heightPx: Int,
        timestamp: Long = System.currentTimeMillis()
    )

    @Query("UPDATE presets SET showConnections = :showConnections, updatedAt = :timestamp WHERE id = :presetId")
    suspend fun updateShowConnections(
        presetId: Long,
        showConnections: Boolean,
        timestamp: Long = System.currentTimeMillis()
    )

    // Triggers
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTrigger(trigger: OverlayTriggerEntity): Long

    @Update
    suspend fun updateTrigger(trigger: OverlayTriggerEntity)

    @Query("DELETE FROM overlay_triggers WHERE id = :triggerId")
    suspend fun deleteTriggerById(triggerId: Long)

    // Simulations & Steps
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSimulation(simulation: SimulationSequenceEntity): Long

    @Update
    suspend fun updateSimulation(simulation: SimulationSequenceEntity)

    @Query("DELETE FROM simulation_sequences WHERE id = :simulationId")
    suspend fun deleteSimulationById(simulationId: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSteps(steps: List<GestureStepEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertStep(step: GestureStepEntity): Long

    @Update
    suspend fun updateStep(step: GestureStepEntity)

    @Query("DELETE FROM gesture_steps WHERE id = :stepId")
    suspend fun deleteStepById(stepId: Long)

    @Query("DELETE FROM gesture_steps WHERE simulationId = :simulationId")
    suspend fun deleteStepsForSimulation(simulationId: Long)

    @Transaction
    suspend fun replaceSimulationSteps(simulationId: Long, steps: List<GestureStepEntity>) {
        deleteStepsForSimulation(simulationId)
        val normalized = steps.mapIndexed { index, step ->
            step.copy(id = 0L, simulationId = simulationId, stepOrder = index)
        }
        if (normalized.isNotEmpty()) {
            insertSteps(normalized)
        }
    }
}
