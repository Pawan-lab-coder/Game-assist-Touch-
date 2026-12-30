package com.example.data

import androidx.room.TypeConverter

// [BLOCK: DATA_PERSISTENCE_ROOM_DB]
class Converters {

    @TypeConverter
    fun fromTriggerMode(mode: TriggerMode): String = mode.name

    @TypeConverter
    fun toTriggerMode(value: String): TriggerMode =
        runCatching { TriggerMode.valueOf(value) }.getOrDefault(TriggerMode.ON_CLICK)

    @TypeConverter
    fun fromGestureStepType(type: GestureStepType): String = type.name

    @TypeConverter
    fun toGestureStepType(value: String): GestureStepType =
        runCatching { GestureStepType.valueOf(value) }.getOrDefault(GestureStepType.TAP)

    @TypeConverter
    fun fromDispatchEnginePreference(pref: DispatchEnginePreference): String = pref.name

    @TypeConverter
    fun toDispatchEnginePreference(value: String): DispatchEnginePreference =
        runCatching { DispatchEnginePreference.valueOf(value) }.getOrDefault(DispatchEnginePreference.AUTO)

    @TypeConverter
    fun fromTriggerSource(source: TriggerSource): String = source.name

    @TypeConverter
    fun toTriggerSource(value: String): TriggerSource =
        runCatching { TriggerSource.valueOf(value) }.getOrDefault(TriggerSource.TOUCH)

    @TypeConverter
    fun fromVolumeKeyBinding(binding: VolumeKeyBinding): String = binding.name

    @TypeConverter
    fun toVolumeKeyBinding(value: String): VolumeKeyBinding =
        runCatching { VolumeKeyBinding.valueOf(value) }.getOrDefault(VolumeKeyBinding.NONE)

    @TypeConverter
    fun fromTouchPolicy(policy: TouchPolicy): String = policy.name

    @TypeConverter
    fun toTouchPolicy(value: String): TouchPolicy = TouchPolicy.fromWire(value)

    @TypeConverter
    fun fromReleaseMode(mode: ReleaseMode): String = mode.name

    @TypeConverter
    fun toReleaseMode(value: String): ReleaseMode = ReleaseMode.fromWire(value)
}
