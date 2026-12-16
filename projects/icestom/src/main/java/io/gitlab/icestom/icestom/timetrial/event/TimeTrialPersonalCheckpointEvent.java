package io.gitlab.icestom.icestom.timetrial.event;

import io.gitlab.icestom.icestom.timetrial.TimeTrialingInstance;
import net.minestom.server.entity.Player;
import org.jetbrains.annotations.NotNull;

/** A player used their personal checkpoint in an assisted run: saved it, replaced it, returned to it, or could not. */
public class TimeTrialPersonalCheckpointEvent implements TimeTrialEvent {

    public enum Action {
        SAVED,
        REPLACED,
        RECALLED,
        /** Refused: the boat is in mid-air (not on the ground, not on water, and not holding its height). */
        NOT_SAVED_MID_AIR,
        /** Refused: the position is unusable (void, unloaded chunk). */
        NOT_SAVED_INVALID,
        /** A return was asked for but nothing is saved. */
        NONE_SAVED
    }

    @NotNull private final TimeTrialingInstance instance;
    @NotNull private final Player player;
    @NotNull private final Action action;

    public TimeTrialPersonalCheckpointEvent(@NotNull TimeTrialingInstance instance, @NotNull Player player, @NotNull Action action) {
        this.instance = instance;
        this.player = player;
        this.action = action;
    }

    @Override
    public @NotNull TimeTrialingInstance getInstance() { return instance; }

    @Override
    public @NotNull Player getPlayer() { return player; }

    public @NotNull Action getAction() { return action; }
}
