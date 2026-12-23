// A: the receiver is a plain MutableMap, as in buildMap.
fun plain(block: MutableMap<String, Any?>.() -> Unit): Map<String, Any?> = buildMap(block)

// B: a scope of kern's own, in which `to` adds a field.
class FieldsScope {
    val map = LinkedHashMap<String, Any?>()
    infix fun String.to(value: Any?) { map[this] = value }
    fun putAll(fields: Map<String, Any?>) { map.putAll(fields) }
}
fun scoped(block: FieldsScope.() -> Unit): Map<String, Any?> = FieldsScope().apply(block).map

// C: values and block under one name.
class Tagged {
    fun fields(vararg fields: Pair<String, Any?>) = "values " + fields.toMap()
    fun fields(block: FieldsScope.() -> Unit) = "block " + scoped(block)
}

fun mdc(): Map<String, Any?> = mapOf("user" to "ada")

fun main() {
    val id = 7
    println("A put:        " + plain { put("job", id); put("worker", 1) })
    println("A set:        " + plain { this["job"] = id })
    println("A to:         " + plain { "job" to id })
    println("A mapOf:      " + plain { mapOf("job" to id) })
    println("B to:         " + scoped { "job" to id; "worker" to 1 })
    println("B if:         " + scoped { "job" to id; if (id > 9) "big" to true })
    println("B putAll:     " + scoped { putAll(mdc()); "job" to id })
    println("B null, list: " + scoped { "a" to null; "l" to listOf(1, 2) })
    println("C values:     " + Tagged().fields("job" to id, "worker" to 1))
    println("C block:      " + Tagged().fields { "job" to id })
}
