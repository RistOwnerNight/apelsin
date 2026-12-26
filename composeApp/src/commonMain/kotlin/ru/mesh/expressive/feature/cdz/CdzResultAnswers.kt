package ru.mesh.expressive.feature.cdz

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Чистый разбор ответов для экрана результата ЦДЗ.
 */

/**
 * Безопасное чтение строкового значения из JsonElement.
 *
 * Отсекает `JsonNull`, пустые строки и строковую заглушку `"null"`,
 * чтобы поля вида `{"number":null}` / `{"string":null}` не попадали
 * в экран результата как «Правильный ответ: null».
 */
internal fun visibleJsonString(value: JsonElement?): String? {
    if (value == null || value is JsonNull) return null
    val prim = value as? JsonPrimitive ?: return null
    val raw = prim.contentOrNull?.trim() ?: return null
    if (raw.isEmpty() || raw.equals("null", ignoreCase = true)) return null
    return raw
}

internal fun JsonObject.visibleString(key: String): String? {
    if (!has(key) || isNull(key)) return null
    return visibleJsonString(this[key])
}

internal fun JsonArray.visibleString(index: Int): String? {
    if (index !in indices) return null
    val el = this[index]
    if (el is JsonNull) return null
    return visibleJsonString(el)
}

/** Все значения `answer/number`, `answer/string` и `answer/free`. */
fun textAnswers(answer: JsonObject?): List<String> {
    if (answer == null) return emptyList()
    val result = linkedSetOf<String>()
    answer.optJSONArray("string")?.let { array ->
        for (index in 0 until array.size) {
            array.visibleString(index)?.let(result::add)
        }
    }
    answer.optJSONArray("number")?.let { array ->
        for (index in 0 until array.size) {
            array.visibleString(index)?.let(result::add)
        }
    }
    if (result.isEmpty()) {
        answer.visibleString("number")?.let(result::add)
        answer.visibleString("string")?.let(result::add)
    }
    return result.toList()
}

data class CdzGapPosition(
    val id: String,
    val textId: String,
    val position: Int,
)

data class CdzGapAnswer(
    val index: Int,
    val values: List<String>,
    val positionId: String = "",
    val textId: String = "",
    val position: Int = -1,
)

fun gapPositions(positions: JsonArray?): List<CdzGapPosition> {
    if (positions == null) return emptyList()
    return (0 until positions.size).mapNotNull { index ->
        val position = positions.optJSONObject(index) ?: return@mapNotNull null
        val id = position.visibleString("position_id").orEmpty()
        if (id.isBlank()) {
            null
        } else {
            CdzGapPosition(
                id = id,
                textId = position.visibleString("text_id").orEmpty(),
                position = position.optInt("position", -1),
            )
        }
    }
}

fun gapPositions(answer: JsonObject?): List<CdzGapPosition> =
    gapPositions(answer?.optJSONArray("text_position"))

/** Ответы `answer/gap/text/input` в порядке пропусков из `answer.text_position`. */
fun gapAnswers(answer: JsonObject?, positions: JsonArray?): List<CdzGapAnswer> {
    val items = answer?.optJSONArray("text_input_answer") ?: return emptyList()
    val ordered = gapPositions(positions)
    val order = ordered.withIndex().associate { (index, position) -> position.id to index }

    val grouped = linkedMapOf<String, LinkedHashSet<String>>()
    val extra = linkedMapOf<String, LinkedHashSet<String>>()
    for (index in 0 until items.size) {
        val item = items.optJSONObject(index) ?: continue
        val positionId = item.visibleString("position_id").orEmpty()
        val strings = item.optJSONArray("input_strings") ?: continue
        val key = positionId.ifBlank { "item-$index" }
        val target = if (order.isEmpty() || order.containsKey(positionId)) grouped else extra
        for (stringIndex in 0 until strings.size) {
            val value = strings.visibleString(stringIndex) ?: continue
            target.getOrPut(key) { linkedSetOf() }.add(value)
        }
    }

    if (order.isEmpty()) {
        return grouped.values.mapIndexed { index, values ->
            CdzGapAnswer(index = index, values = values.toList())
        }
    }

    val result = mutableListOf<CdzGapAnswer>()
    order.forEach { (positionId, index) ->
        val position = ordered[index]
        result += CdzGapAnswer(
            index = index,
            values = grouped[positionId]?.toList().orEmpty(),
            positionId = positionId,
            textId = position.textId,
            position = position.position,
        )
    }
    var nextIndex = order.size
    extra.values.forEach { values ->
        result += CdzGapAnswer(index = nextIndex++, values = values.toList())
    }
    return result
}

data class CdzImagePosition(
    val id: String,
    val number: Int,
)

fun imageGapPositions(answer: JsonObject): List<CdzImagePosition> {
    val positions = answer.optJSONArray("image_gaps_positions") ?: return emptyList()
    return (0 until positions.size).mapNotNull { index ->
        val position = positions.optJSONObject(index) ?: return@mapNotNull null
        val id = position.visibleString("position_id").orEmpty()
        if (id.isBlank()) null else CdzImagePosition(id = id, number = index + 1)
    }
}

fun imageGapSelection(
    answer: JsonObject?,
    positions: List<CdzImagePosition>,
): List<Int> {
    val ids = answer?.optJSONArray("position_ids") ?: return emptyList()
    val byId = positions.associate { it.id to it.number }
    return (0 until ids.size)
        .mapNotNull { index -> byId[ids.visibleString(index) ?: return@mapNotNull null] }
        .distinct()
        .sorted()
}

/** Правильный ответ из фидбека или из `answer`. */
fun visibleCorrectAnswer(answer: JsonObject, feedback: JsonObject?): JsonObject? {
    if (feedback?.optBoolean("hideCorrectAnswer", false) == true ||
        feedback?.optBoolean("hide_correct_answer", false) == true
    ) {
        return null
    }
    val candidates = listOf(
        feedback?.optJSONObject("correct_answer"),
        feedback?.optJSONObject("correctAnswer"),
        feedback?.optJSONObject("right_answer"),
        feedback?.optJSONObject("answer"),
        answer.optJSONObject("reference_right_answer"),
        answer.optJSONObject("right_answer"),
        answer.optJSONObject("correct_answer"),
        answer.optJSONObject("correctAnswer"),
    )
    return candidates.firstOrNull { hasVisibleAnswer(it) }
}

/** Строковые значения для неизвестного типа ответа. */
fun resultTextValues(answer: JsonObject?): List<String> {
    if (answer == null) return emptyList()
    val result = linkedSetOf<String>()

    fun walk(value: JsonElement?, emit: Boolean) {
        when (value) {
            null, is JsonNull -> Unit
            is JsonPrimitive -> if (emit) {
                value.contentOrNull?.trim()
                    ?.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
                    ?.let(result::add)
            }
            is JsonArray -> value.forEach { walk(it, emit) }
            is JsonObject -> value.forEach { (key, element) ->
                if (key == "id" || key.endsWith("_id") || key.endsWith("_ids") ||
                    key == "ids" || key == "ids_order" || key == "@answer_type"
                ) {
                    return@forEach
                }
                walk(element, emit || key in resultTextKeys)
            }
        }
    }

    walk(answer, emit = false)
    return result.sorted()
}

private val resultTextKeys = setOf("text", "string", "number", "value", "answer", "description", "caption")

/**
 * Будет ли [payload] что-то рисовать в `ResultAnswerPayload`.
 *
 * Одного `hasVisibleAnswer` мало: например, `{"ids":["unknown"]}` проходит
 * проверку, но ни один вариант не находится в `answer.options` и блок
 * «Ваш ответ»/«Правильный ответ» остаётся пустым.
 */
fun hasRenderableAnswer(answer: JsonObject, payload: JsonObject?): Boolean {
    if (payload == null || !hasVisibleAnswer(payload)) return false
    val type = answerType(answer).ifBlank { payload.visibleString("@answer_type").orEmpty() }
    val options = parseOptions(answer)
    val optionById = options.associateBy { it.id }

    fun optionVisible(option: CdzOption?): Boolean {
        if (option == null) return false
        return option.label().isNotBlank() ||
            option.imageUrl.isNotBlank() ||
            option.video != null
    }

    fun idArray(array: JsonArray?): List<String> {
        if (array == null) return emptyList()
        return (0 until array.size).mapNotNull { array.visibleString(it) }
    }

    return when (type) {
        "answer/single", "answer/multiple" -> {
            val ids = buildList {
                addAll(idArray(payload.optJSONArray("ids")))
                addAll(idArray(payload.optJSONArray("options_ids")))
                payload.visibleString("id")?.let(::add)
            }.distinct()
            ids.any { optionVisible(optionById[it]) }
        }

        "answer/order" -> idArray(payload.optJSONArray("ids_order"))
            .any { optionVisible(optionById[it]) }

        "answer/order/multiple" -> {
            val groupOptions = parseOrderMultiple(answer).associateBy { it.groupId }
            val grouped = payload.optJSONArray("grouped_options") ?: emptyJsonArray()
            var visible = false
            for (index in 0 until grouped.size) {
                if (visible) break
                val group = grouped.optJSONObject(index) ?: continue
                val groupId = group.visibleString("order_group_id").orEmpty()
                val ids = idArray(group.optJSONArray("ids_order"))
                visible = ids.any { id ->
                    optionVisible(
                        groupOptions[groupId]?.options?.firstOrNull { it.id == id } ?: optionById[id]
                    )
                }
            }
            visible
        }

        "answer/match" -> parseMatch(payload).entries.any { (source, target) ->
            optionVisible(optionById[source]) || optionVisible(optionById[target])
        }

        "answer/groups" -> {
            val grouped = payload.optJSONArray("groups") ?: emptyJsonArray()
            var visible = false
            for (index in 0 until grouped.size) {
                if (visible) break
                val group = grouped.optJSONObject(index) ?: continue
                val groupId = group.visibleString("order_group_id")
                    ?: group.visibleString("group_id").orEmpty()
                val ids = idArray(group.optJSONArray("options_ids") ?: group.optJSONArray("ids"))
                val groupVisible = optionById[groupId]
                    ?.takeIf { it.isGroup }
                    ?.let(::optionVisible) == true
                visible = groupVisible || ids.any { optionVisible(optionById[it]) }
            }
            visible
        }

        "answer/table" -> parseTableValues(payload).isNotEmpty()

        "answer/grid" -> parseGridValues(payload).isNotEmpty()

        "answer/inline/choice/single", "answer/gap/match/text",
        "answer/text/line_highlighting/match" -> {
            val choices = parseInlineChoices(answer)
            val selected = inlineSelections(payload)
            choices.any { choice ->
                val optionId = selected[choice.positionId] ?: return@any false
                val option = choice.options.firstOrNull { it.id == optionId } ?: optionById[optionId]
                optionVisible(option)
            }
        }

        "answer/gap/text/input" -> gapAnswers(payload, answer.optJSONArray("text_position"))
            .any { it.values.isNotEmpty() }

        "answer/gap/match/background/image/selection" -> {
            val positions = imageGapPositions(answer)
            imageGapSelection(payload, positions).isNotEmpty()
        }

        "answer/string/multiple" -> {
            val answers = payload.optJSONArray("answers") ?: emptyJsonArray()
            var visible = false
            for (index in 0 until answers.size) {
                if (visible) break
                val item = answers.optJSONObject(index) ?: continue
                visible = idArray(item.optJSONArray("strings")).isNotEmpty()
            }
            visible
        }

        "answer/number", "answer/number/interval", "answer/string", "answer/free" ->
            textAnswers(payload).isNotEmpty()

        else -> resultTextValues(payload).isNotEmpty()
    }
}
