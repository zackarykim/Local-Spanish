package com.localspanish.accelerator.domain.lesson

enum class ShadowingWordStatus { MATCHED, MISSED, OFF }

data class ShadowingWordDiff(
    val targetWord: String,
    val spokenWord: String?,
    val status: ShadowingWordStatus
)

data class ShadowingResult(
    val targetWords: List<String>,
    val spokenWords: List<String>,
    val wordDiffs: List<ShadowingWordDiff>,
    val extraSpokenWords: List<String>,
    val matchedCount: Int,
    val missedCount: Int,
    val offCount: Int,
    val accuracyPercent: Int,
    val transcript: String
) {
    val allTargetMatched: Boolean get() = missedCount == 0 && offCount == 0
}

object ShadowingDiff {

    fun diff(targetSpanish: String, spokenTranscript: String): ShadowingResult {
        val targetTokens = SpanishTokenization.wordTokens(targetSpanish)
        val spokenTokens = SpanishTokenization.wordTokens(spokenTranscript)

        val targetOriginal = targetTokens.map { it.text }
        val targetNormalized = targetTokens.map { it.normalized }
        val spokenOriginal = spokenTokens.map { it.text }
        val spokenNormalized = spokenTokens.map { it.normalized }

        val alignment = align(targetNormalized, spokenNormalized)

        val diffs = mutableListOf<ShadowingWordDiff>()
        val extras = mutableListOf<String>()
        var targetIndex = 0
        var spokenIndex = 0

        for (op in alignment) {
            when (op) {
                AlignOp.MATCHED -> {
                    diffs.add(ShadowingWordDiff(targetOriginal[targetIndex], spokenOriginal[spokenIndex], ShadowingWordStatus.MATCHED))
                    targetIndex++
                    spokenIndex++
                }
                AlignOp.OFF -> {
                    diffs.add(ShadowingWordDiff(targetOriginal[targetIndex], spokenOriginal[spokenIndex], ShadowingWordStatus.OFF))
                    targetIndex++
                    spokenIndex++
                }
                AlignOp.MISSED -> {
                    diffs.add(ShadowingWordDiff(targetOriginal[targetIndex], null, ShadowingWordStatus.MISSED))
                    targetIndex++
                }
                AlignOp.EXTRA -> {
                    extras.add(spokenOriginal[spokenIndex])
                    spokenIndex++
                }
            }
        }

        val matched = diffs.count { it.status == ShadowingWordStatus.MATCHED }
        val missed = diffs.count { it.status == ShadowingWordStatus.MISSED }
        val off = diffs.count { it.status == ShadowingWordStatus.OFF }
        val denominator = targetOriginal.size
        val accuracy = if (denominator == 0) 0 else ((matched.toDouble() / denominator) * 100).toInt().coerceIn(0, 100)

        return ShadowingResult(
            targetWords = targetOriginal,
            spokenWords = spokenOriginal,
            wordDiffs = diffs,
            extraSpokenWords = extras,
            matchedCount = matched,
            missedCount = missed,
            offCount = off,
            accuracyPercent = accuracy,
            transcript = spokenTranscript.trim()
        )
    }

    private enum class AlignOp { MATCHED, OFF, MISSED, EXTRA }

    private fun align(target: List<String>, spoken: List<String>): List<AlignOp> {
        val n = target.size
        val m = spoken.size
        val dp = Array(n + 1) { IntArray(m + 1) }

        // Needleman-Wunsch: match +2, mismatch -1, gap -1.
        for (i in 1..n) dp[i][0] = -i
        for (j in 1..m) dp[0][j] = -j

        for (i in 1..n) {
            for (j in 1..m) {
                val diagonalScore = if (target[i - 1] == spoken[j - 1]) 2 else -1
                dp[i][j] = maxOf(
                    dp[i - 1][j - 1] + diagonalScore,
                    dp[i - 1][j] - 1,
                    dp[i][j - 1] - 1
                )
            }
        }

        val ops = mutableListOf<AlignOp>()
        var i = n
        var j = m
        while (i > 0 || j > 0) {
            if (i > 0 && j > 0) {
                val matched = target[i - 1] == spoken[j - 1]
                val diagonalScore = if (matched) 2 else -1
                if (dp[i][j] == dp[i - 1][j - 1] + diagonalScore) {
                    ops.add(if (matched) AlignOp.MATCHED else AlignOp.OFF)
                    i--
                    j--
                    continue
                }
            }
            if (i > 0 && dp[i][j] == dp[i - 1][j] - 1) {
                ops.add(AlignOp.MISSED)
                i--
                continue
            }
            if (j > 0 && dp[i][j] == dp[i][j - 1] - 1) {
                ops.add(AlignOp.EXTRA)
                j--
                continue
            }

            // Safety fallback for numeric tie cases.
            if (i > 0 && j > 0) {
                ops.add(if (target[i - 1] == spoken[j - 1]) AlignOp.MATCHED else AlignOp.OFF)
                i--
                j--
            } else if (i > 0) {
                ops.add(AlignOp.MISSED)
                i--
            } else {
                ops.add(AlignOp.EXTRA)
                j--
            }
        }
        return ops.asReversed()
    }
}
