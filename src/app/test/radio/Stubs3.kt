package android.util
object Log { fun i(t: String, m: String) = 0.also { println("   log: $m") }; fun w(t: String, m: String) = 0.also { println("   log: $m") } }
