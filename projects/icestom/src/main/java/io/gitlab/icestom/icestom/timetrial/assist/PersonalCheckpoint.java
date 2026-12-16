package io.gitlab.icestom.icestom.timetrial.assist;

import net.minestom.server.coordinate.Pos;

/**
 * A player's saved position in an assisted run, and how far along the real track the lap was there
 * ({@code -1} when no lap had started), so a return can restore exactly that progress.
 */
public record PersonalCheckpoint(Pos position, int progress) {}
