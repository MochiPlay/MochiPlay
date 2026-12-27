package dev.mochiplay.applemusic.account

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class DeviceSlot(
    val guid: String,
    @SerialName("device_name") val deviceName: String = "",
    @SerialName("product_name") val productName: String = "",
    @SerialName("register_date") val registerDate: String = "",
    @SerialName("unlink_disabled") val unlinkDisabled: Boolean = false,
    @SerialName("days_remaining") val daysRemaining: String = "",
    @SerialName("is_current_device") val isCurrentDevice: Boolean = false,
) {
    val removable: Boolean get() = !unlinkDisabled
}

@Serializable
data class DeviceSlotList(
    val slots: List<DeviceSlot>,
    val endpoint: String = "",
    val pod: String = "",
    val limit: Int = DEVICE_SLOT_LIMIT,
) {
    val total: Int get() = slots.size
    val removableCount: Int get() = slots.count { it.removable }
    val lockedCount: Int get() = total - removableCount
    val atLimit: Boolean get() = total >= limit
}

/** Interpret already authorized account metadata; no device enrollment or removal. */
fun parseDeviceSlots(doc: Map<String, *>, localGuids: Set<String> = emptySet()): DeviceSlotList {
    val devices = doc["devicesSlotInfo"] as? List<*> ?: throw ErrInvalidStoreResponse()
    val local = localGuids.mapTo(mutableSetOf()) { it.lowercase() }
    val slots = devices.mapNotNull { raw ->
        val item = raw as? Map<*, *> ?: return@mapNotNull null
        val guid = item.text("guid").ifEmpty { return@mapNotNull null }
        DeviceSlot(
            guid = guid,
            deviceName = item.text("deviceName"),
            productName = item.text("productName"),
            registerDate = item.text("registerDate"),
            unlinkDisabled = item.flag("isUnlinkDisabled") == true,
            daysRemaining = item.text("daysRemaining"),
            isCurrentDevice = guid.lowercase() in local,
        )
    }.sortedWith(compareByDescending<DeviceSlot> { it.registerDate }.thenBy { it.guid.lowercase() })
    return DeviceSlotList(slots)
}
