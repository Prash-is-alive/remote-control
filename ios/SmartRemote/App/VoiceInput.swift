import AVFoundation
import Observation
import Speech

/// Voice input for "Type on TV" (the web app used the Web Speech API). Uses on-device recognition when
/// available. The final transcript is handed to `onFinal`, which types it on the TV and presses Enter.
@Observable
final class VoiceInput {
    private(set) var isListening = false
    private(set) var partial = ""
    private(set) var message: String?

    @ObservationIgnored private let engine = AVAudioEngine()
    @ObservationIgnored private var task: SFSpeechRecognitionTask?
    @ObservationIgnored private var request: SFSpeechAudioBufferRecognitionRequest?
    @ObservationIgnored private var onFinal: ((String) -> Void)?

    func toggle(onFinal: @escaping (String) -> Void) {
        if isListening {
            finish()
        } else {
            Task { await start(onFinal: onFinal) }
        }
    }

    private func start(onFinal: @escaping (String) -> Void) async {
        message = nil
        let speech = await withCheckedContinuation { continuation in
            SFSpeechRecognizer.requestAuthorization { continuation.resume(returning: $0) }
        }
        guard speech == .authorized else {
            message = "Allow Speech Recognition for Remote in Settings to use voice input."
            return
        }
        guard await AVAudioApplication.requestRecordPermission() else {
            message = "Allow the microphone for Remote in Settings to use voice input."
            return
        }
        guard let recognizer = SFSpeechRecognizer(locale: .current) ?? SFSpeechRecognizer(), recognizer.isAvailable else {
            message = "Voice input isn't available right now."
            return
        }

        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.record, mode: .measurement, options: .duckOthers)
            try session.setActive(true, options: .notifyOthersOnDeactivation)

            let request = SFSpeechAudioBufferRecognitionRequest()
            request.shouldReportPartialResults = true
            request.requiresOnDeviceRecognition = recognizer.supportsOnDeviceRecognition
            self.request = request
            self.onFinal = onFinal

            let input = engine.inputNode
            let format = input.outputFormat(forBus: 0)
            nonisolated(unsafe) let tapRequest = request
            input.installTap(onBus: 0, bufferSize: 1024, format: format) { @Sendable buffer, _ in
                tapRequest.append(buffer)
            }
            engine.prepare()
            try engine.start()

            task = recognizer.recognitionTask(with: request) { @Sendable [weak self] result, error in
                let text = result?.bestTranscription.formattedString
                let isFinal = result?.isFinal ?? false
                let failed = error != nil
                Task { @MainActor in
                    guard let self else { return }
                    if let text { self.partial = text }
                    if isFinal || failed { self.complete() }
                }
            }
            isListening = true
            partial = ""
        } catch {
            message = "Could not start voice input."
            stop()
        }
    }

    /// Stop listening and use what was heard so far.
    func finish() {
        request?.endAudio()
        complete()
    }

    private func complete() {
        guard isListening else { return }
        let text = partial.trimmingCharacters(in: .whitespacesAndNewlines)
        stop()
        if text.isEmpty {
            message = "Didn't catch that. Try again."
        } else {
            message = "Heard: “\(text)”"
            onFinal?(text)
        }
        onFinal = nil
    }

    /// Stop without sending anything (app going to the background, sheet closing).
    func stop() {
        if engine.isRunning {
            engine.stop()
            engine.inputNode.removeTap(onBus: 0)
        }
        task?.cancel()
        task = nil
        request = nil
        isListening = false
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }
}
