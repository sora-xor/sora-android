/*
This file is part of the SORA network and Polkaswap app.

Copyright (c) 2020, 2021, Polka Biome Ltd. All rights reserved.
SPDX-License-Identifier: Apache-2.0

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    https://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

package jp.co.soramitsu.common.date

import android.content.Context
import android.text.format.DateUtils
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import jp.co.soramitsu.androidfoundation.resource.ResourceManager
import jp.co.soramitsu.common.resourses.LanguagesHolder

class DateTimeFormatter(
    private val languagesHolder: LanguagesHolder,
    private val resourceManager: ResourceManager,
    private val context: Context,
    private val now: () -> Date = { Date() },
) {

    companion object {
        const val DD_MMM_YYYY = "dd MMM yyyy"
        const val DD_MMM_YYYY_HH_MM = "dd MMM. yyyy, HH:mm"
        const val HH_mm = "HH:mm"
        const val DD_MMMM = "dd MMMM"

        // SimpleDateFormat is mutable. Retain only the app's four patterns per thread.
        private val formats = ThreadLocal<Formats>()
    }

    private class Formats(val locale: Locale, val zone: TimeZone) {
        private val byPattern = mutableMapOf<String, SimpleDateFormat>()

        fun formatter(pattern: String): SimpleDateFormat = when (pattern) {
            DD_MMM_YYYY, DD_MMM_YYYY_HH_MM, HH_mm, DD_MMMM -> byPattern.getOrPut(pattern) { create(pattern) }
            else -> create(pattern)
        }

        private fun create(pattern: String) = SimpleDateFormat(pattern, locale).apply { timeZone = zone }
    }

    fun formatDateTime(date: Date): String =
        DateUtils.getRelativeDateTimeString(context, date.time, DateUtils.SECOND_IN_MILLIS, 0, 0)
            .toString()

    fun formatDate(date: Date, dateFormat: String): String = formatDate(date, dateFormat, TimeZone.getDefault())

    fun formatTimeWithoutSeconds(date: Date): String = formatDate(date, HH_mm)

    private fun formatDate(date: Date, pattern: String, zone: TimeZone): String {
        val locale = languagesHolder.getCurrentLocale()
        val current = formats.get()?.takeIf { it.locale == locale && it.zone == zone }
            ?: Formats(locale, zone).also(formats::set)
        return current.formatter(pattern).format(date)
    }

    fun dateToDayWithoutCurrentYear(date: Date, todayStr: String, yesterdayStr: String): String {
        val zone = TimeZone.getDefault()
        val current = Calendar.getInstance(zone).apply { time = now() }
        val target = Calendar.getInstance(zone).apply { time = date }
        if (target.sameDay(current)) return todayStr
        val pattern = if (target.sameYear(current)) DD_MMMM else DD_MMM_YYYY
        current.add(Calendar.DAY_OF_YEAR, -1)
        return if (target.sameDay(current)) yesterdayStr else formatDate(date, pattern, zone)
    }

    fun areInSameDay(date1: Date, date2: Date): Boolean {
        val zone = TimeZone.getDefault()
        val first = Calendar.getInstance(zone).apply { time = date1 }
        val second = Calendar.getInstance(zone).apply { time = date2 }
        return first.sameDay(second)
    }

    private fun Calendar.sameDay(other: Calendar): Boolean =
        sameYear(other) && get(Calendar.DAY_OF_YEAR) == other.get(Calendar.DAY_OF_YEAR)

    private fun Calendar.sameYear(other: Calendar): Boolean =
        get(Calendar.ERA) == other.get(Calendar.ERA) && get(Calendar.YEAR) == other.get(Calendar.YEAR)
}
