package com.localspanish.accelerator.speech

class ConverseTurnStateMachine {
    var phase: ConversePhase = ConversePhase.PAUSED
        private set

    fun start() { phase = ConversePhase.LISTENING }
    fun pause() { phase = ConversePhase.PAUSED }
    fun turnFinalized() { if (phase == ConversePhase.LISTENING) phase = ConversePhase.THINKING }
    fun replyReceived() { if (phase == ConversePhase.THINKING) phase = ConversePhase.SPEAKING }
    fun speechFinished() { if (phase == ConversePhase.SPEAKING) phase = ConversePhase.LISTENING }
    fun interruptSpeaking() { if (phase == ConversePhase.SPEAKING || phase == ConversePhase.THINKING) phase = ConversePhase.LISTENING }
}
