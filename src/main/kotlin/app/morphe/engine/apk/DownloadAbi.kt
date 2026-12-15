package app.morphe.engine.apk

internal enum class DownloadAbi(val label: String) {
    ARM64("arm64-v8a"),
    UNIVERSAL("universal with ARM64 support"),
    INDEPENDENT("architecture-independent"),
    X86_64("x86_64"),
    X86("x86"),
    UNKNOWN("unknown architecture"),
    ARM32("armeabi-v7a"),
    UNSUPPORTED("unsupported architecture");

    companion object {
        private val arm64 = token("arm64(?:[-_]v8a)?|aarch64|armv8a?|v8a")
        private val arm32 = token("armeabi[-_]v7a|armv7a?|v7a")
        private val intel64 = token("x86(?:[-_]64)|amd64|x64")
        private val intel32 = token("x86|i[3-6]86")
        private val other = token("x86(?:[-_]64)?|amd64|x64|i[3-6]86|riscv64|mips64?")
        private val universal = token("universal")

        private fun token(pattern: String) =
            Regex("(?i)(?<![a-z0-9])(?:$pattern)(?![a-z0-9])")

        fun hint(value: String?): DownloadAbi {
            val text = value.orEmpty()
            val has64 = arm64.containsMatchIn(text)
            val has32 = arm32.containsMatchIn(text)
            val hasOther = other.containsMatchIn(text)
            return when {
                universal.containsMatchIn(text) -> UNIVERSAL
                has64 && (has32 || hasOther) -> UNIVERSAL
                has64 -> ARM64
                has32 -> ARM32
                intel64.containsMatchIn(text) -> X86_64
                intel32.containsMatchIn(text) -> X86
                hasOther -> UNSUPPORTED
                else -> UNKNOWN
            }
        }

        fun fromLibraries(abis: Set<String>): DownloadAbi = when {
            abis == setOf("arm64-v8a") -> ARM64
            "arm64-v8a" in abis -> UNIVERSAL
            "armeabi-v7a" in abis -> ARM32
            "x86_64" in abis -> X86_64
            "x86" in abis -> X86
            abis.isEmpty() -> INDEPENDENT
            else -> UNSUPPORTED
        }
    }
}
