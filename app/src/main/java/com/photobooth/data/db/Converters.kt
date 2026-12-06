package com.photobooth.data.db

import androidx.room.TypeConverter
import com.photobooth.domain.model.CustomDesign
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

    @TypeConverter
    fun designToJson(design: CustomDesign?): String? = design?.let(SlotJson::encodeDesign)

    @TypeConverter
    fun jsonToDesign(value: String?): CustomDesign? = value?.let(SlotJson::decodeDesign)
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

    fun encodeDesign(design: CustomDesign): String = json.encodeToString(CustomDesign.serializer(), design)

    fun decodeDesign(value: String): CustomDesign? = runCatching { json.decodeFromString(CustomDesign.serializer(), value) }.getOrNull()
}
