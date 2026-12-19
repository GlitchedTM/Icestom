package io.gitlab.icestom.icestom.timetrial.event;

import net.minestom.server.entity.Player;
import net.minestom.server.event.trait.PlayerEvent;
import org.jetbrains.annotations.NotNull;

/**
 * A player has asked for a time trial on a track ({@code /tt}, or a plugin calling
 * {@link io.gitlab.icestom.icestom.timetrial.TimeTrialManager#requestTimeTrial}), before anything is loaded or moved.
 * {@link TimeTrialEnteringEvent} fires only once the track has loaded and the move begins, so it cannot tell a plugin
 * that a newer choice was made while an older load was still pending; this does. Fired for every request, including one
 * that later fails, and not for a {@code /tt} to the track the player is already on (that is only a reset).
 */
public class TimeTrialRequestedEvent implements PlayerEvent {
    @NotNull private final Player player;
    @NotNull private final String trackId;

    public TimeTrialRequestedEvent(@NotNull Player player, @NotNull String trackId) {
        this.player = player;
        this.trackId = trackId;
    }

    @Override
    public @NotNull Player getPlayer() {
        return player;
    }

    public @NotNull String getTrackId() {
        return trackId;
    }
}
