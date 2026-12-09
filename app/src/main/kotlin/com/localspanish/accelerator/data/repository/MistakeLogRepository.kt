package com.localspanish.accelerator.data.repository

import com.localspanish.accelerator.data.db.MistakeLogDao
import com.localspanish.accelerator.data.db.MistakeLogEntity
import com.localspanish.accelerator.domain.ai.TutorReplyDto

class MistakeLogRepository(private val dao: MistakeLogDao) {

    suspend fun recordTutorMistake(
        userSpokenText: String,
        reply: TutorReplyDto,
        sourceScreen: String = "Converse"
    ): Long? {
        val corrected = reply.correctionSpanish?.trim().orEmpty()
        val explanation = reply.explanationShort?.trim().orEmpty()
        if (corrected.isEmpty() && explanation.isEmpty()) return null
        if (userSpokenText.isBlank() && corrected.isEmpty()) return null

        return dao.insert(
            MistakeLogEntity(
                userSpokenText = userSpokenText.trim(),
                correctedSpanishText = corrected.ifEmpty { reply.replySpanish.trim() },
                explanationShort = explanation.ifEmpty { "Gentle recast from local tutor." },
                sourceScreen = sourceScreen,
                createdAt = System.currentTimeMillis(),
                resolved = false
            )
        )
    }

    suspend fun recordMistake(
        userSpokenText: String,
        correctedSpanishText: String,
        explanationShort: String,
        sourceScreen: String
    ): Long = dao.insert(
        MistakeLogEntity(
            userSpokenText = userSpokenText,
            correctedSpanishText = correctedSpanishText,
            explanationShort = explanationShort,
            sourceScreen = sourceScreen,
            createdAt = System.currentTimeMillis(),
            resolved = false
        )
    )

    suspend fun recent(count: Int = 50): List<MistakeLogEntity> = dao.getRecent(count)
    suspend fun markResolved(id: Long) = dao.markResolved(id)
    suspend fun markUnresolved(id: Long) = dao.markUnresolved(id)
}
