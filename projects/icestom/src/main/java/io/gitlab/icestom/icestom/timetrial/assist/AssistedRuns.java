package io.gitlab.icestom.icestom.timetrial.assist;

import io.gitlab.icestom.icestom.entity.Boat;
import io.gitlab.icestom.icestom.timetrial.TimeTrialingInstance;
import io.gitlab.icestom.icestom.timetrial.event.TimeTrialAssistedTimerEvent;
import io.gitlab.icestom.icestom.timetrial.event.TimeTrialPersonalCheckpointEvent;
import io.gitlab.icestom.icestom.timetrial.event.TimeTrialPersonalCheckpointEvent.Action;
import io.gitlab.icestom.icestom.timetrial.event.TimeTrialRunModeChangedEvent;
import io.gitlab.icestom.icestom.timetrial.event.TimeTrialRunModeChangedEvent.Reason;
import io.gitlab.icestom.icestom.timetrial.lap.TimedLap;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;
import net.minestom.server.event.instance.RemoveEntityFromInstanceEvent;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Assisted ways to run one time-trial track: All-Jump and Practice, both with personal checkpoints.
 *
 * <p>This is state and mechanism only. What to say to the player, how to draw the timer and what an All-Jump finish is
 * worth are left to whoever listens to the events ({@link TimeTrialRunModeChangedEvent},
 * {@link TimeTrialPersonalCheckpointEvent}, {@link TimeTrialAssistedTimerEvent}) and to
 * {@link io.gitlab.icestom.icestom.timetrial.event.TimeTrialTimedLapEndedEvent}.</p>
 *
 * <p><b>Records.</b> An All-Jump lap is a real {@link TimedLap}, so the real checkpoints, their order and the finish
 * are IceStom's own, but it is marked {@linkplain TimedLap#markAssisted() assisted} when it starts and the instance
 * never saves an assisted lap (no attempt, personal best, leaderboard entry or record). Practice has no lap: crossing
 * the start line starts nothing. A player's mode only ever changes through {@link #setMode}, on leaving the boat in
 * All-Jump, or on leaving the track, so an assisted lap cannot be turned into an official one: an official lap can
 * only begin at the start line while in {@link RunMode#TIME_TRIAL}.</p>
 *
 * <p><b>Personal checkpoints.</b> They use the practice apple: drop it to save or replace, use it to return (in a
 * normal time trial the apple keeps its old single-point behaviour). A checkpoint stores the position and, in
 * All-Jump, the lap's checkpoint progress; a return rewinds the lap to that progress, so progress made after the
 * checkpoint is dropped. The timer is never reset, and the time spent getting back into a boat is added to an
 * All-Jump lap. A checkpoint belongs to the lap or practice session it was saved in and is gone when that ends.</p>
 *
 * <p>A boat's ground state exists only in the client's vehicle packets (Minestom ignores it), so the last packets are
 * kept to tell resting from falling.</p>
 */
public final class AssistedRuns {

    private static final Logger log = LoggerFactory.getLogger(AssistedRuns.class);

    private static final long FRESH_PACKET_NANOS = 1_000_000_000L;
    private static final long RECALL_TIMEOUT_NANOS = 3_000_000_000L;
    /** A boat that moved less than this between vehicle packets, three packets running, is resting, not falling. */
    private static final double STILL_BLOCKS = 0.05;

    /** What entering a mode did. */
    public record EnterResult(boolean endedOfficialRun) {}

    private static final class State {
        final RunMode mode;
        final long practiceStartNanos = System.nanoTime();
        volatile @Nullable PersonalCheckpoint checkpoint;
        volatile long recallDeadlineNanos;

        // The client's last word on the boat, from vehicle packets.
        volatile boolean boatOnGround;
        volatile long boatPacketNanos;
        private final double[] heights = new double[3];
        private int heightCount;

        State(RunMode mode) {
            this.mode = mode;
        }

        synchronized void record(double y, boolean onGround) {
            boatOnGround = onGround;
            boatPacketNanos = System.nanoTime();
            heights[0] = heights[1];
            heights[1] = heights[2];
            heights[2] = y;
            heightCount = Math.min(3, heightCount + 1);
        }

        synchronized boolean still() {
            return heightCount >= 3
                    && Math.abs(heights[2] - heights[1]) < STILL_BLOCKS
                    && Math.abs(heights[1] - heights[0]) < STILL_BLOCKS;
        }
    }

    private final TimeTrialingInstance instance;
    private final Map<UUID, State> states = new ConcurrentHashMap<>();

    public AssistedRuns(TimeTrialingInstance instance) {
        this.instance = instance;

        // Leaving the instance by any route (another track, a lobby, a disconnect) ends the session.
        instance.eventNode().addListener(RemoveEntityFromInstanceEvent.class, event -> {
            // A run that is parked goes on while its player watches from elsewhere.
            if (event.getEntity() instanceof Player player && !instance.isParked(player.getUuid())) clear(player);
        });
    }

    // --- state --------------------------------------------------------------------------------------------------

    public RunMode mode(UUID player) {
        State state = states.get(player);
        return state == null ? RunMode.TIME_TRIAL : state.mode;
    }

    public boolean isAssisted(UUID player) {
        return states.containsKey(player);
    }

    public @Nullable PersonalCheckpoint checkpoint(UUID player) {
        State state = states.get(player);
        return state == null ? null : state.checkpoint;
    }

    /** Whether crossing the start line may begin a lap for this player: everywhere but Practice. */
    public boolean allowsLap(UUID player) {
        return mode(player) != RunMode.PRACTICE;
    }

    /**
     * Switches the player's mode. Any lap in progress ends first, exactly as IceStom's reset ends it (an official lap
     * is saved only if it improves on the player's best; an assisted lap is never saved), and the personal checkpoint is
     * dropped. Entering All-Jump sends the player to the start, where the lap begins at the start line; entering
     * Practice starts its clock now. Asking for the mode the player is already in does nothing.
     */
    public EnterResult setMode(Player player, RunMode mode) {
        UUID uuid = player.getUuid();
        RunMode previous = mode(uuid);
        if (mode == previous) return new EnterResult(false);

        TimedLap lap = instance.getTimedLap(uuid);
        boolean endedOfficialRun = lap != null && !lap.isAssisted();
        instance.endTimeTrial(uuid);

        if (mode == RunMode.TIME_TRIAL) states.remove(uuid);
        else states.put(uuid, new State(mode));

        if (mode == RunMode.ALL_JUMP) instance.resetPlayer(player);

        fire(new TimeTrialRunModeChangedEvent(instance, player, previous, mode, Reason.REQUESTED));
        return new EnterResult(endedOfficialRun);
    }

    // --- personal checkpoints -----------------------------------------------------------------------------------

    /** Saves the player's position as their personal checkpoint, replacing any earlier one. */
    public Action setCheckpoint(Player player) {
        State state = states.get(player.getUuid());
        if (state == null) return Action.NONE_SAVED;

        Boat boat = player.getVehicle() instanceof Boat b ? b : null;
        Pos position = boat != null ? boat.getPosition() : player.getPosition();

        boolean fresh = boat != null && state.boatPacketNanos != 0
                && System.nanoTime() - state.boatPacketNanos < FRESH_PACKET_NANOS;
        boolean grounded = (fresh ? state.boatOnGround || state.still() : player.isOnGround()) || inLiquid(position);
        if (!grounded) return fire(player, Action.NOT_SAVED_MID_AIR);

        if (!Double.isFinite(position.x()) || !Double.isFinite(position.y()) || !Double.isFinite(position.z())
                || position.y() < -64 || !instance.isChunkLoaded(position)) {
            return fire(player, Action.NOT_SAVED_INVALID);
        }

        TimedLap lap = instance.getTimedLap(player.getUuid());
        int progress = state.mode == RunMode.ALL_JUMP && lap != null ? lap.getLastReachedCheckpoint() : -1;

        boolean replaced = state.checkpoint != null;
        state.checkpoint = new PersonalCheckpoint(position, progress);
        return fire(player, replaced ? Action.REPLACED : Action.SAVED);
    }

    /**
     * Puts the player back in a boat at their personal checkpoint. In All-Jump the lap is rewound to the progress it had
     * when the checkpoint was saved (a checkpoint saved before the start line restarts the attempt). Repeated calls
     * while a return is in flight are ignored.
     */
    public Action recall(Player player) {
        UUID uuid = player.getUuid();
        State state = states.get(uuid);
        if (state == null) return Action.NONE_SAVED;

        PersonalCheckpoint checkpoint = state.checkpoint;
        if (checkpoint == null) return fire(player, Action.NONE_SAVED);

        long now = System.nanoTime();
        if (state.recallDeadlineNanos > now) return Action.RECALLED; // one is already on its way
        state.recallDeadlineNanos = now + RECALL_TIMEOUT_NANOS;

        if (state.mode == RunMode.ALL_JUMP) {
            TimedLap lap = instance.getTimedLap(uuid);
            if (checkpoint.progress() < 0) {
                if (lap != null) {
                    instance.endTimeTrial(uuid); // back before the start line: the attempt starts over
                    state.checkpoint = checkpoint; // ending a lap drops the checkpoint; this one is being used
                }
            } else if (lap != null) {
                lap.rewindTo(checkpoint.progress());
            }
        }

        // The new boat is mounted when the client confirms a teleport. Replacing a boat teleports the player, but a
        // player on foot is not, so it is done here, after createBoat has started listening for the confirm.
        boolean hadBoat = instance.getBoat(player) != null;
        var future = instance.createBoat(player, checkpoint.position());
        if (!hadBoat) player.teleport(checkpoint.position().withPitch(player.getPosition().pitch()));

        future.whenComplete((boat, error) -> {
            state.recallDeadlineNanos = 0;
            if (error != null) {
                log.warn("Could not return {} to their checkpoint", player.getUsername(), error);
                return;
            }
            // The time without a boat is not counted by the lap's packet clock; add it so a return costs real time.
            TimedLap lap = instance.getTimedLap(uuid);
            if (lap != null && lap.isAssisted()) lap.addPausedMs((System.nanoTime() - now) / 1_000_000L);
        });

        return fire(player, Action.RECALLED);
    }

    // --- hooks called by TimeTrialingInstance --------------------------------------------------------------------

    /** The practice apple was dropped or used. Returns true when an assisted mode handled it. */
    public boolean handleCheckpointItem(Player player, boolean dropped) {
        if (!isAssisted(player.getUuid())) return false;
        if (dropped) setCheckpoint(player);
        else recall(player);
        return true;
    }

    /** A boat's vehicle packet, for the ground and height history. */
    public void noteVehicleMove(Player player, Pos position, boolean onGround) {
        State state = states.get(player.getUuid());
        if (state != null) state.record(position.y(), onGround);
    }

    /** A new lap started for the player; in All-Jump it is marked assisted before anyone sees it. */
    public void onLapStarted(UUID player, TimedLap lap) {
        if (mode(player) == RunMode.ALL_JUMP) lap.markAssisted();
    }

    /** A lap ended (finished, abandoned or reset). An assisted lap takes its personal checkpoint with it. */
    public void onLapEnded(UUID player, @Nullable TimedLap lap) {
        if (lap == null || !lap.isAssisted()) return;
        State state = states.get(player);
        if (state != null) state.checkpoint = null;
    }

    /** The player left their boat (sneaking) or changed game mode: an All-Jump attempt is over. Practice carries on. */
    public void onLeftBoat(Player player, Reason reason) {
        State state = states.get(player.getUuid());
        if (state == null || state.mode != RunMode.ALL_JUMP) return;

        states.remove(player.getUuid());
        fire(new TimeTrialRunModeChangedEvent(instance, player, RunMode.ALL_JUMP, RunMode.TIME_TRIAL, reason));
    }

    /** The player is gone from the track: forget everything about them. */
    public void clear(Player player) {
        State state = states.remove(player.getUuid());
        if (state != null) {
            fire(new TimeTrialRunModeChangedEvent(instance, player, state.mode, RunMode.TIME_TRIAL, Reason.LEFT_TRACK));
        }
    }

    /** Once per instance tick: every assisted player's timer. */
    public void tick() {
        if (states.isEmpty()) return;

        long now = System.nanoTime();
        for (Map.Entry<UUID, State> entry : states.entrySet()) {
            if (instance.isParked(entry.getKey())) continue;

            Player player = instance.getPlayerByUuid(entry.getKey());
            if (player == null) {
                states.remove(entry.getKey());
                continue;
            }

            State state = entry.getValue();
            TimedLap lap = instance.getTimedLap(entry.getKey());
            long elapsedMs;
            if (state.mode == RunMode.PRACTICE) {
                elapsedMs = (now - state.practiceStartNanos) / 1_000_000L;
            } else if (lap == null) {
                elapsedMs = 0;
            } else {
                elapsedMs = Math.max(0, lap.getCurrentTime(instance.getPlayerTick(entry.getKey())) + lap.getPausedMs());
            }
            fire(new TimeTrialAssistedTimerEvent(instance, player, state.mode, lap, elapsedMs));
        }
    }

    // --- internals ----------------------------------------------------------------------------------------------

    /** Water in the block at the position or just below: a floating boat is never "on the ground" for the client. */
    private boolean inLiquid(Pos position) {
        return instance.getBlock(position).isLiquid() || instance.getBlock(position.sub(0, 1, 0)).isLiquid();
    }

    private Action fire(Player player, Action action) {
        fire(new TimeTrialPersonalCheckpointEvent(instance, player, action));
        return action;
    }

    private static void fire(net.minestom.server.event.Event event) {
        MinecraftServer.getGlobalEventHandler().call(event);
    }
}
