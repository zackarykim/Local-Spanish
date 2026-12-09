package com.localspanish.accelerator.domain.lesson

object LessonPlanner {
    const val ITEMS_PER_SESSION = 12
    const val STAGE1_ITEMS = 4
    const val STAGE2_ITEMS = 3
    const val STAGE3_ITEMS = 3
    const val STAGE4_ITEMS = 2

    enum class LessonStage {
        BLIND_LISTENING,       // items 1-4, UI index 0-3
        SHADOWING,             // items 5-7, UI index 4-6
        CLOZE_RECALL,          // items 8-10, UI index 7-9
        MICRO_RESPONSE         // items 11-12, UI index 10-11
    }

    fun stageForItemIndex(zeroBasedIndex: Int): LessonStage {
        val i = zeroBasedIndex.coerceIn(0, ITEMS_PER_SESSION - 1)
        return when (i) {
            in 0..3 -> LessonStage.BLIND_LISTENING
            in 4..6 -> LessonStage.SHADOWING
            in 7..9 -> LessonStage.CLOZE_RECALL
            else -> LessonStage.MICRO_RESPONSE
        }
    }

    fun stageForItemNumber(oneBasedItemNumber: Int): LessonStage =
        stageForItemIndex(oneBasedItemNumber - 1)

    fun canRateFsrs(stage: LessonStage): Boolean = stage == LessonStage.BLIND_LISTENING
    fun canRetry(stage: LessonStage): Boolean = stage == LessonStage.SHADOWING || stage == LessonStage.CLOZE_RECALL
    fun stageTitle(stage: LessonStage): String = when (stage) {
        LessonStage.BLIND_LISTENING -> "Stage 1 · Blind Active Listening"
        LessonStage.SHADOWING -> "Stage 2 · Shadowing & Pronunciation"
        LessonStage.CLOZE_RECALL -> "Stage 3 · Cloze Recall"
        LessonStage.MICRO_RESPONSE -> "Stage 4 · Micro-Response Challenge"
    }

    fun itemRange(stage: LessonStage): IntRange = when (stage) {
        LessonStage.BLIND_LISTENING -> 1..4
        LessonStage.SHADOWING -> 5..7
        LessonStage.CLOZE_RECALL -> 8..10
        LessonStage.MICRO_RESPONSE -> 11..12
    }
}
