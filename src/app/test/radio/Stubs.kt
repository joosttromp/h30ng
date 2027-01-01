// Just enough Android for SkyRadio.kt on the JVM.
package android.content
interface SharedPreferences { fun getString(k: String, d: String?): String?; fun contains(k: String): Boolean; fun getInt(k: String, d: Int): Int; fun edit(): Editor
    interface Editor { fun putString(k: String, v: String): Editor; fun putInt(k: String, v: Int): Editor; fun remove(k: String): Editor; fun commit(): Boolean } }
class Context { companion object { const val MODE_PRIVATE = 0 }
    val m = java.util.concurrent.ConcurrentHashMap<String, String>()
    fun getSharedPreferences(n: String, i: Int) = object : SharedPreferences {
        override fun getString(k: String, d: String?) = m[k] ?: d
        override fun getInt(k: String, d: Int) = m[k]?.toInt() ?: d
        override fun contains(k: String) = m.containsKey(k)
        override fun edit() = object : SharedPreferences.Editor { val o = ArrayList<() -> Unit>()
            override fun putString(k: String, v: String) = apply { o += { m[k] = v } }
            override fun putInt(k: String, v: Int) = putString(k, "$v")
            override fun remove(k: String) = apply { o += { m.remove(k) } }
            override fun commit(): Boolean { o.forEach { it() }; return true } } } }
