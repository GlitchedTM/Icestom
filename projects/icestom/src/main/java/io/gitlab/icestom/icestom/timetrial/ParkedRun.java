package io.gitlab.icestom.icestom.timetrial;

import io.gitlab.icestom.icestom.timetrial.lap.TimedLap;
import net.minestom.server.coordinate.Pos;
import org.jetbrains.annotations.Nullable;

/**
 * A player's run, set aside while they watch from somewhere else (see {@link TimeTrialingInstance#park}).
 * The lap, run mode, personal checkpoint and practice point stay in the instance; this keeps what is not there:
 * where the player was, and when, so the time away can be added back to the lap's clock.
 *
 * @param position    the boat's position when riding, otherwise the player's
 * @param look        the player's own position, for the direction they were facing
 * @param riding      whether a boat is to be put back under them
 * @param parkedAtNanos {@link System#nanoTime()} when the run was set aside
 * @param lap         the lap that was under way, if any: the only lap the time away is ever added to, so a later lap
 *                    of the same player is never adjusted
 */
public record ParkedRun(Pos position, Pos look, boolean riding, long parkedAtNanos, @Nullable TimedLap lap) {}
