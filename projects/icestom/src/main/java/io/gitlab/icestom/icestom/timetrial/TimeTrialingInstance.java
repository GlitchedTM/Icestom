package io.gitlab.icestom.icestom.timetrial;

import com.google.protobuf.ByteString;
import io.gitlab.icestom.icestom.IceStom;
import io.gitlab.icestom.icestom.command.BoatCommand;
import io.gitlab.icestom.icestom.command.LonelyCommand;
import io.gitlab.icestom.icestom.database.TimetrialDatabase;
import io.gitlab.icestom.icestom.database.preference.PreferenceKey;
import io.gitlab.icestom.icestom.entity.Boat;
import io.gitlab.icestom.icestom.entity.IceStomPlayer;
import io.gitlab.icestom.icestom.entity.TimetrialLeaderboard;
import io.gitlab.icestom.icestom.instance.BoatedTrackInstance;
import io.gitlab.icestom.icestom.instance.SpawnLocation;
import io.gitlab.icestom.icestom.timetrial.assist.AssistedRuns;
import io.gitlab.icestom.icestom.timetrial.event.*;
import io.gitlab.icestom.icestom.timetrial.lap.*;
import io.gitlab.icestom.icestom.track.PlayerMovement;
import io.gitlab.icestom.icestom.track.Track;
import io.gitlab.icestom.icestom.track.colliders.CrossCollider;
import io.gitlab.icestom.icestom.track.library.TrackLibrary;
import io.gitlab.icestom.icestom.ui.event.GenericErrorMessageEvent;
import io.gitlab.icestom.icestom.ui.interfaces.InterfaceManager;
import io.gitlab.icestom.linefold.LZ4SinglePositionWriter;
import io.gitlab.icestom.protocol.ISChannel;
import io.gitlab.icestom.protocol.packets.timetrial.ClientboundTimetrial;
import io.gitlab.icestom.protocol.packets.timetrial.clientbound.ServerPBLine;
import io.gitlab.icestom.tracklua.userdata.LuaEventProxy;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextDecoration;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.Player;
import net.minestom.server.event.instance.RemoveEntityFromInstanceEvent;
import net.minestom.server.event.item.ItemDropEvent;
import net.minestom.server.event.player.PlayerGameModeRequestEvent;
import net.minestom.server.event.player.PlayerStartSneakingEvent;
import net.minestom.server.event.player.PlayerUseItemEvent;
import net.minestom.server.inventory.PlayerInventory;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.network.packet.server.common.PluginMessagePacket;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

import static io.gitlab.icestom.icestom.IceStom.RECORDINGS_PATH;
import static io.gitlab.icestom.icestom.ui.interfaces.InterfaceManager.getHolder;

@SuppressWarnings("UnstableApiUsage")
public class TimeTrialingInstance extends BoatedTrackInstance implements SpawnLocation {

    private static final Logger log = LoggerFactory.getLogger(TimeTrialingInstance.class);

    private static final Key MOD_FEATURE_TIMETRIAL = Key.key(IceStom.NAMESPACE, "timetrial");

    public static final PreferenceKey<Boolean> LONELY = IceStom.getInstance().getPreferenceRegistry().register(new PreferenceKey<>(
            Key.key(IceStom.NAMESPACE, "lonely"),
            Boolean.class,
            false
    ));

    private static final ByteString linefoldEmpty;

    static {
        ByteArrayOutputStream os = new ByteArrayOutputStream();

        try {
            new LZ4SinglePositionWriter(os).close();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

        linefoldEmpty = ByteString.copyFrom(os.toByteArray());
    }

    private final InterfaceManager.InterfaceHolder interfaceHolder;

    private final Map<UUID, TimedLap> timeTrials = new HashMap<>();
    private final Map<UUID, Recording> recordings = new HashMap<>();

    private final Map<UUID, Pos> practicePoints = new HashMap<>();

    private final ItemStack BOAT_ITEM = ItemStack.of(Material.OAK_BOAT)
            .withCustomName(Component.text("Boat", NamedTextColor.GREEN).style(Style.style().decoration(TextDecoration.ITALIC, false)));

    private final ItemStack PRACTICE_ITEM = ItemStack.of(Material.APPLE)
            .withCustomName(Component.text("Practice Point", NamedTextColor.YELLOW).style(Style.style().decoration(TextDecoration.ITALIC, false)));

    private final ItemStack SPAWN_ITEM = ItemStack.of(Material.RED_BED)
            .withCustomName(Component.text("Return to spawn", NamedTextColor.RED).style(Style.style().decoration(TextDecoration.ITALIC, false)));

    private final ItemStack SHOW_PLAYERS_ITEM = ItemStack.of(Material.LIME_DYE)
            .withCustomName(Component.text("Players: Visible", NamedTextColor.GREEN).style(Style.style().decoration(TextDecoration.ITALIC, false)));

    private final ItemStack HIDE_PLAYERS_ITEM = ItemStack.of(Material.RED_DYE)
            .withCustomName(Component.text("Players: Hidden", NamedTextColor.RED).style(Style.style().decoration(TextDecoration.ITALIC, false)));

    private final TimetrialLeaderboard leaderboard;

    private final AssistedRuns assistedRuns = new AssistedRuns(this);

    // Players who are here only to look: never participants (no run, boat, hotbar or reset). See admitViewer and park.
    private final Set<UUID> viewers = ConcurrentHashMap.newKeySet();
    // Runs held for players who are watching from somewhere else, or from here. The run itself stays in the maps above.
    private final Map<UUID, ParkedRun> parked = new ConcurrentHashMap<>();

    public TimeTrialingInstance(TrackLibrary.Ticket ticket, Track track) {
        super(ticket, track);

        eventNode().addListener(RemoveEntityFromInstanceEvent.class, event -> {
            if (event.getEntity() instanceof Player player) viewers.remove(player.getUuid());
        });

        eventNode().addListener(PlayerStartSneakingEvent.class, event -> {
            final Player player = event.getPlayer();
            if (viewers.contains(player.getUuid())) return;

            endTimeTrial(player.getUuid());
            removeBoat(player);
            assistedRuns.onLeftBoat(player, TimeTrialRunModeChangedEvent.Reason.LEFT_BOAT);
        });

        eventNode().addListener(PlayerGameModeRequestEvent.class, event -> {
            final Player player = event.getPlayer();
            if (viewers.contains(player.getUuid())) return;
            GameMode requested = event.getRequestedGameMode();

            if (requested == GameMode.SURVIVAL) requested = GameMode.ADVENTURE;
            if (requested == GameMode.CREATIVE) requested = GameMode.ADVENTURE;

            endTimeTrial(player.getUuid());
            removeBoat(player);
            assistedRuns.onLeftBoat(player, TimeTrialRunModeChangedEvent.Reason.GAME_MODE);

            player.setGameMode(requested);
        });

        eventNode().addListener(PlayerUseItemEvent.class, event -> {
            final Player player = event.getPlayer();
            final ItemStack itemStack = event.getItemStack();
            if (viewers.contains(player.getUuid())) return;

            if (itemStack == RESET_ITEM) {
                resetPlayer(player);
            } else if (itemStack == BOAT_ITEM) {
                BoatCommand.spawnBoat(player);
            } else if (itemStack == PRACTICE_ITEM) {
                if (assistedRuns.handleCheckpointItem(player, false)) return;

                @Nullable Pos practicePoint = practicePoints.get(player.getUuid());

                endTimeTrial(player.getUuid());

                if (practicePoint != null) {
                    createBoat(player, practicePoint);
                }
            } else if (itemStack == SPAWN_ITEM) {
                teleportToSpawn(player);
            } else if (itemStack == SHOW_PLAYERS_ITEM || itemStack == HIDE_PLAYERS_ITEM) {
                LonelyCommand.toggleLonely(player);
            }
        });

        eventNode().addListener(ItemDropEvent.class, event -> {
            final Player player = event.getPlayer();
            final ItemStack itemStack = event.getItemStack();

            event.setCancelled(true);
            if (viewers.contains(player.getUuid())) return;

            if (itemStack == RESET_ITEM) {
                resetPlayer(player);
            } else if (itemStack == BOAT_ITEM) {
                BoatCommand.spawnBoat(player);
            } else if (itemStack == PRACTICE_ITEM) {
                if (assistedRuns.handleCheckpointItem(player, true)) return;

                if (practicePoints.containsKey(player.getUuid())) {
                    practicePoints.remove(player.getUuid());

                    MinecraftServer.getGlobalEventHandler()
                            .call(new TimeTrialPracticePointDeleteEvent(player, this));
                } else {
                    if (!player.isOnGround()) return;

                    Pos point = player.getVehicle() instanceof Boat boat ? boat.getPosition() : player.getPosition();
                    practicePoints.put(player.getUuid(), point);

                    MinecraftServer.getGlobalEventHandler()
                            .call(new TimeTrialPracticePointCreateEvent(player, this));
                }
            } else if (itemStack == SPAWN_ITEM) {
                teleportToSpawn(player);
            } else if (itemStack == SHOW_PLAYERS_ITEM || itemStack == HIDE_PLAYERS_ITEM) {
                LonelyCommand.toggleLonely(player);
            }
        });

        leaderboard = new TimetrialLeaderboard(track);
        interfaceHolder = getHolder(TimeTrialingInstance.class, this);
    }

    @Override
    public boolean resetToLastCheckpoint(Player player) {
        @Nullable TimedLap lap = getTimedLap(player.getUuid());

        if (lap == null) return false;

        createBoat(player, getCheckpointReset(lap.getLastReachedCheckpoint()));
        return true;
    }

    @Override
    public CompletableFuture<Boat> createBoat(Player player, Pos pos) {
        if (viewers.contains(player.getUuid())) {
            return CompletableFuture.failedFuture(new IllegalStateException("A viewer is given no boat"));
        }
        return super.createBoat(player, pos);
    }

    @Override
    public @Nullable Boat removeBoat(Player player) {
        Boat boat = super.removeBoat(player);

        player.setAllowFlying(true);

        return boat;
    }

    public void initialize() {
        Pos leaderboard_pos = track.getLocations().getOrDefault(
                "icestom.leaderboard",
                track.getSpawnLocation().asVec().asPos() // remove pitch/yaw
        );

        leaderboard.setInstance(this, leaderboard_pos);
    }

    @Override
    public void tick(long time) {
        super.tick(time);

        for (Player player : getPlayers()) {
            if (viewers.contains(player.getUuid())) continue;
            if (player.getPosition().y() < -64) {
                resetPlayer(player);
            }
        }

        for (Player player : getPlayers()) {
            if (viewers.contains(player.getUuid())) continue;
            @Nullable TimedLap lap = timeTrials.get(player.getUuid());

            if (lap != null) {
                MinecraftServer.getGlobalEventHandler()
                        .call(new TimeTrialLapTimerEvent(this, lap, player));
            }
        }

        assistedRuns.tick();
    }

    private TimedLap startTimedLap(UUID player, @Nullable TickLocation previous, TickLocation location, long tick_delta, int checkpoint) {
        TimedLap timedLap = new TimedLap(track, getPersonalBest(player), new Split(
                location.tick() * 50,
                tick_delta,
                checkpoint
        ));

        Recording recording = new Recording();

        if (previous != null) {
            recording.writePacket(previous.pos().x(), previous.pos().y(), previous.pos().z(), previous.yaw());
        }

        recording.writePacket(location.pos().x(), location.pos().y(), location.pos().z(), location.yaw());
        recordings.put(player, recording);

        timeTrials.put(player, timedLap);
        assistedRuns.onLapStarted(player, timedLap);

        MinecraftServer.getGlobalEventHandler()
                .call(new TimeTrialCheckpointAdvancedEvent(this, timedLap, Objects.requireNonNull(getPlayerByUuid(player))));

        if (lua != null) lua.queueEvent(new LuaEventProxy.CheckpointEventProxy(player, 0));

        return timedLap;
    }

    @Override
    protected void handleMovements(List<TickLocation> movements) {
        if (movements.isEmpty()) return;

        Map<Integer, LinkedHashMap<UUID, ArrayDeque<TickLocation>>> pending = new HashMap<>();
        ArrayDeque<Integer> checkpointQueue = new ArrayDeque<>();

        for (TickLocation movement : movements) {
            UUID player = movement.player();

            if (isBeforeTeleport(movement)) continue;

            int next_no = 0;
            @Nullable TimedLap lap = getTimedLap(player);
            if (lap != null) next_no = track.wrapCheckpointIndex(lap.getLastReachedCheckpoint() + 1);

            @Nullable Recording recording = recordings.get(player);

            if (recording != null) {
                recording.writePacket(movement.pos().x(), movement.pos().y(), movement.pos().z(), movement.yaw());
            }

            pending.computeIfAbsent(next_no, _ -> new LinkedHashMap<>())
                    .computeIfAbsent(player, _ -> new ArrayDeque<>())
                    .add(movement);

            checkpointQueue.add(next_no);
        }

        Integer checkpoint;
        while ((checkpoint = checkpointQueue.poll()) != null) {
            LinkedHashMap<UUID, ArrayDeque<TickLocation>> bucket = pending.get(checkpoint);
            if (bucket == null || bucket.isEmpty()) continue;

            LinkedHashMap<UUID, TickLocation> candidates = new LinkedHashMap<>();
            for (Map.Entry<UUID, ArrayDeque<TickLocation>> e : bucket.entrySet()) {
                TickLocation head = e.getValue().peek();
                if (head != null) candidates.put(e.getKey(), head);
            }

            if (candidates.isEmpty()) {
                pending.remove(checkpoint);
                continue;
            }

            List<PlayerMovement> moves = new ArrayList<>();

            List<TickLocation> now_locations = new ArrayList<>(candidates.values());
            List<TickLocation> old_locations = new ArrayList<>(now_locations.size());
            for (TickLocation now : now_locations) {
                @Nullable TickLocation old = lastPosition.getOrDefault(now.player(), null);

                old_locations.add(old);

                moves.add(new PlayerMovement(now.tick(), old, now));
            }

            dispatchTrackEvents(moves);

            Map<TickLocation, Long> hits = new HashMap<>();
            for (CrossCollider trackCheckpoint : track.getCheckpoints(checkpoint)) {
                for (Map.Entry<TickLocation, Long> hit : trackCheckpoint.detectCrosses(old_locations, now_locations).entrySet()) {
                    hits.putIfAbsent(hit.getKey(), hit.getValue());
                }
            }

            for (Map.Entry<UUID, TickLocation> entry : candidates.entrySet()) {
                UUID player = entry.getKey();
                TickLocation location = entry.getValue();

                ArrayDeque<TickLocation> playerQueue = bucket.get(player);
                playerQueue.poll();

                if (isBeforeTeleport(location)) {
                    bucket.remove(player);
                    continue;
                }

                TickLocation previous = lastPosition.put(player, location);

                Long tick_delta = hits.get(location);

                if (tick_delta == null) {
                    if (playerQueue.isEmpty()) bucket.remove(player);
                    continue;
                }


                bucket.remove(player);

                @Nullable TimedLap lap = getTimedLap(player);

                if (lap == null) {
                    if (assistedRuns.allowsLap(player)) startTimedLap(player, previous, location, tick_delta, 0);
                } else {
                    boolean finished = lap.advanceCheckpoint(new Split(
                            location.tick() * 50,
                            tick_delta,
                            checkpoint
                    ));

                    MinecraftServer.getGlobalEventHandler()
                            .call(new TimeTrialCheckpointAdvancedEvent(this, lap, Objects.requireNonNull(getPlayerByUuid(player))));

                    if (lua != null) lua.queueEvent(new LuaEventProxy.CheckpointEventProxy(player, checkpoint));

                    if (finished) {
                        completeLap(player, lap, () -> {
                            startTimedLap(player, previous, location, tick_delta, 0);
                            lastPosition.put(player, location);
                        });
                    }
                }

                int next_checkpoint = track.wrapCheckpointIndex(checkpoint + 1);

                if (!playerQueue.isEmpty()) {
                    LinkedHashMap<UUID, ArrayDeque<TickLocation>> nextBucket =
                            pending.computeIfAbsent(next_checkpoint, _ -> new LinkedHashMap<>());
                    nextBucket.put(player, playerQueue);
                    checkpointQueue.add(next_checkpoint);
                }
            }

            if (bucket.isEmpty()) {
                pending.remove(checkpoint);
            } else {
                checkpointQueue.add(checkpoint);
            }
        }
    }

    protected void completeLap(UUID player, TimedLap lap, Runnable startNextLap) {
        endTimeTrial(player);

        if (track.isLooped()) startNextLap.run();
    }

    public boolean allowsManualReset() {
        return true;
    }

    protected @Nullable TimedLapResultSource getPersonalBest(UUID player) {
        return IceStom.getInstance().getTimetrialDatabase().getBestAttempt(player, track.getId());
    }

    protected boolean savesToLeaderboard() {
        return true;
    }

    @Override
    protected boolean shouldTrackPlayer(Player player) {
        return player.getVehicle() instanceof Boat;
    }

    @Override
    public Pos spawnLocation(Player player) {
        return track.getSpawnLocation();
    }

    @Override
    public void resetPlayer(Player player) {
        // A viewer, or a player whose parked run is still being put back, who starts over here is starting a new attempt.
        if (viewers.contains(player.getUuid()) || parked.containsKey(player.getUuid())) {
            MinecraftServer.getGlobalEventHandler().call(new TimeTrialEnteringEvent(this, player));
        }
        endTimeTrial(player.getUuid());
        super.resetPlayer(player);

        player.sendPacket(no_collision_packet);

        PlayerInventory inventory = player.getInventory();

        inventory.clear();
        inventory.setItemStack(1, BOAT_ITEM);
        inventory.setItemStack(8, SPAWN_ITEM);

        if (allowsManualReset()) {
            inventory.setItemStack(0, RESET_ITEM);
            inventory.setItemStack(2, PRACTICE_ITEM);
        }

        updateLonely(player);
    }

    public void updateLonely(Player player) {
        if (viewers.contains(player.getUuid())) return; // a viewer keeps the hotbar and view they have

        boolean lonely = ((IceStomPlayer) player).preference(LONELY);

        player.getInventory().setItemStack(7, lonely ? HIDE_PLAYERS_ITEM : SHOW_PLAYERS_ITEM);
        player.updateViewerRule(lonely ? entity -> !isSomeoneElses(player, entity) : null);
    }

    private boolean isSomeoneElses(Player viewer, Entity entity) {
        if (entity instanceof Player) return entity != viewer;
        if (entity instanceof Boat boat) return boat != getBoat(viewer);

        return false;
    }

    public AssistedRuns assistedRuns() {
        return assistedRuns;
    }

    @Override
    protected void onVehicleMove(Player player, Pos position, boolean onGround) {
        assistedRuns.noteVehicleMove(player, position, onGround);
    }

    public @Nullable TimedLap getTimedLap(UUID player) {
        return timeTrials.get(player);
    }

    public void endTimeTrial(UUID player) {
        endTimeTrial(player, getPlayerByUuid(player));
    }

    /** Ends the player's lap; {@code player_instance} is who it is for, and may be a player who is not in this instance. */
    private void endTimeTrial(UUID player, @Nullable Player player_instance) {
        @Nullable TimedLap timedLap = timeTrials.remove(player);
        assistedRuns.onLapEnded(player, timedLap);

        lastPosition.remove(player);

        if (player_instance == null) {
            log.error("Unknown player: {}, this is probably bad", player);
            return;
        }

        if (timedLap != null) {
            TimetrialDatabase timetrialDatabase = IceStom.getInstance().getTimetrialDatabase();

            TimedLapResultSource result = TimedLapResult.freeze(timedLap);

            @Nullable Recording recording = recordings.remove(player);

            if (result.splits().size() == 1) {
                if (recording != null) {
                    try {
                        recording.discard();
                    } catch (IOException e) {
                        log.warn("Failed to discard recording", e);
                        MinecraftServer.getGlobalEventHandler()
                                .call(new GenericErrorMessageEvent(player_instance, Component.translatable("message.lap.error.recording_discard_fail")));
                    }
                }
                return;
            };

            @Nullable TimeTrialResult best = timetrialDatabase.getBestAttempt(player, track.getId());

            boolean is_first = best == null;
            boolean is_best_checkpoints = !is_first && result.splits().size() > best.splits().size();
            boolean is_best_time = !is_first && result.splits().size() == best.splits().size() && result.getTime() < best.getTime();

            boolean is_improvement = savesToLeaderboard() && !timedLap.isAssisted() && (is_first || is_best_checkpoints || is_best_time);

            if (is_improvement) {

                if (recording != null) {
                    MinecraftServer.getSchedulerManager().execute(() -> {
                        try {
                            recording.dump(RECORDINGS_PATH.resolve(result.uuid() + ".lf"));
                            tryUpdatePBLine(player_instance);
                        } catch (IOException e) {
                            log.warn("Failed to save recording", e);
                            MinecraftServer.getGlobalEventHandler()
                                    .call(new GenericErrorMessageEvent(player_instance, Component.translatable("message.lap.error.recording_save_fail")));
                        }
                    });
                }

                List<TimeTrialResult> bestRuns = IceStom.getInstance().getTimetrialDatabase().getBestAttempts(track.getId(), 1);
                if (bestRuns.isEmpty()) {
                    MinecraftServer.getGlobalEventHandler()
                            .call(new TimeTrialNewRecordEvent(timedLap, player_instance, this, result, null));
                } else {
                    if (result.isBetterThan(bestRuns.getFirst())) {
                        MinecraftServer.getGlobalEventHandler()
                                .call(new TimeTrialNewRecordEvent(timedLap, player_instance, this, result, bestRuns.getFirst()));
                    }
                }

                IceStom.getInstance().getTimetrialDatabase().newAttempt(TimeTrialResult.fromResult(player, track.getId(), result));
            }

            if (recording != null) {
                try {
                    recording.discard();
                } catch (IOException e) {
                    log.warn("Failed to discard recording", e);
                    MinecraftServer.getGlobalEventHandler()
                            .call(new GenericErrorMessageEvent(player_instance, Component.translatable("message.lap.error.recording_discard_fail")));
                }
            }

            MinecraftServer.getGlobalEventHandler()
                    .call(new TimeTrialTimedLapEndedEvent(this, timedLap, player_instance, best));

            leaderboard.updateLeaderboard();
        }
    }

    @Override
    public void consume(Player player) {
        MinecraftServer.getGlobalEventHandler().call(new TimeTrialEnteringEvent(this, player));

        super.consume(player);

        interfaceHolder.startWatching(player);

        MinecraftServer.getGlobalEventHandler()
                .call(new TimeTrialStartEvent(this, player));

        tryUpdatePBLine(player);
    }

    private void tryUpdatePBLine(Player player) {
        if (!((IceStomPlayer) player).supportsModFeature(MOD_FEATURE_TIMETRIAL, 1)) return;

        MinecraftServer.getSchedulerManager().execute(() -> {
            @Nullable TimeTrialResult result = IceStom.getInstance().getTimetrialDatabase().getBestAttempt(player.getUuid(), track.getId());

            if (result == null) {
                MinecraftServer.getSchedulerManager().execute(() -> player.sendPacket(new PluginMessagePacket(
                        ISChannel.TIMETRIAL.getIdentifier(),
                        ClientboundTimetrial.newBuilder()
                                .setPbLine(ServerPBLine.newBuilder()
                                        .setLine(linefoldEmpty)
                                        .build())
                                .build()
                                .toByteArray())));
                return;
            }

            Path recording = RECORDINGS_PATH.resolve(result.uuid() + ".lf");

            if (!recording.toFile().exists()) return;

            try (InputStream input = Files.newInputStream(recording)) {
                ByteString bytes = ByteString.readFrom(input);

                MinecraftServer.getSchedulerManager().execute(() -> player.sendPacket(new PluginMessagePacket(
                        ISChannel.TIMETRIAL.getIdentifier(),
                        ClientboundTimetrial.newBuilder()
                                .setPbLine(ServerPBLine.newBuilder()
                                        .setLine(bytes)
                                        .build())
                                .build()
                                .toByteArray())));
            } catch (IOException e) {
                log.warn("Failed to read pb line", e);
            }
        });
    }

    @Override
    public void drop(Player player) {
        super.drop(player);

        endTimeTrial(player.getUuid());
        assistedRuns.clear(player);

        player.setGameMode(GameMode.ADVENTURE);
        player.setAllowFlying(false);
        player.setFlying(false);

        player.getInventory().clear();

        player.sendPacket(no_collision_packet);
        player.updateViewerRule(null);

        interfaceHolder.stopWatching(player);
    }

    // --- viewers and parked runs -------------------------------------------------------------------------------------

    /** Whether the player is here only to look. A viewer is left out of everything a participant takes part in. */
    public boolean isViewer(UUID player) {
        return viewers.contains(player);
    }

    /** Whether the player's run is set aside here, including while it is being put back (the player may be watching from anywhere, this instance included). */
    public boolean isParked(UUID player) {
        return parked.containsKey(player);
    }

    /**
     * Brings the player here as a viewer, at {@code at}: no boat, hotbar, reset or run is given to them, and nothing
     * here counts their movement. The caller owns everything else about them (game mode, who sees them). They stop
     * being a viewer by leaving, or through {@link #releaseViewer}.
     */
    public CompletableFuture<Void> admitViewer(Player player, Pos at) {
        UUID uuid = player.getUuid();
        viewers.add(uuid);
        CompletableFuture<Void> arrived = player.getInstance() == this ? player.teleport(at) : player.setInstance(this, at);
        return arrived.whenComplete((ignored, error) -> {
            if (error != null) viewers.remove(uuid);
        });
    }

    public void releaseViewer(Player player) {
        viewers.remove(player.getUuid());
    }

    /**
     * Sets the player's run aside, in this instance, without ending it, and makes them a viewer. Their lap, run mode,
     * personal checkpoint and practice point stay exactly as they are and nothing is saved; only the boat goes, because
     * its owner will no longer be in it. The player may then stay here or be moved anywhere: leaving does not end
     * the run. Give the result to {@link #unpark} to continue it, or {@link #endParked} to end it as leaving would.
     */
    public ParkedRun park(Player player) {
        UUID uuid = player.getUuid();
        boolean riding = getBoat(player) != null;
        Pos position = player.getVehicle() instanceof Boat boat ? boat.getPosition() : player.getPosition();
        ParkedRun run = new ParkedRun(position, player.getPosition(), riding, System.nanoTime(), timeTrials.get(uuid));

        parked.put(uuid, run);
        viewers.add(uuid);
        removeBoat(player);
        lastPosition.remove(uuid);
        return run;
    }

    /**
     * Continues a parked run: brings the player back here at the place they left, in a new boat if they were riding,
     * and adds the time they were away to the lap's clock (the lap counts boat packets, which stop while no boat
     * is driven). Fails, and does nothing, if the run is no longer parked (ended, or already continued).
     *
     * <p>The run stays parked until the boat is mounted (the client has to confirm the teleport first), so that
     * {@link #endParked} can still end it, and its pending boat, if the player leaves or starts over meanwhile.
     * Whichever of that and the mount removes the entry first owns what follows: the other does nothing. If the
     * run is ended meanwhile the returned future may never complete; callers time it out. Call once per park.</p>
     */
    public CompletableFuture<Void> unpark(Player player, ParkedRun run) {
        UUID uuid = player.getUuid();
        if (!run.equals(parked.get(uuid))) {
            return CompletableFuture.failedFuture(new IllegalStateException("The run is no longer parked"));
        }

        CompletableFuture<Void> arrived = player.getInstance() == this
                ? CompletableFuture.completedFuture(null) : player.setInstance(this, run.position());
        Pos facing = run.position().withView(run.look().yaw(), run.look().pitch());

        return arrived.thenCompose(ignored -> {
            if (!run.equals(parked.get(uuid))) {
                return CompletableFuture.<Void>failedFuture(new IllegalStateException("The run ended while it was being continued"));
            }
            viewers.remove(uuid);
            if (!run.riding()) {
                player.teleport(facing);
                continued(uuid, run);
                return CompletableFuture.<Void>completedFuture(null);
            }
            CompletableFuture<Boat> mounted = createBoat(player, run.position());
            player.teleport(facing); // after createBoat is listening: the boat is mounted when the client confirms this
            return mounted.handle((boat, error) -> {
                if (error != null) throw new IllegalStateException("Could not put the player back in a boat", error);
                continued(uuid, run);
                return (Void) null;
            });
        });
    }

    /** The run is live again: if it is still the parked one (not ended meanwhile), it is parked no more and its clock catches up. */
    private void continued(UUID player, ParkedRun run) {
        if (!parked.remove(player, run)) return;
        TimedLap lap = run.lap();
        if (lap != null && timeTrials.get(player) == lap) lap.shiftStart((System.nanoTime() - run.parkedAtNanos()) / 1_000_000L);
    }

    /**
     * Ends a parked run as leaving the track would: the lap ends (and is saved if it improves), the run mode goes, and a
     * boat that {@link #unpark} had begun to put back is removed. Does nothing once the run is live again.
     */
    public void endParked(Player player) {
        UUID uuid = player.getUuid();
        if (parked.remove(uuid) == null) return;

        viewers.remove(uuid);
        Boat pending = getBoat(player);
        if (pending != null) removeBoat(player, pending); // not the one-argument form: that teleports a player who may be elsewhere now
        endTimeTrial(uuid, player);
        assistedRuns.clear(player);
    }

    private void teleportToSpawn(Player player) {
        drop(player);
        IceStom.getInstance().getSpawnInstance().consume(player);
    }
}
