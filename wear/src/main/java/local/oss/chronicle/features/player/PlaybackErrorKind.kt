package local.oss.chronicle.features.player

/** Which user-facing message a playback error broadcast from the player service maps to. */
enum class PlaybackErrorKind {
    OUT_OF_MEMORY,
    NOT_FOUND,
    UNAVAILABLE,
    UNAUTHORIZED,
    OTHER,
    ;

    companion object {
        /**
         * Out-of-memory wins over everything: its raw exception message is meaningless to a
         * listener, and the service flags it explicitly rather than leaving us to string-match.
         */
        fun classify(
            message: String?,
            isOutOfMemory: Boolean,
        ): PlaybackErrorKind =
            when {
                isOutOfMemory -> OUT_OF_MEMORY
                message == null -> OTHER
                message.contains("404") -> NOT_FOUND
                message.contains("503") -> UNAVAILABLE
                message.contains("401") -> UNAUTHORIZED
                else -> OTHER
            }
    }
}
