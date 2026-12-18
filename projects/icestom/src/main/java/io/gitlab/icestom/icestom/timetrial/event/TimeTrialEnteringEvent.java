package io.gitlab.icestom.icestom.timetrial.event;

import io.gitlab.icestom.icestom.timetrial.TimeTrialingInstance;
import net.minestom.server.entity.Player;
import org.jetbrains.annotations.NotNull;

/**
 * A player is about to be made a participant of this instance, before anything about them changes: through
 * {@link TimeTrialingInstance#consume} (every ordinary way onto a track), or through
 * {@link TimeTrialingInstance#resetPlayer} when the player is only a viewer. A plugin that holds a player somewhere
 * as a viewer ends that here, so the arrival is the ordinary one it is.
 */
public class TimeTrialEnteringEvent implements TimeTrialEvent {
    @NotNull private final TimeTrialingInstance instance;
    @NotNull private final Player player;

    public TimeTrialEnteringEvent(@NotNull TimeTrialingInstance instance, @NotNull Player player) {
        this.instance = instance;
        this.player = player;
    }

    @Override
    public @NotNull TimeTrialingInstance getInstance() {
        return instance;
    }

    @Override
    public @NotNull Player getPlayer() {
        return player;
    }
}
