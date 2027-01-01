package org.json
class JSONObject { val m = LinkedHashMap<String, String>(); fun put(k: String, v: String) = apply { m[k] = v }; fun getString(k: String) = m[k]!! }
class JSONArray(private val l: List<JSONObject>) { constructor(s: String?) : this(s!!.split("\u0001").filter { it.isNotEmpty() && it != "[]" }.map { e -> JSONObject().also { o -> e.split("\u0002").forEach { p -> o.put(p.substringBefore("="), p.substringAfter("=")) } } })
    fun length() = l.size; fun getJSONObject(i: Int) = l[i]; override fun toString() = l.joinToString("\u0001") { it.m.entries.joinToString("\u0002") { e -> "${e.key}=${e.value}" } } }
