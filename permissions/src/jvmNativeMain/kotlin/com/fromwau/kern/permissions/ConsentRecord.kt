package com.fromwau.kern.permissions

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.readText
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The desktop's remembered answers, each entry kept as the file had it; [others] are the file's other fields. */
internal data class ConsentRecord(
    val granted: List<JsonElement>,
    val revoked: List<JsonElement>,
    val others: Map<String, JsonElement>,
) {
    fun consentOf(id: String): Consent? {
        val entry = JsonPrimitive(id)
        return when (entry) {
            in granted -> Consent.Always
            in revoked -> Consent.Deny
            else -> null
        }
    }

    /** This record with [consent] remembered for [id], or nothing remembered for it when null. */
    fun with(
        id: String,
        consent: Consent?,
    ): ConsentRecord {
        val entry = JsonPrimitive(id)
        return copy(
            granted = granted.holding(entry, consent == Consent.Always),
            revoked = revoked.holding(entry, consent == Consent.Deny),
        )
    }

    fun toJson(): String {
        val fields = mapOf(Field.Granted.key to JsonArray(granted), Field.Revoked.key to JsonArray(revoked)) + others
        return pretty.encodeToString(JsonElement.serializer(), JsonObject(fields)) + "\n"
    }

    companion object {
        private val pretty = Json { prettyPrint = true }
        val empty = ConsentRecord(emptyList(), emptyList(), emptyMap())

        /** The record in [file], as [readOrNull] reads it, and empty when it cannot be read. */
        fun read(file: Path): ConsentRecord = readOrNull(file) ?: empty

        /**
         * The record in [file]: empty when it is missing or not a JSON object, null when it cannot be read, and with
         * no entries for a `granted` or `revoked` that is not an array.
         */
        fun readOrNull(file: Path): ConsentRecord? {
            val text = when (val read = file.readText()) {
                is Result.Success -> read.value
                is Result.Error -> return if (read.error is FileError.NotFound) empty else null
            }
            val json = try {
                Json.parseToJsonElement(text)
            } catch (_: SerializationException) {
                return empty
            }
            if (json !is JsonObject) return empty
            return ConsentRecord(
                granted = (json[Field.Granted.key] as? JsonArray).orEmpty(),
                revoked = (json[Field.Revoked.key] as? JsonArray).orEmpty(),
                others = json - Field.Granted.key - Field.Revoked.key,
            )
        }
    }
}

/** The record's fields kern reads and writes, by their names in the file. */
private enum class Field(val key: String) {
    Granted("granted"),
    Revoked("revoked"),
}

private fun List<JsonElement>.holding(
    entry: JsonElement,
    held: Boolean,
): List<JsonElement> = when {
    !held -> filter { it != entry }
    entry in this -> this
    else -> this + entry
}
