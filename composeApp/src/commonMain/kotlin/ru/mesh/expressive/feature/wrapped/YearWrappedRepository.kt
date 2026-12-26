package ru.mesh.expressive.feature.wrapped

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.plus
import ru.mesh.expressive.data.local.SessionManager
import ru.mesh.expressive.data.model.HomeworksShortItemDTO
import ru.mesh.expressive.data.model.MarkByDateItemDTO
import ru.mesh.expressive.data.remote.AttendanceDayItemDTO
import ru.mesh.expressive.data.remote.DateVisitsDTO
import ru.mesh.expressive.data.remote.MeshNetworkClient
import ru.mesh.expressive.data.remote.OrderItemDTO
import ru.mesh.expressive.data.remote.RegionRegistry
import ru.mesh.expressive.data.repository.MeshRepository
import ru.mesh.expressive.util.RegionDiagnosticsLog
import kotlin.math.floor
import kotlin.math.roundToInt

private val HOURS_REGEX = Regex("(\\d+)\\s*ч")
private val MINUTES_REGEX = Regex("(\\d+)\\s*м")

/**
 * Сборщик полных итогов КАЛЕНДАРНОГО года (с сентября по январь) по API МЭШ.
 *
 * Все запросы выполняются параллельно с ограничением конкурентности и безопасным fallback,
 * чтобы частичная недоступность отдельных эндпоинтов (например, столовая или турникеты в регионах)
 * не ломала генерацию слайдов.
 */
class YearWrappedRepository(
    private val meshRepository: MeshRepository,
    private val sessionManager: SessionManager
) {
    private val monthShortLabels = listOf("Я", "Ф", "М", "А", "М", "И", "И", "А", "С", "О", "Н", "Д")
    private val monthFullNames = listOf(
        "Январь", "Февраль", "Март", "Апрель", "Май", "Июнь",
        "Июль", "Август", "Сентябрь", "Октябрь", "Ноябрь", "Декабрь"
    )
    private val monthGenitiveNames = listOf(
        "января", "февраля", "марта", "апреля", "мая", "июня",
        "июля", "августа", "сентября", "октября", "ноября", "декабря"
    )

    private fun formatDayMonthRu(date: LocalDate): String =
        "${date.dayOfMonth} ${monthGenitiveNames[date.monthNumber - 1]}"

    private fun formatTwoDigits(value: Int): String =
        if (value < 10) "0$value" else value.toString()

    private fun formatTwoDecimals(value: Double): String {
        if (!value.isFinite()) return "0.00"
        val absValue = kotlin.math.abs(value)
        val scaledDouble = floor(absValue * 100.0 + 0.5)
        val absScaled = if (!scaledDouble.isFinite() || scaledDouble >= Long.MAX_VALUE.toDouble()) {
            Long.MAX_VALUE
        } else {
            scaledDouble.toLong()
        }
        val negative = value < 0.0 && absScaled > 0L
        val whole = absScaled / 100L
        val frac = absScaled % 100L
        val sign = if (negative) "-" else ""
        return if (frac < 10L) "$sign$whole.0$frac" else "$sign$whole.$frac"
    }

    suspend fun collectCalendarYearWrapped(
        year: Int = YearWrappedAvailability.targetCalendarYear(),
        onProgress: (progress: Float, stage: String) -> Unit = { _, _ -> }
    ): YearWrappedData = withContext(Dispatchers.IO) {
        val profile = meshRepository.studentProfile.value
        val studentName = profile.firstName.ifBlank { "Ученик" }
        val className = profile.className
        val schoolName = profile.schoolName

        val rawToken = sessionManager.authToken?.trim().orEmpty()
        if (!sessionManager.isLoggedIn || rawToken.isBlank()) {
            onProgress(1f, "Готово")
            return@withContext YearWrappedDemoFactory.create(
                year = year,
                studentName = studentName,
                className = className,
                schoolName = schoolName
            )
        }

        val bearerToken = if (rawToken.startsWith("Bearer ", ignoreCase = true)) rawToken else "Bearer $rawToken"
        val cleanToken = rawToken.removePrefix("Bearer ").removePrefix("bearer ").trim()
        val profileId = profile.profileId.takeIf { it > 0L }
            ?: sessionManager.profileId.toLongOrNull()
            ?: 0L
        val studentId = profile.id.toLongOrNull()
            ?: profile.personId.takeIf { it > 0L }
            ?: 0L
        val personGuid = profile.contingentGuid
        val subsystem = RegionRegistry.currentRegion.mesSubsystem.ifBlank { "familymp" }
        val today = wrappedTodayLocalDate()
        val yearStart = LocalDate(year, 9, 1)
        val yearEnd = minOf(LocalDate(year + 1, 1, 13), today)
        val fromIso = yearStart.toString()
        val toIso = yearEnd.toString()

        onProgress(0.14f, "Собираем оценки с сентября...")

        val (allMarks, allAttendance, allHomeworks, allVisits, allOrders) = coroutineScope {
            val marksDeferred = async {
                if (studentId <= 0L) return@async emptyList<MarkByDateItemDTO>()
                fetchMarksRange(bearerToken, cleanToken, profileId, studentId, subsystem, fromIso, toIso)
                    .distinctBy { it.id ?: "${it.date}_${it.subjectName}_${it.value}_${it.createdAt}" }
            }

            val attendanceDeferred = async {
                if (studentId <= 0L) return@async emptyList<AttendanceDayItemDTO>()
                fetchAttendanceRange(bearerToken, cleanToken, profileId, studentId, subsystem, fromIso, toIso)
                    .distinctBy { it.date }
            }

            val homeworksDeferred = async {
                if (studentId <= 0L) return@async emptyList<HomeworksShortItemDTO>()
                val chunks = listOf(
                    "$year-09-01" to "$year-10-31",
                    "$year-11-01" to toIso
                ).filter { (from, _) -> LocalDate.parse(from) <= yearEnd }
                chunks.map { (f, t) ->
                    val clampedTo = minOf(LocalDate.parse(t), yearEnd).toString()
                    async { fetchHomeworksRange(bearerToken, cleanToken, profileId, studentId, subsystem, f, clampedTo) }
                }.awaitAll().flatten().distinctBy {
                    it.homeworkEntryStudentId ?: "${it.date}_${it.subjectName}_${it.description}"
                }
            }

            val visitsDeferred = async {
                if (personGuid.isBlank()) return@async emptyList<DateVisitsDTO>()
                fetchYearVisits(bearerToken, profileId, personGuid, yearStart, yearEnd)
            }

            val ordersDeferred = async {
                fetchYearCanteenOrders(bearerToken, year, yearEnd)
            }

            onProgress(0.45f, "Считаем турникеты, домашки и столовую...")
            val marks = marksDeferred.await()
            onProgress(0.75f, "Анализируем ритм и рекорды...")
            val att = attendanceDeferred.await()
            val hws = homeworksDeferred.await()
            val visits = visitsDeferred.await()
            val orders = ordersDeferred.await()
            onProgress(0.92f, "Собираем 20 слайдов твоих итогов...")
            Tuple5(marks, att, hws, visits, orders)
        }

        val effectiveMarks = if (allMarks.isNotEmpty()) {
            allMarks
        } else {
            fallbackMarksFromLoadedSubjects(year)
        }

        val built = aggregateYearWrapped(
            year = year,
            studentName = studentName,
            className = className,
            schoolName = schoolName,
            marks = effectiveMarks,
            attendanceDays = allAttendance,
            homeworks = allHomeworks,
            visits = allVisits,
            orders = allOrders
        )
        onProgress(1f, "Готово")
        built
    }

    private suspend fun fetchMarksRange(
        bearer: String,
        raw: String,
        profileId: Long,
        studentId: Long,
        subsystem: String,
        from: String,
        to: String
    ): List<MarkByDateItemDTO> {
        val mobile = runCatching {
            MeshNetworkClient.familyMobileApi.getMarks(
                token = bearer,
                profileId = profileId,
                subsystem = subsystem,
                clientType = "diary-mobile",
                studentId = studentId,
                from = from,
                to = to
            )
        }.getOrNull()
        val mobileList = mobile?.takeIf { it.isSuccessful }?.body()?.payload.orEmpty()
        RegionDiagnosticsLog.log("YearWrapped", "mobile/marks $from..$to code=${mobile?.code()} size=${mobileList.size}")
        if (mobileList.isNotEmpty()) return mobileList

        val web = runCatching {
            MeshNetworkClient.familyWebApi.getMarks(
                token = raw,
                profileId = profileId,
                studentId = studentId,
                from = from,
                to = to,
                bearerToken = bearer
            )
        }.getOrNull()
        val webList = web?.takeIf { it.isSuccessful }?.body()?.payload.orEmpty()
        RegionDiagnosticsLog.log("YearWrapped", "web/marks $from..$to code=${web?.code()} size=${webList.size}")
        return webList
    }

    private suspend fun fetchAttendanceRange(
        bearer: String,
        raw: String,
        profileId: Long,
        studentId: Long,
        subsystem: String,
        from: String,
        to: String
    ): List<AttendanceDayItemDTO> {
        val mobile = runCatching {
            MeshNetworkClient.familyMobileApi.getAttendance(
                token = bearer,
                profileId = profileId,
                subsystem = subsystem,
                clientType = "diary-mobile",
                studentId = studentId,
                from = from,
                to = to
            )
        }.getOrNull()
        if (mobile != null && mobile.isSuccessful && mobile.body() != null) {
            return mobile.body()!!.attendance
        }
        val web = runCatching {
            MeshNetworkClient.familyWebApi.getAttendance(
                token = raw,
                profileId = profileId,
                studentId = studentId,
                from = from,
                to = to,
                bearerToken = bearer
            )
        }.getOrNull()
        return web?.takeIf { it.isSuccessful }?.body()?.attendance.orEmpty()
    }

    private suspend fun fetchHomeworksRange(
        bearer: String,
        raw: String,
        profileId: Long,
        studentId: Long,
        subsystem: String,
        from: String,
        to: String
    ): List<HomeworksShortItemDTO> {
        val mobile = runCatching {
            MeshNetworkClient.familyMobileApi.getHomeworksShort(
                token = bearer,
                profileId = profileId,
                subsystem = subsystem,
                clientType = "diary-mobile",
                studentId = studentId,
                from = from,
                to = to
            )
        }.getOrNull()
        if (mobile != null && mobile.isSuccessful && mobile.body()?.payload != null) {
            return mobile.body()!!.payload.orEmpty()
        }
        val web = runCatching {
            MeshNetworkClient.familyWebApi.getHomeworksShort(
                token = raw,
                profileId = profileId,
                studentId = studentId,
                from = from,
                to = to,
                bearerToken = bearer
            )
        }.getOrNull()
        return web?.takeIf { it.isSuccessful }?.body()?.payload.orEmpty()
    }

    /**
     * Сервер `/api/pass/entrances/v1/visit_durations` ограничивает запрос 7 днями.
     * Запрашиваем учебные недели параллельно с Semaphore(4).
     */
    private suspend fun fetchYearVisits(
        bearer: String,
        profileId: Long,
        personGuid: String,
        yearStart: LocalDate,
        yearEnd: LocalDate
    ): List<DateVisitsDTO> = coroutineScope {
        val chunks = mutableListOf<Pair<LocalDate, LocalDate>>()
        var cursor = yearStart
        while (cursor <= yearEnd) {
            val end = minOf(cursor.plus(6, DateTimeUnit.DAY), yearEnd)
            // Пропускаем летние каникулы (июль и август) для ускорения
            if (cursor.monthNumber !in 7..8 || end.monthNumber !in 7..8) {
                chunks.add(cursor to end)
            }
            cursor = cursor.plus(7, DateTimeUnit.DAY)
        }
        val semaphore = Semaphore(4)
        chunks.map { (fromDate, toDate) ->
            async {
                semaphore.withPermit {
                    val f = fromDate.toString()
                    val t = toDate.toString()
                    runCatching {
                        var resp = MeshNetworkClient.entrancesApi.getVisitDurations(
                            token = bearer,
                            subsystem = "familymp",
                            clientType = "diary-mobile",
                            profileId = profileId,
                            personId = personGuid,
                            from = f,
                            to = t
                        )
                        if (resp.code() == 429 || resp.code() in 500..599) {
                            delay(350)
                            resp = MeshNetworkClient.entrancesApi.getVisitDurations(
                                token = bearer,
                                subsystem = "familymp",
                                clientType = "diary-mobile",
                                profileId = profileId,
                                personId = personGuid,
                                from = f,
                                to = t
                            )
                        }
                        if (resp.isSuccessful) resp.body()?.payload.orEmpty() else emptyList()
                    }.getOrDefault(emptyList())
                }
            }
        }.awaitAll().flatten().distinctBy { it.date }
    }

    private suspend fun fetchYearCanteenOrders(
        bearer: String,
        year: Int,
        yearEnd: LocalDate
    ): List<OrderItemDTO> {
        val contractId = meshRepository.mealsBalance.value.cardId.toLongOrNull() ?: return emptyList()
        val clientIdJson = "{\"contractId\":$contractId}"
        val resp = runCatching {
            MeshNetworkClient.mealsApi.getOrders(
                token = bearer,
                subsystem = "familymp",
                clientType = "diary-mobile",
                clientId = clientIdJson,
                from = "$year-09-01",
                to = yearEnd.toString(),
                limit = 400
            )
        }.getOrNull()
        return resp?.takeIf { it.isSuccessful }?.body()?.orders.orEmpty()
    }

    private fun fallbackMarksFromLoadedSubjects(year: Int): List<MarkByDateItemDTO> {
        val prefix = "$year-"
        return meshRepository.subjectSummaries.value.flatMap { summary ->
            summary.marks.mapNotNull { m ->
                val rawDate = m.createdAt?.substringBefore("T").orEmpty()
                if (rawDate.isNotBlank() && !rawDate.startsWith(prefix)) return@mapNotNull null
                MarkByDateItemDTO(
                    id = m.id.toLongOrNull(),
                    value = m.rawValue.ifBlank { m.value.toString() },
                    weight = m.weight,
                    date = rawDate.ifBlank { "$year-10-01" },
                    subjectName = summary.subject,
                    controlFormName = m.controlFormName,
                    comment = m.comment,
                    createdAt = m.createdAt,
                    isExam = m.isExam,
                    isPoint = m.isPoint,
                    pointDate = m.pointDate
                )
            }
        }
    }

    private data class ParsedMark(
        val date: LocalDate,
        val subject: String,
        val numeric: Int?,
        val rawValue: String,
        val weight: Double,
        val controlForm: String,
        val isPoint: Boolean,
        val isCorrectedPoint: Boolean
    )

    private fun aggregateYearWrapped(
        year: Int,
        studentName: String,
        className: String,
        schoolName: String,
        marks: List<MarkByDateItemDTO>,
        attendanceDays: List<AttendanceDayItemDTO>,
        homeworks: List<HomeworksShortItemDTO>,
        visits: List<DateVisitsDTO>,
        orders: List<OrderItemDTO>
    ): YearWrappedData {
        val periodStart = LocalDate(year, 9, 1)
        val periodEnd = LocalDate(year + 1, 1, 13)
        val parsedMarks = marks.mapNotNull { dto ->
            val dateStr = (dto.date ?: dto.createdAt)?.substringBefore("T")?.trim().orEmpty()
            val date = runCatching { LocalDate.parse(dateStr) }.getOrNull() ?: return@mapNotNull null
            if (date < periodStart || date > periodEnd) return@mapNotNull null
            val raw = dto.value?.trim().orEmpty()
            val isPoint = dto.isPoint == true || raw == "." || raw == "•" || raw.endsWith(".")
            val isCorrected = raw.endsWith("*")
            val cleaned = raw.replace("*", "").replace(".", "").trim()
            val num = cleaned.toIntOrNull()?.takeIf { it in 1..5 }
            ParsedMark(
                date = date,
                subject = dto.subjectName?.trim().takeIf { !it.isNullOrBlank() } ?: "Предмет",
                numeric = if (isPoint) null else num,
                rawValue = raw.ifBlank { num?.toString() ?: "•" },
                weight = (dto.weight ?: 1.0).coerceAtLeast(0.5),
                controlForm = dto.controlFormName?.trim().orEmpty(),
                isPoint = isPoint,
                isCorrectedPoint = isCorrected
            )
        }.sortedBy { it.date }

        val gradedMarks = parsedMarks.filter { it.numeric != null && it.numeric in 2..5 }
        val totalMarks = parsedMarks.size
        val fives = gradedMarks.count { it.numeric == 5 }
        val fours = gradedMarks.count { it.numeric == 4 }
        val threes = gradedMarks.count { it.numeric == 3 }
        val twos = gradedMarks.count { it.numeric == 2 }
        val points = parsedMarks.count { it.isPoint }
        val correctedPoints = parsedMarks.count { it.isCorrectedPoint }

        val totalWeight = gradedMarks.sumOf { it.weight }
        val weightedGpa = if (totalWeight > 0.0) {
            gradedMarks.sumOf { (it.numeric ?: 0) * it.weight } / totalWeight
        } else 0.0

        val firstParsed = gradedMarks.firstOrNull() ?: parsedMarks.firstOrNull()
        val firstMark = if (firstParsed != null) {
            WrappedFirstMark(
                subject = firstParsed.subject,
                value = firstParsed.rawValue,
                dateFormatted = "${formatDayMonthRu(firstParsed.date)} $year",
                controlForm = firstParsed.controlForm.ifBlank { "Работа на уроке" }
            )
        } else {
            WrappedFirstMark("Новый старт", "5", "1 сентября $year", "Начало года")
        }

        // Предметы
        val subjectStats = parsedMarks.groupBy { it.subject }.map { (subj, list) ->
            val subGraded = list.filter { it.numeric != null && it.numeric in 2..5 }
            val wSum = subGraded.sumOf { it.weight }
            val gpa = if (wSum > 0.0) subGraded.sumOf { (it.numeric ?: 0) * it.weight } / wSum else 0.0
            WrappedSubjectStat(
                subject = subj,
                averageGpa = gpa,
                marksCount = list.size,
                fivesCount = subGraded.count { it.numeric == 5 },
                foursCount = subGraded.count { it.numeric == 4 },
                threesCount = subGraded.count { it.numeric == 3 },
                twosCount = subGraded.count { it.numeric == 2 },
                correctedPointsCount = list.count { it.isCorrectedPoint }
            )
        }

        val rankedByGpa = subjectStats
            .filter { it.marksCount >= 3 && it.averageGpa > 0.0 }
            .sortedWith(compareByDescending<WrappedSubjectStat> { it.averageGpa }.thenByDescending { it.marksCount })
            .ifEmpty { subjectStats.sortedByDescending { it.averageGpa } }

        val topSubject = rankedByGpa.firstOrNull()
            ?: WrappedSubjectStat("Школьная программа", weightedGpa, totalMarks, fives, fours, threes, twos, correctedPoints)

        val topSubjectRarity = when {
            topSubject.averageGpa >= 4.85 -> "ЛЕГЕНДАРНЫЙ"
            topSubject.averageGpa >= 4.50 -> "ЭПИЧЕСКИЙ"
            topSubject.averageGpa >= 4.00 -> "МАСТЕР"
            else -> "УПОРНЫЙ"
        }

        val top5Subjects = rankedByGpa.take(5)
        val mostActiveSubject = subjectStats.maxByOrNull { it.marksCount } ?: topSubject
        val hardestSubject = subjectStats
            .filter { it.marksCount >= 3 && it.averageGpa > 0.0 && it.subject != topSubject.subject }
            .minByOrNull { it.averageGpa }

        // 12 месяцев
        val monthlyStats = (1..12).map { m ->
            val inMonth = parsedMarks.filter { it.date.monthNumber == m }
            val inMonthGraded = inMonth.filter { it.numeric != null && it.numeric in 2..5 }
            val wSum = inMonthGraded.sumOf { it.weight }
            val gpa = if (wSum > 0.0) inMonthGraded.sumOf { (it.numeric ?: 0) * it.weight } / wSum else 0.0
            WrappedMonthStat(
                monthNumber = m,
                shortLabel = monthShortLabels[m - 1],
                fullName = monthFullNames[m - 1],
                marksCount = inMonth.size,
                averageGpa = gpa
            )
        }
        val peakMonth = monthlyStats.maxByOrNull { it.marksCount } ?: monthlyStats[9]
        val bestGpaMonth = monthlyStats.filter { it.marksCount >= 5 }.maxByOrNull { it.averageGpa }
            ?: monthlyStats.maxByOrNull { it.averageGpa }
            ?: peakMonth

        // Старт (сен–окт) vs Финиш (ноя–янв)
        val startGraded = gradedMarks.filter { it.date.monthNumber in 9..10 }
        val finishGraded = gradedMarks.filter { it.date.monthNumber in 11..12 || it.date.monthNumber == 1 }
        val startW = startGraded.sumOf { it.weight }
        val finishW = finishGraded.sumOf { it.weight }
        val halves = WrappedHalfYearComparison(
            springMarksCount = parsedMarks.count { it.date.monthNumber in 9..10 },
            springGpa = if (startW > 0.0) startGraded.sumOf { (it.numeric ?: 0) * it.weight } / startW else 0.0,
            autumnMarksCount = parsedMarks.count { it.date.monthNumber in 11..12 || it.date.monthNumber == 1 },
            autumnGpa = if (finishW > 0.0) finishGraded.sumOf { (it.numeric ?: 0) * it.weight } / finishW else 0.0
        )

        // Серии (streaks)
        var curFive = 0
        var bestFive = 0
        var curFiveStart: LocalDate? = null
        var bestFiveStart: LocalDate? = null
        var bestFiveEnd: LocalDate? = null
        val curFiveMarks = mutableListOf<ParsedMark>()
        var bestFiveMarks = emptyList<ParsedMark>()
        var curGood = 0
        var bestGood = 0
        for (m in gradedMarks) {
            if (m.numeric == 5) {
                if (curFive == 0) {
                    curFiveStart = m.date
                    curFiveMarks.clear()
                }
                curFive++
                curFiveMarks.add(m)
                if (curFive > bestFive) {
                    bestFive = curFive
                    bestFiveStart = curFiveStart
                    bestFiveEnd = m.date
                    bestFiveMarks = curFiveMarks.toList()
                }
            } else {
                curFive = 0
                curFiveStart = null
                curFiveMarks.clear()
            }
            if ((m.numeric ?: 0) >= 4) {
                curGood++
                if (curGood > bestGood) bestGood = curGood
            } else {
                curGood = 0
            }
        }
        val streakRange = if (bestFiveStart != null && bestFiveEnd != null && bestFive >= 2) {
            "${formatDayMonthRu(bestFiveStart)} — ${formatDayMonthRu(bestFiveEnd)}"
        } else {
            "Весь $year год"
        }
        val streakMarks = bestFiveMarks.map { pm ->
            WrappedStreakMark(
                subject = pm.subject,
                dateFormatted = formatDayMonthRu(pm.date),
                controlForm = pm.controlForm.ifBlank { "Работа на уроке" }
            )
        }

        // Контрольные и максимальный вес
        val controlWorksCount = parsedMarks.count { pm ->
            val cf = pm.controlForm.lowercase()
            pm.weight >= 1.5 || cf.contains("контрольн") || cf.contains("самостоятельн") ||
                cf.contains("тест") || cf.contains("диагности") || cf.contains("зачёт") || cf.contains("зачет")
        }
        val maxWeightMark = gradedMarks.maxByOrNull { it.weight }
        val maxMarkWeight = maxWeightMark?.weight ?: 1.0
        val maxWeightSubject = maxWeightMark?.subject ?: topSubject.subject

        // Турникеты
        val schoolTime = computeSchoolTime(visits)

        // Посещаемость
        val missedDays = attendanceDays.count { it.lessons.isNotEmpty() || !it.summary.isNullOrBlank() }
        val missedLessons = attendanceDays.sumOf { it.lessons.size }
        val visitedDays = if (schoolTime.totalDaysVisited > 0) {
            schoolTime.totalDaysVisited
        } else {
            parsedMarks.map { it.date }.distinct().size
        }
        val denom = visitedDays + missedDays
        val attPercent = if (denom > 0) ((visitedDays * 100.0) / denom).roundToInt().coerceIn(0, 100) else 100
        val attendance = WrappedAttendanceStats(
            visitedDays = visitedDays,
            missedDays = missedDays,
            missedLessons = missedLessons,
            attendanceRatePercent = attPercent
        )

        // Домашние задания
        val hwTotal = homeworks.size
        val hwDone = homeworks.count { it.isDone == true }
        val hwCdz = homeworks.count { hw ->
            val ma = hw.materialsAmount?.toString().orEmpty().lowercase()
            ma.contains("execute") || hw.description.orEmpty().lowercase().contains("цдз")
        }
        val topHwEntry = homeworks
            .mapNotNull { it.subjectName?.trim()?.takeIf { s -> s.isNotBlank() } }
            .groupingBy { it }
            .eachCount()
            .maxByOrNull { it.value }
        val homeworkStats = WrappedHomeworkStats(
            totalAssigned = hwTotal,
            completedCount = hwDone,
            digitalTestsCount = hwCdz,
            topHomeworkSubject = topHwEntry?.key ?: mostActiveSubject.subject,
            topHomeworkSubjectCount = topHwEntry?.value ?: 0
        )

        // Столовая + Дни недели
        val canteenAndWeekday = computeCanteenAndWeekday(orders, gradedMarks)

        // Архетип
        val fivesRatio = if (gradedMarks.isNotEmpty()) fives.toDouble() / gradedMarks.size else 0.0
        val archetype = when {
            weightedGpa >= 4.65 && fivesRatio >= 0.65 -> WrappedArchetype.FIVE_ARCHITECT
            correctedPoints >= 5 -> WrappedArchetype.COMEBACK_MASTER
            schoolTime.hasTurnstileData && schoolTime.averageArrivalTime < "08:12" -> WrappedArchetype.EARLY_BIRD
            homeworkStats.totalAssigned >= 100 && homeworkStats.completionPercent >= 80 -> WrappedArchetype.HOMEWORK_TITAN
            halves.gpaDelta >= 0.12 -> WrappedArchetype.IRON_STRATEGIST
            else -> WrappedArchetype.ALL_ROUNDER
        }

        val book = buildBookSummary(
            year = year,
            studentName = studentName,
            totalMarks = totalMarks,
            topSubject = topSubject,
            peakMonth = peakMonth,
            controlWorksCount = controlWorksCount,
            archetype = archetype
        )

        val activeWeeks = parsedMarks.map { "${it.date.year}-${it.date.dayOfYear / 7}" }.distinct().size.coerceAtLeast(1)

        return YearWrappedData(
            year = year,
            studentName = studentName,
            className = className.ifBlank { "Класс" },
            schoolName = schoolName.ifBlank { "Московская электронная школа" },
            isDemo = false,
            firstMark = firstMark,
            totalMarks = totalMarks,
            avgMarksPerSchoolWeek = totalMarks.toDouble() / activeWeeks,
            fivesCount = fives,
            foursCount = fours,
            threesCount = threes,
            twosCount = twos,
            pointsCount = points,
            correctedPointsCount = correctedPoints,
            yearWeightedGpa = weightedGpa,
            totalWeightSum = totalWeight,
            topSubject = topSubject,
            topSubjectRarity = topSubjectRarity,
            top5Subjects = top5Subjects,
            mostActiveSubject = mostActiveSubject,
            hardestSubject = hardestSubject,
            monthlyStats = monthlyStats,
            peakMonth = peakMonth,
            bestGpaMonth = bestGpaMonth,
            halvesComparison = halves,
            streakInfo = WrappedStreakInfo(
                bestFivesStreak = bestFive,
                bestGoodStreak = bestGood,
                fivesStreakRange = streakRange,
                fivesStreakMarks = streakMarks
            ),
            controlWorksCount = controlWorksCount,
            maxMarkWeight = maxMarkWeight,
            maxWeightSubject = maxWeightSubject,
            schoolTime = schoolTime,
            attendance = attendance,
            homework = homeworkStats,
            canteenAndWeekday = canteenAndWeekday,
            archetype = archetype,
            book = book
        )
    }

    private fun computeSchoolTime(visits: List<DateVisitsDTO>): WrappedSchoolTimeStats {
        var completeMin = 0
        var completeDays = 0
        var incompletePastDays = 0
        var daysCount = 0
        var earliestTime: LocalTime? = null
        var earliestDate = ""
        var latestTime: LocalTime? = null
        var latestDate = ""
        var arrivalSumMin = 0
        var arrivalCount = 0
        var longestDayMin = 0
        var longestDayDate = ""
        val today = wrappedTodayLocalDate()

        for (dayDto in visits) {
            val date = runCatching { LocalDate.parse(dayDto.date.substringBefore("T")) }.getOrNull() ?: continue
            val prettyDate = formatDayMonthRu(date)
            var dayTotalMin = 0
            var dayHasValidEntry = false

            for (v in dayDto.visits) {
                val tIn = parseLocalTime(v.timeIn)
                val tOut = parseLocalTime(v.timeOut)
                if (tIn != null) {
                    dayHasValidEntry = true
                    arrivalSumMin += tIn.hour * 60 + tIn.minute
                    arrivalCount++
                    if (earliestTime == null || tIn < earliestTime) {
                        earliestTime = tIn
                        earliestDate = prettyDate
                    }
                }
                if (tOut != null) {
                    if (latestTime == null || tOut > latestTime) {
                        latestTime = tOut
                        latestDate = prettyDate
                    }
                }
                val durMin = parseDurationMinutes(v.duration)
                    ?: if (tIn != null && tOut != null && tOut > tIn) {
                        (tOut.hour * 60 + tOut.minute) - (tIn.hour * 60 + tIn.minute)
                    } else 0
                if (durMin in 1..900) {
                    dayTotalMin += durMin
                }
            }
            if (dayHasValidEntry || dayTotalMin > 0) {
                daysCount++
                if (dayTotalMin > 0) {
                    completeDays++
                    completeMin += dayTotalMin
                    if (dayTotalMin > longestDayMin) {
                        longestDayMin = dayTotalMin
                        longestDayDate = prettyDate
                    }
                } else if (date < today) {
                    incompletePastDays++
                }
            }
        }

        // Для прошлых дней без скана выхода (isIncomplete = true) не прибавляем 0 минут,
        // а оцениваем по реальному среднему полных дней.
        val avgCompleteMin = when {
            completeDays > 0 -> completeMin / completeDays
            else -> 390
        }
        val estimatedTotalMin = completeMin + incompletePastDays * avgCompleteMin

        val avgArrival = if (arrivalCount > 0) {
            val avg = arrivalSumMin / arrivalCount
            "${formatTwoDigits(avg / 60)}:${formatTwoDigits(avg % 60)}"
        } else "08:15"

        return WrappedSchoolTimeStats(
            totalMinutes = estimatedTotalMin,
            totalDaysVisited = daysCount,
            averageMinutesPerDay = if (daysCount > 0) avgCompleteMin else 0,
            earliestArrivalTime = earliestTime?.let { "${formatTwoDigits(it.hour)}:${formatTwoDigits(it.minute)}" } ?: "—",
            earliestArrivalDate = earliestDate,
            latestExitTime = latestTime?.let { "${formatTwoDigits(it.hour)}:${formatTwoDigits(it.minute)}" } ?: "—",
            latestExitDate = latestDate,
            averageArrivalTime = avgArrival,
            longestDayMinutes = longestDayMin,
            longestDayDate = longestDayDate,
            hasTurnstileData = daysCount > 0 && estimatedTotalMin > 0,
            estimatedDaysCount = incompletePastDays
        )
    }

    private fun computeCanteenAndWeekday(
        orders: List<OrderItemDTO>,
        gradedMarks: List<ParsedMark>
    ): WrappedCanteenAndWeekdayStats {
        var totalRub = 0.0
        val dishCounts = mutableMapOf<String, Int>()
        for (order in orders) {
            val rub = (order.price ?: order.totalPrice ?: 0).toDouble() / 100.0
            if (rub > 0.0) totalRub += rub
            for (sub in order.items) {
                val name = sub.dish?.name?.trim()
                    ?: sub.complex?.name?.trim()
                if (!name.isNullOrBlank()) {
                    dishCounts[name] = (dishCounts[name] ?: 0) + (sub.dish?.amount ?: sub.complex?.amount ?: 1)
                }
            }
        }
        val favDish = dishCounts.maxByOrNull { it.value }?.key.orEmpty()

        val dayNames = mapOf(
            DayOfWeek.MONDAY to "Понедельник",
            DayOfWeek.TUESDAY to "Вторник",
            DayOfWeek.WEDNESDAY to "Среда",
            DayOfWeek.THURSDAY to "Четверг",
            DayOfWeek.FRIDAY to "Пятница",
            DayOfWeek.SATURDAY to "Суббота",
            DayOfWeek.SUNDAY to "Воскресенье"
        )
        val byDay = gradedMarks.groupBy { it.date.dayOfWeek }
        val luckiestEntry = byDay.entries
            .filter { it.value.size >= 3 }
            .maxByOrNull { (_, list) ->
                val w = list.sumOf { it.weight }
                if (w > 0.0) list.sumOf { (it.numeric ?: 0) * it.weight } / w else 0.0
            } ?: byDay.entries.maxByOrNull { it.value.size }

        val luckiestGpa = luckiestEntry?.value?.let { list ->
            val w = list.sumOf { it.weight }
            if (w > 0.0) list.sumOf { (it.numeric ?: 0) * it.weight } / w else 0.0
        } ?: 0.0

        val busiestEntry = byDay.entries.maxByOrNull { it.value.size }

        return WrappedCanteenAndWeekdayStats(
            totalSpentRub = totalRub.roundToInt(),
            ordersCount = orders.size,
            favoriteDish = favDish.ifBlank { "Школьный обед" },
            hasCanteenData = orders.isNotEmpty(),
            luckiestWeekday = luckiestEntry?.key?.let { dayNames[it] } ?: "Четверг",
            luckiestWeekdayGpa = luckiestGpa,
            busiestWeekday = busiestEntry?.key?.let { dayNames[it] } ?: "Вторник",
            busiestWeekdayMarks = busiestEntry?.value?.size ?: 0
        )
    }

    private fun parseLocalTime(raw: String?): LocalTime? {
        if (raw.isNullOrBlank() || raw == "-") return null
        val cleaned = raw.trim().substringBefore(".")
        val parts = cleaned.split(":")
        if (parts.size < 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        return runCatching { LocalTime(h, m) }.getOrNull()
    }

    private fun parseDurationMinutes(raw: String?): Int? {
        if (raw.isNullOrBlank() || raw == "-") return null
        val hMatch = HOURS_REGEX.find(raw)
        val mMatch = MINUTES_REGEX.find(raw)
        if (hMatch != null || mMatch != null) {
            val h = hMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val m = mMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
            return h * 60 + m
        }
        val colon = raw.trim().split(":")
        if (colon.size >= 2) {
            val h = colon[0].toIntOrNull() ?: return null
            val m = colon[1].toIntOrNull() ?: return null
            return h * 60 + m
        }
        return null
    }

    private fun buildBookSummary(
        year: Int,
        studentName: String,
        totalMarks: Int,
        topSubject: WrappedSubjectStat,
        peakMonth: WrappedMonthStat,
        controlWorksCount: Int,
        archetype: WrappedArchetype
    ): WrappedBookSummary {
        val title = when (archetype) {
            WrappedArchetype.FIVE_ARCHITECT -> "Формула $year: $totalMarks шагов"
            WrappedArchetype.COMEBACK_MASTER -> "Точка невозврата: хроника камбэка"
            WrappedArchetype.IRON_STRATEGIST -> "Второе дыхание $year"
            WrappedArchetype.EARLY_BIRD -> "Пока спит город: дневник $year"
            WrappedArchetype.HOMEWORK_TITAN -> "Кодекс дедлайнов $year"
            WrappedArchetype.ALL_ROUNDER -> "Навигация по $year году"
        }
        val gpaStr = formatTwoDecimals(topSubject.averageGpa)
        val blurb = "Главный герой — $studentName. За $year год пройдено $controlWorksCount контрольных, " +
            "предмет «${topSubject.subject}» взят на $gpaStr, а пик активности пришёлся на ${peakMonth.fullName.lowercase()}."
        return WrappedBookSummary(
            title = title,
            subtitle = "Издание $year • ${archetype.bookGenre}",
            blurb = blurb,
            pagesCount = totalMarks.coerceAtLeast(100)
        )
    }

    private data class Tuple5<A, B, C, D, E>(
        val first: A,
        val second: B,
        val third: C,
        val fourth: D,
        val fifth: E
    )
}
