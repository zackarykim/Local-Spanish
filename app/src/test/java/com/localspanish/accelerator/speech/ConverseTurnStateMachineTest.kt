package com.localspanish.accelerator.speech

import org.junit.Assert.assertEquals
import org.junit.Test

class ConverseTurnStateMachineTest {
    @Test
    fun `Silero VAD turn loops through listening thinking speaking listening`() {
        val machine = ConverseTurnStateMachine()
        assertEquals(ConversePhase.PAUSED, machine.phase)

        machine.start()
        assertEquals(ConversePhase.LISTENING, machine.phase)

        machine.turnFinalized() // natural pause / VAD speech segment completed
        assertEquals(ConversePhase.THINKING, machine.phase)

        machine.replyReceived()
        assertEquals(ConversePhase.SPEAKING, machine.phase)

        machine.speechFinished()
        assertEquals(ConversePhase.LISTENING, machine.phase)
    }

    @Test
    fun `interrupt cancels speaking or thinking back to listening`() {
        val machine = ConverseTurnStateMachine()
        machine.start(); machine.turnFinalized(); machine.replyReceived()
        machine.interruptSpeaking()
        assertEquals(ConversePhase.LISTENING, machine.phase)

        machine.turnFinalized(); machine.interruptSpeaking()
        assertEquals(ConversePhase.LISTENING, machine.phase)
    }

    @Test
    fun `pause stops reactive loop`() {
        val machine = ConverseTurnStateMachine()
        machine.start(); machine.pause()
        assertEquals(ConversePhase.PAUSED, machine.phase)
    }
}
