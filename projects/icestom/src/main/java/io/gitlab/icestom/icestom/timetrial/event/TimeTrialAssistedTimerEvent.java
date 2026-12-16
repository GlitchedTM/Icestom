package io.gitlab.icestom.icestom.timetrial.event;

import io.gitlab.icestom.icestom.timetrial.TimeTrialingInstance;
import io.gitlab.icestom.icestom.timetrial.assist.RunMode;
import io.gitlab.icestom.icestom.timetrial.lap.TimedLap;
import net.minestom.server.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Fired every tick for a player in an assisted mode, the counterpart of {@link TimeTrialLapTimerEvent}.
 *
 * <p>{@code elapsedMs} never resets on a checkpoint save or return. In {@link RunMode#PRACTICE} it runs from entering
 * the mode, boat or no boat. In {@link RunMode#ALL_JUMP} it is the lap's time including the time spent returning to
 * checkpoints, and 0 before the start line ({@code lap} is null then).</p>
 */
public class TimeTrialAssistedTimerEvent implements TimeTrialEvent {
    @NotNull private final TimeTrialingInstance instance;
    @NotNull private final Player player;
    @NotNull private final RunMode mode;
    @Nullable private final TimedLap lap;
    private final long elapsedMs;

    public TimeTrialAssistedTimerEvent(@NotNull TimeTrialingInstance instance, @NotNull Player player,
                                       @NotNull RunMode mode, @Nullable TimedLap lap, long elapsedMs) {
        this.instance = instance;
        this.player = player;
        this.mode = mode;
        this.lap = lap;
        this.elapsedMs = elapsedMs;
    }

    @Override
    public @NotNull TimeTrialingInstance getInstance() { return instance; }

    @Override
    public @NotNull Player getPlayer() { return player; }

    public @NotNull RunMode getMode() { return mode; }

    public @Nullable TimedLap getLap() { return lap; }

    public long getElapsedMs() { return elapsedMs; }
}
