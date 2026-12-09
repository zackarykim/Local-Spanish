package com.localspanish.accelerator.domain.lesson

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LessonPlannerTest {
    @Test
    fun `twelve items are split into four escalating stages`() {
        assertEquals(12, LessonPlanner.ITEMS_PER_SESSION)
        assertEquals(LessonPlanner.LessonStage.BLIND_LISTENING, LessonPlanner.stageForItemNumber(1))
        assertEquals(LessonPlanner.LessonStage.BLIND_LISTENING, LessonPlanner.stageForItemNumber(4))
        assertEquals(LessonPlanner.LessonStage.SHADOWING, LessonPlanner.stageForItemNumber(5))
        assertEquals(LessonPlanner.LessonStage.SHADOWING, LessonPlanner.stageForItemNumber(7))
        assertEquals(LessonPlanner.LessonStage.CLOZE_RECALL, LessonPlanner.stageForItemNumber(8))
        assertEquals(LessonPlanner.LessonStage.CLOZE_RECALL, LessonPlanner.stageForItemNumber(10))
        assertEquals(LessonPlanner.LessonStage.MICRO_RESPONSE, LessonPlanner.stageForItemNumber(11))
        assertEquals(LessonPlanner.LessonStage.MICRO_RESPONSE, LessonPlanner.stageForItemNumber(12))
        assertEquals(1..4, LessonPlanner.itemRange(LessonPlanner.LessonStage.BLIND_LISTENING))
        assertEquals(5..7, LessonPlanner.itemRange(LessonPlanner.LessonStage.SHADOWING))
        assertEquals(8..10, LessonPlanner.itemRange(LessonPlanner.LessonStage.CLOZE_RECALL))
        assertEquals(11..12, LessonPlanner.itemRange(LessonPlanner.LessonStage.MICRO_RESPONSE))
    }

    @Test
    fun `FSRS grading is Stage 1 only`() {
        assertTrue(LessonPlanner.canRateFsrs(LessonPlanner.LessonStage.BLIND_LISTENING))
        assertFalse(LessonPlanner.canRateFsrs(LessonPlanner.LessonStage.SHADOWING))
        assertFalse(LessonPlanner.canRateFsrs(LessonPlanner.LessonStage.CLOZE_RECALL))
        assertFalse(LessonPlanner.canRateFsrs(LessonPlanner.LessonStage.MICRO_RESPONSE))
    }
}
