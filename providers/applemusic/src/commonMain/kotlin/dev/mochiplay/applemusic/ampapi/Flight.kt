package dev.mochiplay.applemusic.ampapi

import dev.mochiplay.applemusic.schedule.Cache as ScheduleCache
import dev.mochiplay.applemusic.schedule.FlightGroup as ScheduleFlightGroup

typealias FlightGroup<K, V> = ScheduleFlightGroup<K, V>
typealias Cache<K, V> = ScheduleCache<K, V>

fun <K, V> newFlightGroup(): FlightGroup<K, V> = FlightGroup()

fun <K, V> newCache(maxBytes: Long = 16L shl 20): Cache<K, V> =
    Cache(if (maxBytes > 0L) maxBytes else 16L shl 20)
