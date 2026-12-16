package io.gitlab.icestom.icestom.timetrial.assist;

/**
 * How a player is running a time-trial track.
 *
 * <ul>
 *   <li>{@link #TIME_TRIAL}: the normal run; the only mode whose laps are saved.</li>
 *   <li>{@link #ALL_JUMP}: a full lap with personal checkpoints. The lap is real (its checkpoints are tracked and it
 *       can finish) but is marked {@linkplain io.gitlab.icestom.icestom.timetrial.lap.TimedLap#isAssisted() assisted}
 *       and is never saved.</li>
 *   <li>{@link #PRACTICE}: personal checkpoints and a running clock, no lap at all.</li>
 * </ul>
 */
public enum RunMode {
    TIME_TRIAL,
    ALL_JUMP,
    PRACTICE;

    public boolean assisted() {
        return this != TIME_TRIAL;
    }
}
