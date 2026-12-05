package com.photobooth.data.db

import androidx.room.TypeConverter
import com.photobooth.domain.model.PhotoSlot
import com.photobooth.domain.model.SlotAdjustment
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

class Converters {
    @TypeConverter
    fun slotsToJson(slots: List<PhotoSlot>): String = SlotJson.encode(slots)

    @TypeConverter
    fun jsonToSlots(value: String): List<PhotoSlot> = SlotJson.decode(value)

    @TypeConverter
    fun adjustmentsToJson(adjustments: List<SlotAdjustment>): String = SlotJson.encodeAdjustments(adjustments)

    @TypeConverter
    fun jsonToAdjustments(value: String): List<SlotAdjustment> = SlotJson.decodeAdjustments(value)
}

// Kept out of Converters: KSP cannot resolve the plugin-generated serializer() in member signatures.
private object SlotJson {
    private val json = Json { ignoreUnknownKeys = true }

    fun encode(slots: List<PhotoSlot>): String =
        json.encodeToString(ListSerializer(PhotoSlot.serializer()), slots)

    fun decode(value: String): List<PhotoSlot> =
        json.decodeFromString(ListSerializer(PhotoSlot.serializer()), value)

    fun encodeAdjustments(adjustments: List<SlotAdjustment>): String =
        json.encodeToString(ListSerializer(SlotAdjustment.serializer()), adjustments.filterNot { it.isNeutral })

    fun decodeAdjustments(value: String): List<SlotAdjustment> =
        runCatching { json.decodeFromString(ListSerializer(SlotAdjustment.serializer()), value) }.getOrDefault(emptyList())
}
