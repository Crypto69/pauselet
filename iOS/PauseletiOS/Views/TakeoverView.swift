import SwiftUI
import ReminderCore
import ReminderUI

/// The full-screen acknowledgment view for `.critical` reminders — the ported
/// macOS `CriticalOverlayView`. On iOS it appears when a fire happens with the
/// app frontmost, or one tap after the system alarm's "Open" button.
///
/// Design intent is unchanged: this interrupts someone who is concentrating,
/// so it is calm rather than alarming — dark, soft, and unhurried. A reminder
/// with an activity duration runs a countdown, which turns "stop working"
/// into a concrete, finite thing to do. An exercise reminder lists its
/// exercises with Start and Cancel on each; the buttons stay pinned beneath
/// however long the list is.
///
/// Every exercise is *coached* rather than ticked: Start runs the shared
/// `ExerciseSession` timeline, a ring counts the current hold, rep or rest
/// down, and — with the voice coach on — each phase is spoken before it is
/// timed. Start All runs the whole list in sequence with the reminder's rest
/// between exercises.
struct TakeoverView: View {
    let item: AppModel.TakeoverItem
    /// The answer, and whether the person gave it (false when the countdown
    /// finished the takeover by itself).
    let onAction: (AppModel.TakeoverAction, _ byPerson: Bool) -> Void

    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var engine: ReminderEngine
    @EnvironmentObject private var speech: SpeechCoach
    @StateObject private var coach: ExerciseCoach

    @State private var remaining: Int
    @State private var hasStarted = false
    @State private var appeared = false
    /// Whether the countdown chimes at zero: sounds on, and the reminder not
    /// set to None. Resolved once, like the voice, when the takeover appears.
    private let playsChime: Bool

    private var reminder: Reminder { item.reminder }

    init(
        item: AppModel.TakeoverItem,
        settings: ReminderCore.Settings,
        speech: SpeechCoach,
        onAction: @escaping (AppModel.TakeoverAction, _ byPerson: Bool) -> Void
    ) {
        self.item = item
        self.onAction = onAction
        _remaining = State(initialValue: item.reminder.activityDurationSeconds ?? 0)
        playsChime = settings.playsSound(for: item.reminder)
        // The voice is resolved once, when the takeover appears: a coach built
        // without speech never announces, which is exactly what the setting
        // means. Rate and voice are pushed onto the shared synthesizer here so
        // the coach and the Settings Test button always agree.
        if settings.voiceCoachEnabled {
            speech.voiceIdentifier = settings.voiceCoachVoiceIdentifier
            speech.rate = settings.voiceCoachRate
        }
        _coach = StateObject(wrappedValue: ExerciseCoach(
            exercises: item.reminder.exercises ?? [],
            restBetweenExercisesSeconds: item.reminder.restBetweenExercisesSeconds ?? 0,
            settings: settings,
            speech: settings.voiceCoachEnabled ? speech : nil
        ))
    }

    /// A soft red glow feathering in from every edge of the screen: the
    /// Critical tier's colour, saying "critical" without an alarm-red
    /// backdrop. Static, so it adds no motion at the edge of vision. Narrower
    /// than the Mac's, which has a whole display to spread over. The band
    /// starts off-screen so it is brightest at the edge, not a little way in.
    private var criticalEdgeGlow: some View {
        Rectangle()
            .strokeBorder(PriorityDot.color(for: .critical).opacity(0.28), lineWidth: 40)
            .padding(-36)
            .blur(radius: 16)
            .ignoresSafeArea()
            .allowsHitTesting(false)
            .accessibilityHidden(true)
    }

    private var hasCountdown: Bool { (reminder.activityDurationSeconds ?? 0) > 0 }

    /// How firmly this takeover holds the screen right now. `Scheduler`
    /// decides from the reminder; a preview is never held.
    private var lockLevel: TakeoverDismissal {
        item.isPreview ? .anytime : Scheduler.dismissal(for: reminder)
    }

    private var canFinish: Bool { Scheduler.canFinish(lockLevel, remaining: remaining) }
    private var canSnooze: Bool { Scheduler.canSnooze(lockLevel, remaining: remaining) }

    /// What the held buttons are waiting for, or what a preview would hold.
    /// iOS cannot stop the Home gesture and does not try: leaving keeps the
    /// reminder on the Lock Screen, and this says so.
    private var lockHint: String? {
        switch (lockLevel, canFinish) {
        case (.locked, false):
            return "Unlocks when the timer ends. Leaving the app keeps it on the Lock Screen."
        case (.snoozeOnly, false):
            return "Done unlocks when the timer ends."
        default:
            let real = Scheduler.dismissal(for: reminder)
            guard item.isPreview, real != .anytime else { return nil }
            return "Preview: would be \(real == .locked ? "locked" : "Done-locked") "
                + "for \(timeString(reminder.activityDurationSeconds ?? 0))."
        }
    }

    /// A button's face, with a lock while the timer holds it.
    private func buttonLabel(_ title: String, locked: Bool) -> some View {
        HStack(spacing: 6) {
            if locked {
                Image(systemName: "lock.fill")
                    .font(.system(size: 14, weight: .semibold))
            }
            Text(title)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 15)
    }

    private var progress: Double {
        guard let total = reminder.activityDurationSeconds, total > 0 else { return 0 }
        return 1 - (Double(remaining) / Double(total))
    }

    var body: some View {
        ZStack {
            // A deep, soft backdrop rather than a harsh alert colour.
            LinearGradient(
                colors: [
                    Color(red: 0.04, green: 0.09, blue: 0.11),
                    Color(red: 0.02, green: 0.05, blue: 0.07),
                ],
                startPoint: .top,
                endPoint: .bottom
            )
            .ignoresSafeArea()

            ScrollView {
                VStack(spacing: 30) {
                    Image(systemName: reminder.symbolName)
                        .font(.system(size: 64, weight: .light))
                        .foregroundStyle(Color(red: 0.62, green: 0.89, blue: 0.85))
                        .symbolRenderingMode(.hierarchical)
                        .padding(.top, 40)

                    VStack(spacing: 12) {
                        Text(reminder.title)
                            .font(.system(size: 34, weight: .semibold, design: .rounded))
                            .foregroundStyle(.white)
                            .multilineTextAlignment(.center)

                        if !reminder.message.isEmpty {
                            Text(reminder.message)
                                .font(.system(size: 18, weight: .regular, design: .rounded))
                                .foregroundStyle(.white.opacity(0.76))
                                .multilineTextAlignment(.center)
                                .lineSpacing(4)
                        }
                    }
                    .padding(.horizontal, 28)

                    if let session = coach.session {
                        coachPanel(session)
                    } else if coach.suggestedExerciseID != nil {
                        // The style adds no padding of its own, like Done and
                        // Snooze below; bare labels left these text-tight.
                        HStack(spacing: 12) {
                            Button(action: coach.startSuggested) {
                                Text("Start")
                                    .frame(maxWidth: .infinity)
                                    .padding(.vertical, 12)
                            }
                            .buttonStyle(TakeoverButtonStyle(kind: .primary))
                            .accessibilityIdentifier("takeoverCoachStart")
                            if coach.canStartAll {
                                // Runs every exercise still to do, in order,
                                // with the reminder's rest between them.
                                Button(action: coach.startAll) {
                                    Text("Start All")
                                        .frame(maxWidth: .infinity)
                                        .padding(.vertical, 12)
                                }
                                .buttonStyle(TakeoverButtonStyle(kind: .secondary))
                                .accessibilityIdentifier("takeoverCoachStartAll")
                            }
                        }
                        .frame(maxWidth: coach.canStartAll ? 320 : 200)
                    }

                    if let exercises = reminder.exercises, !exercises.isEmpty {
                        exerciseList(exercises)
                    }

                    // The activity timer keeps running behind the coach; it is
                    // hidden while a session is up so the eye has one place to
                    // look, and comes back when the session ends.
                    if hasCountdown, coach.session == nil {
                        countdown
                    }
                }
                .padding(.bottom, 24)
                .opacity(appeared ? 1 : 0)
                .scaleEffect(appeared ? 1 : 0.97)
            }
            .scrollBounceBehavior(.basedOnSize)
            // Pinned under the content so a long exercise list never scrolls
            // Done out of reach; for a plain reminder it reads the same as
            // before.
            .safeAreaInset(edge: .bottom) {
                VStack(spacing: 12) {
                    // The guard in each action is belt and braces beside
                    // `.disabled`: a held screen can never be left by a tap
                    // however the button is reached.
                    Button {
                        guard canFinish else { return }
                        coach.shutDown()
                        onAction(.complete, true)
                    } label: {
                        buttonLabel(doneTitle, locked: !canFinish)
                    }
                    .buttonStyle(TakeoverButtonStyle(kind: .primary))
                    .disabled(!canFinish)
                    .accessibilityIdentifier("takeoverDone")

                    Button {
                        guard canSnooze else { return }
                        coach.shutDown()
                        onAction(.snooze, true)
                    } label: {
                        buttonLabel("Snooze", locked: !canSnooze)
                    }
                    .buttonStyle(TakeoverButtonStyle(kind: .secondary))
                    .disabled(!canSnooze)
                    .accessibilityIdentifier("takeoverSnooze")

                    if let lockHint {
                        Text(lockHint)
                            .font(.footnote)
                            .foregroundStyle(.white.opacity(0.5))
                            .multilineTextAlignment(.center)
                            .accessibilityIdentifier("takeoverLockHint")
                    }
                }
                .padding(.horizontal, 36)
                .padding(.top, 14)
                .padding(.bottom, 24)
                .background(
                    LinearGradient(
                        colors: [
                            Color(red: 0.02, green: 0.05, blue: 0.07).opacity(0),
                            Color(red: 0.02, green: 0.05, blue: 0.07),
                        ],
                        startPoint: .top,
                        endPoint: UnitPoint(x: 0.5, y: 0.25)
                    )
                    .ignoresSafeArea()
                )
                .opacity(appeared ? 1 : 0)
            }

            // On top rather than under the content: the pinned button bar's
            // opaque fade would otherwise hide the glow along the bottom.
            criticalEdgeGlow
        }
        .interactiveDismissDisabled()
        .onAppear {
            withAnimation(.easeOut(duration: 0.45)) { appeared = true }
            if hasCountdown { hasStarted = true }
        }
        .onDisappear { coach.shutDown() }
        // Leaving the foreground pauses a running hold rather than letting it
        // complete in someone's pocket; see `ExerciseCoach.sceneDidLeave`.
        .onChange(of: model.isActive) { _, active in
            if !active { coach.sceneDidLeave() }
        }
        // The countdown ticks only while there is one to run, and the ticker
        // lives with the view rather than being recreated on every body pass.
        .task(id: hasStarted) {
            guard hasCountdown, hasStarted else { return }
            // Derived from the clock rather than counted per sleep, so the
            // minutes spent with the phone locked mid-tilt still count.
            let deadline = Date().addingTimeInterval(TimeInterval(remaining))
            while !Task.isCancelled, remaining > 0 {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                guard !Task.isCancelled else { return }
                remaining = max(0, Int(deadline.timeIntervalSinceNow.rounded(.up)))
                if remaining == 0 {
                    // The activity is finished; let the user hear that before
                    // it closes.
                    if playsChime { Sounds.play(named: Sounds.countdownComplete) }
                    // The activity's end is the point: hand the screen back
                    // as if Done had been tapped — unless the coach is
                    // mid-hold, in which case the user finishes when the set
                    // does. Dismissing the cover cancels this task, so a
                    // Done tapped during the pause is not answered twice.
                    if Scheduler.finishesAutomatically(reminder), coach.session?.isLive != true {
                        try? await Task.sleep(
                            nanoseconds: UInt64(Scheduler.autoFinishDelay * 1_000_000_000)
                        )
                        guard !Task.isCancelled else { return }
                        coach.shutDown()
                        onAction(.complete, false)
                    }
                }
            }
        }
    }

    private var doneTitle: String {
        hasCountdown && hasStarted && remaining > 0 ? "Finish Early" : "Done"
    }

    private func exerciseList(_ exercises: [Exercise]) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(progressCaption(of: exercises))
                .font(.system(size: 13))
                .foregroundStyle(.white.opacity(0.5))
                .frame(maxWidth: .infinity)

            ForEach(Array(exercises.enumerated()), id: \.element.id) { index, exercise in
                ExerciseOverlayRow(
                    exercise: exercise,
                    index: index,
                    showsIndex: false,
                    coachState: coach.rowState(for: exercise.id),
                    onStart: { coach.start(exercise.id) },
                    onCancel: { coach.cancel(exercise.id) }
                )
                .accessibilityIdentifier("takeoverExercise-\(index)")
            }
        }
        .padding(.horizontal, 24)
    }

    /// "2 of 5 done", plus the cancelled tally once there is one, so a
    /// skipped exercise does not read as an unfinished one.
    private func progressCaption(of exercises: [Exercise]) -> String {
        let done = "\(coach.completedExerciseIDs.count) of \(exercises.count) done"
        let cancelled = coach.cancelledExerciseIDs.count
        return cancelled > 0 ? done + " · \(cancelled) skipped" : done
    }

    // MARK: - Coach panel

    /// The running session: a ring counting down the current hold or rest,
    /// which set and rep it is, and the controls. Takes the activity ring's
    /// slot so the eye has one place to look. The Mac's Space/N/X keys become
    /// touch targets here.
    private func coachPanel(_ session: ExerciseSession) -> some View {
        let phase = session.phase(at: coach.now)
        let isPaused = session.state == .paused
        let isComplete = session.state == .completed
        let (remainingSeconds, progress): (Int, Double) = {
            if case let .phase(_, remaining, progress) = session.position(at: coach.now) {
                return (Int(remaining.rounded(.up)), progress)
            }
            return (0, 1)
        }()

        return VStack(spacing: 18) {
            ZStack {
                Circle()
                    .stroke(Color.white.opacity(0.12), lineWidth: 8)
                Circle()
                    .trim(from: 0, to: progress)
                    .stroke(
                        ExerciseOverlayRow.doneColor,
                        style: StrokeStyle(lineWidth: 8, lineCap: .round)
                    )
                    .rotationEffect(.degrees(-90))
                    .animation(.linear(duration: 0.2), value: progress)

                VStack(spacing: 1) {
                    if isComplete {
                        Image(systemName: "checkmark")
                            .font(.system(size: 40, weight: .medium))
                            .foregroundStyle(ExerciseOverlayRow.doneColor)
                    } else {
                        Text("\(remainingSeconds)")
                            .font(.system(size: 46, weight: .medium, design: .rounded))
                            .monospacedDigit()
                            .foregroundStyle(.white)
                    }
                    Text(isComplete ? "done" : (isPaused ? "paused" : (phase?.label.lowercased() ?? "")))
                        .font(.system(size: 12))
                        .foregroundStyle(.white.opacity(0.5))
                }
            }
            .frame(width: 168, height: 168)
            .opacity(isPaused ? 0.55 : 1)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(coachAccessibilityLabel(
                phase: phase, remaining: remainingSeconds,
                isPaused: isPaused, completionTitle: isComplete ? session.timeline.completionTitle : nil
            ))

            VStack(spacing: 6) {
                Text(isComplete ? session.timeline.completionTitle : (phase?.title ?? ""))
                    .font(.system(size: 24, weight: .semibold, design: .rounded))
                    .foregroundStyle(.white)
                Text(phase?.exerciseName ?? session.timeline.entries.last?.name ?? "")
                    .font(.system(size: 15, weight: .regular, design: .rounded))
                    .foregroundStyle(.white.opacity(0.6))
            }
            .multilineTextAlignment(.center)

            HStack(spacing: 10) {
                if isComplete {
                    if coach.suggestedExerciseID != nil {
                        Button("Start Next", action: coach.startSuggested)
                            .buttonStyle(CoachPillStyle(emphasis: .filled))
                            .accessibilityIdentifier("coachStartNext")
                    }
                    if coach.canStartAll {
                        Button("Start All", action: coach.startAll)
                            .buttonStyle(CoachPillStyle(emphasis: .ghost))
                            .accessibilityIdentifier("coachStartAll")
                    }
                } else {
                    Button(isPaused ? "Resume" : "Pause", action: coach.togglePause)
                        .buttonStyle(CoachPillStyle(emphasis: isPaused ? .filled : .ghost))
                        .accessibilityIdentifier("coachPause")
                    Button("Skip", action: coach.skip)
                        .buttonStyle(CoachPillStyle(emphasis: .ghost))
                        .accessibilityIdentifier("coachSkip")
                    Button("Stop", action: coach.stop)
                        .buttonStyle(CoachPillStyle(emphasis: .ghost))
                        .accessibilityIdentifier("coachStop")
                }
            }
            // The pills size to their content on the Mac's fixed panel; here
            // they share the width so all three stay comfortably tappable.
            .frame(maxWidth: 320)
        }
        .padding(.horizontal, 24)
        .padding(.vertical, 22)
        .frame(maxWidth: .infinity)
        .background(
            RoundedRectangle(cornerRadius: 18, style: .continuous)
                .fill(Color.white.opacity(0.06))
        )
        .overlay(
            RoundedRectangle(cornerRadius: 18, style: .continuous)
                .stroke(Color.white.opacity(0.08), lineWidth: 1)
        )
        .padding(.horizontal, 24)
    }

    /// `completionTitle` is the panel's headline once the run is over — the
    /// same words VoiceOver should read, whether one exercise or all of them.
    private func coachAccessibilityLabel(
        phase: ExercisePhase?, remaining: Int, isPaused: Bool, completionTitle: String?
    ) -> String {
        if let completionTitle { return completionTitle }
        let where_ = phase.map { "\($0.title), \($0.label)" } ?? ""
        let time = "\(ExerciseTimeline.seconds(remaining)) remaining"
        return isPaused ? "Paused. \(where_), \(time)" : "\(where_), \(time)"
    }

    private var countdown: some View {
        ZStack {
            Circle()
                .stroke(Color.white.opacity(0.12), lineWidth: 8)
            Circle()
                .trim(from: 0, to: progress)
                .stroke(
                    ExerciseOverlayRow.doneColor,
                    style: StrokeStyle(lineWidth: 8, lineCap: .round)
                )
                .rotationEffect(.degrees(-90))
                .animation(.linear(duration: 1), value: progress)

            VStack(spacing: 2) {
                Text(timeString(remaining))
                    .font(.system(size: 40, weight: .medium, design: .rounded))
                    .monospacedDigit()
                    .foregroundStyle(.white)
                Text(remaining > 0 ? "remaining" : "complete")
                    .font(.system(size: 12))
                    .foregroundStyle(.white.opacity(0.5))
            }
        }
        .frame(width: 168, height: 168)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(
            remaining > 0
                ? "\(timeString(remaining)) remaining"
                : "Activity complete"
        )
    }

    private func timeString(_ seconds: Int) -> String {
        String(format: "%d:%02d", seconds / 60, seconds % 60)
    }
}

/// Button styling for the dark takeover, where standard controls look wrong.
struct TakeoverButtonStyle: ButtonStyle {
    enum Kind { case primary, secondary }
    let kind: Kind
    /// A held button is dimmed, not hidden: it says what will come back.
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 17, weight: .medium, design: .rounded))
            .foregroundStyle(
                kind == .primary ? Color(red: 0.03, green: 0.12, blue: 0.13) : .white
            )
            .background(
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .fill(
                        kind == .primary
                            ? Color(red: 0.55, green: 0.88, blue: 0.82)
                            : Color.white.opacity(0.13)
                    )
            )
            .overlay(
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .stroke(Color.white.opacity(kind == .primary ? 0 : 0.18), lineWidth: 1)
            )
            .opacity(configuration.isPressed ? 0.75 : (isEnabled ? 1 : 0.45))
            .scaleEffect(configuration.isPressed ? 0.98 : 1)
            .animation(.easeOut(duration: 0.12), value: configuration.isPressed)
    }
}
