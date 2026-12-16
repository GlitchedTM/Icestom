package io.gitlab.icestom.icestom.timetrial.event;

import io.gitlab.icestom.icestom.timetrial.TimeTrialingInstance;
import io.gitlab.icestom.icestom.timetrial.assist.RunMode;
import net.minestom.server.entity.Player;
import org.jetbrains.annotations.NotNull;

/** A player's {@link RunMode} changed, and why. */
public class TimeTrialRunModeChangedEvent implements TimeTrialEvent {

    public enum Reason {
        /** Asked for through {@code AssistedRuns#setMode}. */
        REQUESTED,
        /** An All-Jump attempt ended because the player left their boat. */
        LEFT_BOAT,
        /** An All-Jump attempt ended because the player's game mode changed. */
        GAME_MODE,
        /** The player left the track (another track, a lobby, a disconnect). */
        LEFT_TRACK
    }

    @NotNull private final TimeTrialingInstance instance;
    @NotNull private final Player player;
    @NotNull private final RunMode from;
    @NotNull private final RunMode to;
    @NotNull private final Reason reason;

    public TimeTrialRunModeChangedEvent(@NotNull TimeTrialingInstance instance, @NotNull Player player,
                                        @NotNull RunMode from, @NotNull RunMode to, @NotNull Reason reason) {
        this.instance = instance;
        this.player = player;
        this.from = from;
        this.to = to;
        this.reason = reason;
    }

    @Override
    public @NotNull TimeTrialingInstance getInstance() { return instance; }

    @Override
    public @NotNull Player getPlayer() { return player; }

    public @NotNull RunMode getFrom() { return from; }

    public @NotNull RunMode getTo() { return to; }

    public @NotNull Reason getReason() { return reason; }
}
