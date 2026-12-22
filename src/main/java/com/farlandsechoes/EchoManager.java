package com.farlandsechoes;

import com.farlandsechoes.compat.Compat;
import com.farlandsechoes.mixin.MannequinAccessor;
import com.google.gson.ExclusionStrategy;
import com.google.gson.FieldAttributes;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import com.mojang.authlib.GameProfile;
import com.mojang.serialization.JsonOps;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.Team;
import net.minecraft.util.ProblemReporter;
import net.minecraft.util.Util;
import net.minecraft.world.Container;
import net.minecraft.world.level.ChunkPos;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;

public final class EchoManager {
	public static final String ECHO_TAG = "farlands_echoes.echo";
	public static final String ECHO_HITBOX_TAG = "farlands_echoes.hitbox";
	public static final String ECHO_COLLISION_TAG = "farlands_echoes.collision";
	public static final String FAKE_PLAYER_TAG = "farlands_echoes.fake_player";
	public static final String FAKE_ATTACKABLE_TAG = "farlands_echoes.fake_attackable";
	public static final String ECHO_PROJECTILE_TAG = "farlands_echoes.projectile";
	public static final String ECHO_MOUNT_TAG = "farlands_echoes.mount";

	/** Still reads the frames that older versions kept inside echoes.json, but does not write them there. */
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting()
			.addSerializationExclusionStrategy(new ExclusionStrategy() {
				@Override
				public boolean shouldSkipField(FieldAttributes field) {
					return field.getDeclaringClass() == SavedEcho.class && field.getName().equals("frames");
				}

				@Override
				public boolean shouldSkipClass(Class<?> type) {
					return false;
				}
			}).create();
	private static final int INVITE_LIFETIME_TICKS = 20 * 60;
	private static final String NO_COLLISION_TEAM = "fe_no_collision";
	private static EchoManager instance;

	private final MinecraftServer server;
	private final EchoStorage storage;
	private final List<SavedEcho> echoes = new ArrayList<>();
	private final List<EchoGroup> groups = new ArrayList<>();
	private final Map<String, MaskProfile> masks = new HashMap<>();
	private final Set<RecordingSession> recordingSessions = new LinkedHashSet<>();
	private final Map<UUID, RecordingSession> sessionsByPlayer = new HashMap<>();
	private final Map<UUID, PendingInvite> pendingInvites = new HashMap<>();
	private final Map<String, Entity> playbackVehicles = new HashMap<>();
	/** Every entity this manager spawned and still uses. Anything else carrying our tags is a leftover. */
	private final Set<Entity> ownEntities = Collections.newSetFromMap(new IdentityHashMap<>());
	private final List<Entity> strayEntities = new ArrayList<>();
	private final Map<UUID, Integer> maskRequests = new HashMap<>();

	private EchoSettings settings = new EchoSettings();

	private EchoManager(MinecraftServer server) {
		this.server = server;
		this.storage = new EchoStorage(server.getWorldPath(LevelResource.ROOT).resolve("farlands_echoes"));
		load();
		for (ServerLevel level : server.getAllLevels()) {
			for (Entity entity : level.getAllEntities()) {
				entityLoaded(entity);
			}
		}
	}

	public static EchoManager get() {
		if (instance == null) {
			throw new IllegalStateException("Echo manager is not running");
		}
		return instance;
	}

	public static EchoManager current() {
		return instance;
	}

	public static void start(MinecraftServer server) {
		instance = new EchoManager(server);
	}

	public static void stop(MinecraftServer server) {
		if (instance != null) {
			instance.prepareForShutdown();
			instance.storage.close();
			instance.save();
			instance = null;
		}
	}

	public static void tick(MinecraftServer server) {
		if (instance != null) {
			instance.removeStrayEntities();
			instance.maintainFakeMembers();
			instance.captureTick();
			instance.playbackTick();
			instance.expireInvites();
		}
	}

	public EchoSettings settings() {
		return settings;
	}

	public void settingsChanged() {
		settings.sanitize();
		save();
	}

	public OperationResult beginRecording(ServerPlayer player) {
		RecordingSession existing = sessionsByPlayer.get(player.getUUID());
		if (existing != null) {
			if (!existing.controllerUuid.equals(player.getUUID())) {
				return failure("Only " + existing.controllerName + " can control this recording.");
			}
			if (!existing.paused) {
				return failure("Already recording.");
			}
			return resumeRecording(player);
		}
		if (settings.maximumEchoes == 0) {
			return failure("Echoes are disabled.");
		}

		EchoGroup group = findGroup(player.getUUID());
		List<RecordingTrack> tracks = recordingTracksFor(player);
		if (tracks.isEmpty()) {
			return failure("No players to record.");
		}
		if (echoes.size() + tracks.size() > settings.maximumEchoes) {
			return failure("Too many echoes!");
		}
		for (RecordingTrack track : tracks) {
			if (sessionsByPlayer.containsKey(track.sourceUuid)) {
				return failure(track.sourceName + " is already being recorded. That recording has to be stopped first.");
			}
		}

		RecordingSession session = new RecordingSession(player, tracks, group == null ? null : group.id);
		recordingSessions.add(session);
		for (RecordingTrack track : tracks) {
			if (!track.fake) {
				sessionsByPlayer.put(track.sourceUuid, session);
				ServerPlayer participant = server.getPlayerList().getPlayer(track.sourceUuid);
				if (group != null && participant != null) {
					participant.sendSystemMessage(Component.literal(player.getScoreboardName()
							+ " started an echo recording. You are part of this recording.")
							.withStyle(ChatFormatting.AQUA));
				}
			}
		}
		return success("Recording started (" + tracks.size() + ").");
	}

	public OperationResult resumeRecording(ServerPlayer player) {
		RecordingSession session = sessionsByPlayer.get(player.getUUID());
		if (session == null) {
			return failure("Not recording.");
		}
		if (!session.controllerUuid.equals(player.getUUID())) {
			return failure("Only " + session.controllerName + " can resume it.");
		}
		if (!session.paused) {
			return failure("Not paused.");
		}
		session.paused = false;
		return success("Recording resumed.");
	}

	public OperationResult pauseRecording(ServerPlayer player) {
		RecordingSession session = sessionsByPlayer.get(player.getUUID());
		if (session == null) {
			return failure("Not recording.");
		}
		if (!session.controllerUuid.equals(player.getUUID())) {
			return failure("Only " + session.controllerName + " can pause it.");
		}
		if (session.paused) {
			return failure("Already paused.");
		}
		session.paused = true;
		return success("Recording paused.");
	}

	public OperationResult finishRecording(ServerPlayer player) {
		RecordingSession session = sessionsByPlayer.get(player.getUUID());
		if (session == null) {
			return failure("Not recording.");
		}
		if (!canStopSession(session, player)) {
			return failure("Only " + session.controllerName + " can stop it.");
		}
		if (session.recordedTicks < 2) {
			return failure("Recording too short.");
		}
		// Someone who left right at the start has nothing to show and must not hold up the others.
		List<RecordingTrack> tracks = session.tracks.stream().filter(track -> !track.frames.isEmpty()).toList();
		if (echoes.size() + tracks.size() > settings.maximumEchoes) {
			return failure("Too many echoes!");
		}

		removeSession(session);
		List<SavedEcho> created = new ArrayList<>();
		for (RecordingTrack track : tracks) {
			SavedEcho echo = createEcho(track);
			echoes.add(echo);
			created.add(echo);
		}
		findBlockOrigins(created);
		for (SavedEcho echo : created) {
			echo.initializeRuntime();
			storeRecording(echo);
		}
		return created.isEmpty()
				? failure("Could not create echoes.")
				: success("Saved " + created.size() + " echo(es).");
	}

	public List<String> echoNames(Boolean enabled) {
		LinkedHashSet<String> names = new LinkedHashSet<>();
		for (SavedEcho echo : echoes) {
			if (enabled == null || echo.isEnabled() == enabled) {
				names.add(Integer.toString(echo.numericId));
				names.add(echo.name);
			}
		}
		return new ArrayList<>(names);
	}

	public Component echoList() {
		if (echoes.isEmpty()) {
			return Component.literal("No echoes have been created.");
		}
		Component result = Component.literal("Echoes (oldest first):");
		for (int index = 0; index < echoes.size(); index++) {
			SavedEcho echo = echoes.get(index);
			String alias = echo.name.equals(Integer.toString(echo.numericId)) ? "" : " — " + echo.name;
			String source = echo.sourceName == null ? "" : " [" + echo.sourceName + "]";
			String suffix = echo.isEnabled() ? "" : " (disabled)";
			result = result.copy().append(Component.literal("\n" + (index + 1) + ". #" + echo.numericId + alias + source + suffix)
					.withStyle(echo.isEnabled() ? ChatFormatting.AQUA : ChatFormatting.GRAY));
		}
		return result;
	}

	public OperationResult renameEcho(String oldName, String newName) {
		SavedEcho echo = findEcho(oldName);
		if (echo == null) {
			return failure("Unknown echo: " + oldName);
		}
		String cleaned = newName.trim();
		if (cleaned.isEmpty() || cleaned.length() > 64 || cleaned.equalsIgnoreCase("all")) {
			return failure("Echo aliases must contain 1-64 characters and cannot be 'all'.");
		}
		try {
			int numeric = Integer.parseInt(cleaned);
			if (numeric != echo.numericId && findEchoById(numeric) != null) {
				return failure("That number is already another echo's ID.");
			}
		} catch (NumberFormatException ignored) {
		}
		SavedEcho collision = findEcho(cleaned);
		if (collision != null && collision != echo) {
			return failure("An echo named '" + cleaned + "' already exists.");
		}
		echo.name = cleaned;
		save();
		return success("Renamed: " + cleaned);
	}

	public OperationResult deleteEcho(String name) {
		SavedEcho echo = findEcho(name);
		if (echo == null) {
			return failure("Unknown echo: " + name);
		}
		removeFromWorld(echo);
		echoes.remove(echo);
		save();
		storage.deleteRecording(echo.id);
		return success("Deleted: " + echo.name);
	}

	public OperationResult deleteAllEchoes() {
		if (!settings.allowDeletingAllEchoes) {
			return failure("Deleting all echoes is disabled.");
		}
		int count = echoes.size();
		List<SavedEcho> deleted = new ArrayList<>(echoes);
		deleted.forEach(this::removeFromWorld);
		echoes.clear();
		save();
		deleted.forEach(echo -> storage.deleteRecording(echo.id));
		return success("Deleted " + count + " echo(es).");
	}

	public OperationResult setEchoEnabled(String name, boolean enabled) {
		SavedEcho echo = findEcho(name);
		if (echo == null) {
			return failure("Unknown echo: " + name);
		}
		if (echo.isEnabled() == enabled) {
			return failure("Echo '" + echo.name + "' is already " + (enabled ? "enabled" : "disabled") + ".");
		}
		int startFrame = 0;
		boolean resetOnNextTick = enabled;
		if (!enabled) {
			removeFromWorld(echo);
			echo.enabled = false;
		} else {
			SavedEcho sibling = activeRecordingSibling(echo);
			if (sibling != null) {
				startFrame = sibling.frameIndex;
				resetOnNextTick = false;
			}
			if (level(echo.dimension) == null) {
				return failure("The echo's dimension is unavailable.");
			}
			echo.enabled = true;
		}
		echo.frameIndex = startFrame;
		echo.needsReset = resetOnNextTick;
		save();
		return success((enabled ? "Enabled: " : "Disabled: ") + echo.name);
	}

	/** Takes an echo out of the world and puts back the blocks it changed. */
	private void removeFromWorld(SavedEcho echo) {
		resetEchoWorld(echo, true);
		cleanupProjectiles(echo);
		despawn(echo);
	}

	private SavedEcho activeRecordingSibling(SavedEcho echo) {
		if (echo.recordingId == null) {
			return null;
		}
		for (SavedEcho candidate : echoes) {
			if (candidate != echo && candidate.isEnabled()
					&& echo.recordingId.equals(candidate.recordingId)
					&& candidate.frames != null && !candidate.frames.isEmpty()) {
				return candidate;
			}
		}
		return null;
	}

	public OperationResult syncEcho(String name) {
		SavedEcho echo = findEcho(name);
		if (echo == null) {
			return failure("Unknown echo: " + name);
		}
		echo.settings = settings.copy();
		applyEntitySettings(echo, liveEntity(echo));
		save();
		return success("Synced: " + echo.name);
	}

	public OperationResult syncAllEchoes() {
		for (SavedEcho echo : echoes) {
			echo.settings = settings.copy();
			applyEntitySettings(echo, liveEntity(echo));
		}
		save();
		return success("Synced " + echoes.size() + " echo(es).");
	}

	public OperationResult teleportToEcho(ServerPlayer player, String name) {
		SavedEcho echo = findEcho(name);
		if (echo == null) {
			return failure("Unknown echo: " + name);
		}
		ServerLevel level = level(echo.dimension);
		if (level == null || echo.frames.isEmpty()) {
			return failure("The echo's dimension is unavailable.");
		}
		Mannequin entity = liveEntity(echo);
		EchoFrame frame = echo.frames.get(Math.min(echo.frameIndex, echo.frames.size() - 1));
		double x = entity == null ? frame.x : entity.getX();
		double y = entity == null ? frame.y : entity.getY();
		double z = entity == null ? frame.z : entity.getZ();
		player.teleportTo(level, x, y, z, Set.of(), frame.yaw, frame.pitch, false);
		return success("Teleported: " + echo.name);
	}

	public OperationResult setMask(ServerPlayer player, String profileName) {
		String cleaned = profileName.trim();
		if (!cleaned.matches("[A-Za-z0-9_]{1,16}")) {
			return failure("Invalid player name.");
		}
		UUID uuid = player.getUUID();
		int request = maskRequests.merge(uuid, 1, Integer::sum);
		lookUpProfile(cleaned, profile -> {
			ServerPlayer online = server.getPlayerList().getPlayer(uuid);
			if (online == null || maskRequests.get(uuid) != request) {
				return;
			}
			OperationResult result = profile == null ? failure("Profile not found: " + cleaned) : applyMask(online, profile);
			online.sendSystemMessage(Component.literal(result.message())
					.withStyle(result.success() ? ChatFormatting.WHITE : ChatFormatting.RED));
		});
		return success("Looking up " + cleaned + "...");
	}

	private OperationResult applyMask(ServerPlayer player, GameProfile targetProfile) {
		MaskProfile previous = masks.get(player.getUUID().toString());
		MaskProfile mask = new MaskProfile();
		mask.name = targetProfile.name();
		masks.put(player.getUUID().toString(), mask);
		try {
			refreshMaskDisplay(player);
			updateGroupMemberName(player.getUUID(), targetProfile.name());
			broadcastMask(player.getUUID(), targetProfile);
			save();
			return success("Mask: " + targetProfile.name());
		} catch (RuntimeException exception) {
			if (previous == null) {
				masks.remove(player.getUUID().toString());
			} else {
				masks.put(player.getUUID().toString(), previous);
			}
			FarlandsEchoes.LOGGER.error("Could not apply mask {} to {}", mask.name, player.getUUID(), exception);
			return failure("Mask failed. Check the server log.");
		}
	}

	public OperationResult clearMask(ServerPlayer player) {
		maskRequests.merge(player.getUUID(), 1, Integer::sum);
		MaskProfile removed = masks.remove(player.getUUID().toString());
		if (removed == null) {
			return failure("No mask set.");
		}
		try {
			refreshMaskDisplay(player);
			updateGroupMemberName(player.getUUID(), player.getGameProfile().name());
			broadcastMask(player.getUUID(), null);
			save();
			return success("Mask cleared.");
		} catch (RuntimeException exception) {
			masks.put(player.getUUID().toString(), removed);
			FarlandsEchoes.LOGGER.error("Could not clear mask for {}", player.getUUID(), exception);
			return failure("Could not clear mask.");
		}
	}

	public OperationResult createGroup(ServerPlayer leader) {
		if (findGroup(leader.getUUID()) != null) {
			return failure("You are already in an echo group.");
		}
		if (settings.maximumGroups == 0) {
			return failure("Groups are disabled!");
		}
		if (groups.size() >= settings.maximumGroups) {
			return failure("Too many groups!");
		}
		EchoGroup group = new EchoGroup();
		group.id = UUID.randomUUID().toString();
		group.leaderUuid = leader.getUUID().toString();
		group.leaderName = leader.getScoreboardName();
		group.members.add(GroupMember.real(leader));
		groups.add(group);
		refreshCommands(leader);
		save();
		return success("Group created.");
	}

	public OperationResult leaveGroup(ServerPlayer player) {
		EchoGroup group = findGroup(player.getUUID());
		if (group == null) {
			return failure("You are not in an echo group.");
		}
		if (group.isLeader(player.getUUID())) {
			return failure("Group leaders must use /echo group disband.");
		}
		if (sessionsByPlayer.containsKey(player.getUUID())) {
			return failure("You cannot leave while the group is recording.");
		}
		group.members.removeIf(member -> member.matches(player.getUUID()));
		refreshCommands(player);
		save();
		return success("Left group.");
	}

	public OperationResult disbandGroup(ServerPlayer player) {
		EchoGroup group = findGroup(player.getUUID());
		if (group == null) {
			return failure("You have no echo group to disband.");
		}
		if (!group.isLeader(player.getUUID())) {
			return failure("Only an echo group leader can disband the group.");
		}
		if (groupHasRecording(group)) {
			return failure("Stop the active group recording before disbanding.");
		}
		for (GroupMember member : group.members) {
			removeFakeMemberEntity(member);
		}
		groups.remove(group);
		pendingInvites.values().removeIf(invite -> invite.groupId.equals(group.id));
		for (GroupMember member : group.members) {
			if (!member.fake) {
				try {
					ServerPlayer online = server.getPlayerList().getPlayer(UUID.fromString(member.uuid));
					if (online != null) {
						refreshCommands(online);
					}
				} catch (IllegalArgumentException ignored) {
				}
			}
		}
		save();
		return success("Group disbanded.");
	}

	public OperationResult kickGroupMember(ServerPlayer leader, String memberName) {
		EchoGroup group = findGroup(leader.getUUID());
		if (group == null || !group.isLeader(leader.getUUID())) {
			return failure("Only an echo group leader can kick members.");
		}
		if (groupHasRecording(group)) {
			return failure("Stop the active group recording before kicking members.");
		}
		GroupMember member = group.findMember(memberName);
		if (member == null) {
			return failure("That player is not in your echo group.");
		}
		if (member.uuid.equals(group.leaderUuid)) {
			return failure("The group leader cannot be kicked.");
		}
		removeFakeMemberEntity(member);
		group.members.remove(member);
		if (!member.fake) {
			try {
				ServerPlayer kicked = server.getPlayerList().getPlayer(UUID.fromString(member.uuid));
				if (kicked != null) {
					refreshCommands(kicked);
				}
			} catch (IllegalArgumentException ignored) {
			}
		}
		save();
		return success("Removed: " + member.name);
	}

	public Component groupList(ServerPlayer player) {
		EchoGroup group = findGroup(player.getUUID());
		if (group == null) {
			return Component.literal("You are not in an echo group.");
		}
		Component result = Component.literal("Echo group led by " + group.leaderName + ":");
		for (GroupMember member : group.members) {
			String suffix = member.fake ? " (fake player)" : member.uuid.equals(group.leaderUuid) ? " (leader)" : "";
			result = result.copy().append(Component.literal("\n- " + member.name + suffix));
		}
		return result;
	}

	public List<String> groupMemberNames(ServerPlayer player) {
		EchoGroup group = findGroup(player.getUUID());
		if (group == null) {
			return List.of();
		}
		return group.members.stream().map(member -> member.name).toList();
	}

	public OperationResult inviteToGroup(ServerPlayer leader, String targetName) {
		EchoGroup group = findGroup(leader.getUUID());
		if (group == null || !group.isLeader(leader.getUUID())) {
			return failure("Only an echo group leader can invite players.");
		}
		if (group.members.size() >= settings.maximumPlayersInGroup) {
			return failure("Too many players in this group!");
		}
		if (group.findMember(targetName) != null) {
			return failure(targetName + " is already in your echo group.");
		}

		ServerPlayer target = findOnlinePlayer(targetName);
		if (target != null) {
			if (findGroup(target.getUUID()) != null) {
				return failure(target.getScoreboardName() + " is already in another echo group.");
			}
			PendingInvite invite = new PendingInvite();
			invite.groupId = group.id;
			invite.leaderName = leader.getScoreboardName();
			invite.expiresAtTick = server.getTickCount() + INVITE_LIFETIME_TICKS;
			pendingInvites.put(target.getUUID(), invite);
			target.sendSystemMessage(Component.literal(leader.getScoreboardName()
					+ " invited you to an echo group. Use /echo accept or /echo refuse.")
					.withStyle(ChatFormatting.AQUA));
			return success("Invited: " + target.getScoreboardName());
		}

		if (!settings.allowFakePlayers) {
			return failure("That player is offline and AllowFakePlayers is false.");
		}
		return createFakeGroupMember(group, leader, targetName);
	}

	/** Tab completion offers masked names, so both the real and the masked name have to work. */
	private ServerPlayer findOnlinePlayer(String name) {
		ServerPlayer exact = server.getPlayerList().getPlayerByName(name);
		if (exact != null) {
			return exact;
		}
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			if (player.getScoreboardName().equalsIgnoreCase(name)) {
				return player;
			}
		}
		return null;
	}

	public OperationResult acceptInvite(ServerPlayer player) {
		PendingInvite invite = pendingInvites.remove(player.getUUID());
		if (invite == null || invite.expiresAtTick < server.getTickCount()) {
			return failure("You do not have a pending echo group invitation.");
		}
		EchoGroup group = findGroupById(invite.groupId);
		if (group == null) {
			return failure("That echo group no longer exists.");
		}
		if (findGroup(player.getUUID()) != null) {
			return failure("You are already in an echo group.");
		}
		if (group.members.size() >= settings.maximumPlayersInGroup) {
			return failure("Too many players in that group!");
		}
		group.members.add(GroupMember.real(player));
		refreshCommands(player);
		save();
		return success("Joined " + invite.leaderName + "'s group.");
	}

	public OperationResult refuseInvite(ServerPlayer player) {
		PendingInvite invite = pendingInvites.remove(player.getUUID());
		return invite == null
				? failure("You do not have a pending echo group invitation.")
				: success("You refused the echo group invitation.");
	}

	public void markUse(ServerPlayer player, InteractionHand hand) {
		RecordingTrack track = trackFor(player);
		if (track != null) {
			queueSwing(track, hand);
		}
	}

	public void markSwing(ServerPlayer player) {
		RecordingTrack track = trackFor(player);
		if (track != null) {
			queueSwing(track, InteractionHand.MAIN_HAND);
		}
	}

	public void markAttack(ServerPlayer player, InteractionHand hand, Entity target) {
		RecordingTrack track = trackFor(player);
		if (track != null) {
			queueSwing(track, hand);
			track.pendingActions.add(EchoAction.attack(target, hand.name()));
		}
	}

	private void queueSwing(RecordingTrack track, InteractionHand hand) {
		if (!track.pendingSwing && track.swingCooldown <= 0) {
			track.pendingSwing = true;
			track.pendingSwingHand = hand.name();
			track.swingCooldown = 6;
		}
	}

	public void watchBlockInteraction(ServerPlayer player, BlockHitResult hit) {
		RecordingTrack track = trackFor(player);
		if (track == null || !(player.level() instanceof ServerLevel level)) {
			return;
		}
		BlockPos center = hit.getBlockPos();
		watchBlock(track, level, center);
		watchBlock(track, level, center.relative(hit.getDirection()));
		for (net.minecraft.core.Direction direction : net.minecraft.core.Direction.values()) {
			watchBlock(track, level, center.relative(direction));
		}
	}

	public void notePlayerBlockInteraction(BlockHitResult hit) {
		BlockPos center = hit.getBlockPos();
		notePlayerBlockTouch(center);
		notePlayerBlockTouch(center.relative(hit.getDirection()));
		for (net.minecraft.core.Direction direction : net.minecraft.core.Direction.values()) {
			notePlayerBlockTouch(center.relative(direction));
		}
	}

	public void notePlayerBlockTouch(BlockPos pos) {
		String key = blockKey(pos);
		for (SavedEcho echo : echoes) {
			if (echo.blockOrigins.containsKey(key)) {
				echo.externallyTouchedBlocks.add(key);
			}
		}
	}

	public void watchBlockAttack(ServerPlayer player, BlockPos pos) {
		RecordingTrack track = trackFor(player);
		if (track != null && player.level() instanceof ServerLevel level) {
			watchBlock(track, level, pos);
		}
	}

	public void markBlockBroken(ServerPlayer player, BlockPos pos, BlockState before, BlockEntity blockEntity) {
		RecordingTrack track = trackFor(player);
		if (track == null || !(player.level() instanceof ServerLevel level)) {
			return;
		}
		WatchedBlock watched = track.watchedBlocks.remove(pos);
		String beforeData = blockEntitySnapshot(blockEntity);
		if (beforeData == null && watched != null) {
			beforeData = watched.blockEntityData;
		}
		track.pendingActions.add(EchoAction.blockChange(
				pos, before, level.getBlockState(pos), beforeData,
				blockEntitySnapshot(level.getBlockEntity(pos)), server.registryAccess()));
	}

	public void watchBlockUpdate(ServerPlayer player, BlockPos pos) {
		RecordingTrack track = trackFor(player);
		if (track != null && player.level() instanceof ServerLevel level) {
			watchBlock(track, level, pos);
		}
	}

	public void markProjectile(Entity entity) {
		if (!(entity instanceof Projectile projectile) || !(projectile.getOwner() instanceof ServerPlayer owner)) {
			return;
		}
		RecordingTrack track = trackFor(owner);
		if (track == null) {
			return;
		}
		Identifier id = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
		if (id != null) {
			track.pendingActions.add(EchoAction.projectile(entity, id.toString()));
		}
	}

	private void captureTick() {
		Iterator<RecordingSession> iterator = recordingSessions.iterator();
		while (iterator.hasNext()) {
			RecordingSession session = iterator.next();
			if (server.getPlayerList().getPlayer(session.controllerUuid) == null) {
				iterator.remove();
				removeSessionMappings(session);
				for (RecordingTrack track : session.tracks) {
					ServerPlayer participant = track.fake ? null : server.getPlayerList().getPlayer(track.sourceUuid);
					if (participant != null) {
						participant.sendSystemMessage(Component.literal(session.controllerName
								+ " left, so the echo recording was discarded.").withStyle(ChatFormatting.RED));
					}
				}
				continue;
			}
			if (session.paused) {
				continue;
			}
			for (RecordingTrack track : session.tracks) {
				captureTrack(session, track);
			}
			session.recordedTicks++;
		}
	}

	private void captureTrack(RecordingSession session, RecordingTrack track) {
		LivingEntity source = resolveTrackEntity(track);
		if (source == null || !track.isIn(source.level())) {
			if (source instanceof ServerPlayer player && !track.toldAboutDimension) {
				track.toldAboutDimension = true;
				player.sendSystemMessage(Component.literal(
						"Echoes stay in one dimension. Yours will stand still until you come back.")
						.withStyle(ChatFormatting.YELLOW));
			}
			track.watchedBlocks.clear();
			track.pendingActions.clear();
			track.pendingSwing = false;
			if (!track.frames.isEmpty()) {
				track.frames.add(track.frames.getLast().still());
			}
			return;
		}
		collectBlockChanges(track, source.level());
		boolean swingStarted = track.pendingSwing
				|| (track.swingCooldown <= 0 && Compat.isSwinging(source) && !track.wasSwinging);
		if (swingStarted) {
			track.swingCooldown = 6;
		}
		if (source.isDeadOrDying()) {
			track.recordedDeathTicks = Math.min(20, track.recordedDeathTicks + 1);
		} else {
			track.recordedDeathTicks = 0;
		}
		EchoFrame frame = EchoFrame.capture(source, server.registryAccess(), swingStarted,
				track.pendingSwingHand, track.recordedDeathTicks, track.pendingActions,
				track.frames.isEmpty() ? null : track.frames.getLast());
		if (track.frames.isEmpty() && session.recordedTicks > 0) {
			// Came in late: fill up the start so that every echo of the group has the same length.
			EchoFrame waiting = frame.still();
			waiting.equipment = frame.equipment;
			frame.equipment = null;
			track.frames.add(waiting);
			for (int tick = 1; tick < session.recordedTicks; tick++) {
				track.frames.add(waiting.still());
			}
		}
		track.frames.add(frame);
		snapshotVehicle(track, source.getVehicle());
		track.pendingActions.clear();
		track.pendingSwing = false;
		track.pendingSwingHand = null;
		if (track.swingCooldown > 0) {
			track.swingCooldown--;
		}
		track.wasSwinging = Compat.isSwinging(source);
	}

	/**
	 * Every enabled echo advances by one frame, whether or not anybody is near. That keeps
	 * the echoes of a group in step. The entity only exists while the chunk it stands in is
	 * loaded, and the mod never loads a chunk just to play an echo in it.
	 */
	private void playbackTick() {
		discardUnusedVehicles();
		for (SavedEcho saved : echoes) {
			if (!saved.isEnabled() || !saved.hasFrames()) {
				continue;
			}
			ServerLevel level = level(saved.dimension);
			if (level == null) {
				continue;
			}
			EchoFrame frame = saved.frames.get(saved.frameIndex);
			try {
				if (saved.needsReset) {
					resetEchoWorld(saved, false);
					cleanupProjectiles(saved);
					saved.needsReset = false;
				}
				if (!isLoaded(level, frame.x, frame.z)) {
					despawn(saved);
				} else if (liveEntity(saved) != null || spawnEcho(saved, level, frame)) {
					playFrame(saved, saved.entity, level, frame);
				}
			} catch (RuntimeException exception) {
				saved.enabled = false;
				despawn(saved);
				FarlandsEchoes.LOGGER.error("Disabled malformed echo '{}' instead of crashing playback", saved.name, exception);
				continue;
			}
			saved.frameIndex++;
			if (saved.frameIndex >= saved.frames.size()) {
				saved.frameIndex = 0;
				saved.needsReset = true;
			}
		}
	}

	private void playFrame(SavedEcho saved, Mannequin echo, ServerLevel level, EchoFrame frame) {
		if (saved.swingTicks > 0) {
			saved.swingTicks--;
		}
		applyVehicleFrame(saved, echo, level, frame);
		frame.applyVisuals(echo, server.registryAccess());
		if (frame.swing) {
			startSwing(saved, EchoFrame.parseHand(frame.swingHand));
		}
		applyBreakProgress(saved, echo, level, frame);
		for (EchoAction action : frame.actions) {
			if (frame.swing && EchoAction.USE.equals(action.type)) {
				continue;
			}
			playAction(saved, echo, level, action);
		}
		applyEntitySettings(saved, echo);
	}

	private static boolean isLoaded(ServerLevel level, double x, double z) {
		int chunkX = SectionPos.blockToSectionCoord(x);
		int chunkZ = SectionPos.blockToSectionCoord(z);
		return level.getChunkSource().getChunkNow(chunkX, chunkZ) != null
				&& level.areEntitiesLoaded(ChunkPos.pack(chunkX, chunkZ));
	}

	private static Mannequin liveEntity(SavedEcho saved) {
		return saved.entity == null || saved.entity.isRemoved() ? null : saved.entity;
	}

	private boolean addOwnEntity(ServerLevel level, Entity entity) {
		ownEntities.add(entity);
		if (level.addFreshEntity(entity)) {
			return true;
		}
		ownEntities.remove(entity);
		return false;
	}

	private void discardOwnEntity(Entity entity) {
		ownEntities.remove(entity);
		entity.discard();
	}

	private void despawn(SavedEcho saved) {
		if (saved.entity == null) {
			return;
		}
		clearBreakProgress(saved, saved.entity);
		clearCollisionTeam(saved.entity);
		discardOwnEntity(saved.entity);
		saved.entity = null;
	}

	/**
	 * Older versions saved echoes, fake players and mounts with the world, and could leave
	 * any number of copies behind. They are cleared as soon as their chunk loads.
	 */
	public void entityLoaded(Entity entity) {
		if (EchoEntityState.isManaged(entity) && !ownEntities.contains(entity)) {
			strayEntities.add(entity);
		}
	}

	private void removeStrayEntities() {
		if (strayEntities.isEmpty()) {
			return;
		}
		for (Entity stray : strayEntities) {
			if (stray.isRemoved()) {
				continue;
			}
			if (stray instanceof Container container) {
				container.clearContent();
			}
			clearCollisionTeam(stray);
			stray.discard();
		}
		FarlandsEchoes.LOGGER.info("Cleared {} leftover echo entities", strayEntities.size());
		strayEntities.clear();
	}

	private void playAction(SavedEcho saved, Mannequin echo, ServerLevel level, EchoAction action) {
		if (EchoAction.USE.equals(action.type)) {
			startSwing(saved, EchoFrame.parseHand(action.hand));
			return;
		}
		if (EchoAction.ATTACK_ENTITY.equals(action.type)) {
			try {
				Entity target = findPlaybackTarget(saved, action.targetUuid, level);
				if (target != null && target.distanceToSqr(echo) <= 100.0) {
					level.broadcastEntityEvent(target, (byte) 2);
				}
			} catch (IllegalArgumentException ignored) {
				// Old or malformed recordings simply skip the target reaction.
			}
			return;
		}
		if (EchoAction.BLOCK_CHANGE.equals(action.type)) {
			playBlockChange(saved, echo, level, action);
			return;
		}
		if (EchoAction.PROJECTILE.equals(action.type)) {
			spawnProjectile(saved, echo, level, action);
		}
	}

	private Entity findPlaybackTarget(SavedEcho attacker, String targetUuid, ServerLevel level) {
		for (SavedEcho candidate : echoes) {
			if (candidate.isEnabled()
					&& attacker.recordingId != null
					&& attacker.recordingId.equals(candidate.recordingId)
					&& targetUuid != null
					&& targetUuid.equals(candidate.sourceUuid)) {
				Mannequin echoTarget = liveEntity(candidate);
				if (echoTarget != null) {
					return echoTarget;
				}
			}
		}
		if (attacker.recordingParticipants != null && attacker.recordingParticipants.contains(targetUuid)) {
			return null;
		}
		try {
			return targetUuid == null ? null : level.getEntityInAnyDimension(UUID.fromString(targetUuid));
		} catch (IllegalArgumentException ignored) {
			return null;
		}
	}

	private void applyBreakProgress(SavedEcho saved, Mannequin echo, ServerLevel level, EchoFrame frame) {
		BlockPos current = frame.breakingBlock ? new BlockPos(frame.breakX, frame.breakY, frame.breakZ) : null;
		if (saved.lastBreakPos != null && !saved.lastBreakPos.equals(current)) {
			level.destroyBlockProgress(echo.getId(), saved.lastBreakPos, -1);
		}
		if (current != null) {
			level.destroyBlockProgress(echo.getId(), current, frame.breakStage);
			if (saved.swingTicks == 0 && saved.frameIndex % 6 == 0) {
				startSwing(saved, InteractionHand.MAIN_HAND);
			}
		}
		saved.lastBreakPos = current;
	}

	private void startSwing(SavedEcho saved, InteractionHand hand) {
		saved.swingSequence++;
		saved.swingTicks = 6;
		saved.swingOffHand = hand == InteractionHand.OFF_HAND;
	}

	private void applyVehicleFrame(SavedEcho saved, Mannequin echo, ServerLevel level, EchoFrame frame) {
		if (frame.vehicleUuid == null || frame.vehicleType == null) {
			if (echo.getVehicle() != null && EchoEntityState.isMount(echo.getVehicle())) {
				echo.stopRiding();
			}
			return;
		}
		String key = vehicleKey(saved.recordingId, frame.vehicleUuid);
		if (!isLoaded(level, frame.vehicleX, frame.vehicleZ)) {
			return;
		}
		Entity vehicle = playbackVehicles.get(key);
		if (vehicle == null || vehicle.isRemoved()) {
			Identifier typeId = Identifier.tryParse(frame.vehicleType);
			EntityType<?> type = typeId == null ? null : BuiltInRegistries.ENTITY_TYPE.getValue(typeId);
			if (type == null) {
				return;
			}
			vehicle = type.create(level, EntitySpawnReason.COMMAND);
			if (vehicle == null) {
				return;
			}
			loadVehicleSnapshot(vehicle, saved.vehicleData.get(frame.vehicleUuid));
			vehicle.addTag(ECHO_MOUNT_TAG);
			vehicle.setCustomName(Component.empty().withStyle(style -> style
					.withInsertion(EchoEntityState.mountMarker())));
			vehicle.setCustomNameVisible(false);
			Compat.setInvulnerable(vehicle, true);
			vehicle.setNoGravity(true);
			vehicle.noPhysics = true;
			vehicle.setSilent(true);
			vehicle.setPos(frame.vehicleX, frame.vehicleY, frame.vehicleZ);
			if (!addOwnEntity(level, vehicle)) {
				return;
			}
			playbackVehicles.put(key, vehicle);
		}
		vehicle.setPos(frame.vehicleX, frame.vehicleY, frame.vehicleZ);
		vehicle.setYRot(frame.vehicleYaw);
		vehicle.setXRot(frame.vehiclePitch);
		vehicle.setDeltaMovement(Vec3.ZERO);
		if (echo.getVehicle() != vehicle) {
			echo.stopRiding();
			echo.startRiding(vehicle, true, true);
		}
	}

	/** Mounts only exist while an echo rides them and the place is loaded. */
	private void discardUnusedVehicles() {
		if (playbackVehicles.isEmpty()) {
			return;
		}
		Set<String> activeKeys = new HashSet<>();
		for (SavedEcho saved : echoes) {
			if (!saved.isEnabled() || !saved.hasFrames()) {
				continue;
			}
			EchoFrame frame = saved.frames.get(saved.frameIndex);
			ServerLevel level = level(saved.dimension);
			if (frame.vehicleUuid != null && level != null && isLoaded(level, frame.vehicleX, frame.vehicleZ)) {
				activeKeys.add(vehicleKey(saved.recordingId, frame.vehicleUuid));
			}
		}
		playbackVehicles.entrySet().removeIf(entry -> {
			if (activeKeys.contains(entry.getKey())) {
				return false;
			}
			discardOwnEntity(entry.getValue());
			return true;
		});
	}

	private void playBlockChange(SavedEcho saved, Mannequin echo, ServerLevel level, EchoAction action) {
		BlockPos pos = action.blockPos();
		if (!level.isLoaded(pos)) {
			return;
		}
		BlockState before = action.before(server.registryAccess());
		BlockState after = action.after(server.registryAccess());
		if (!level.getBlockState(pos).equals(before)) {
			return;
		}
		if (action.beforeBlockEntity != null
				&& !java.util.Objects.equals(action.beforeBlockEntity, blockEntitySnapshot(level.getBlockEntity(pos)))) {
			return;
		}
		if (after.isAir() && saved.settings.echoBlockDrops) {
			level.destroyBlock(pos, true, echo);
		} else {
			level.setBlock(pos, after, 3);
		}
		saved.changedBlocks.add(blockKey(pos));
		applyBlockEntitySnapshot(level, pos, action.afterBlockEntity);
	}

	private void spawnProjectile(SavedEcho saved, Mannequin echo, ServerLevel level, EchoAction action) {
		Identifier id = Identifier.tryParse(action.entityType);
		if (id == null) {
			return;
		}
		EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.getValue(id);
		if (type == null) {
			return;
		}
		Entity projectileEntity = type.create(level, EntitySpawnReason.TRIGGERED);
		if (!(projectileEntity instanceof Projectile projectile)) {
			return;
		}
		projectile.setOwner(echo);
		projectile.setPos(action.preciseX, action.preciseY, action.preciseZ);
		projectile.setYRot(action.yaw);
		projectile.setXRot(action.pitch);
		projectile.setDeltaMovement(action.velocityX, action.velocityY, action.velocityZ);
		projectile.noPhysics = true;
		if (projectile instanceof net.minecraft.world.entity.projectile.arrow.AbstractArrow arrow) {
			arrow.setNoPhysics(true);
		}
		Compat.setInvulnerable(projectile, true);
		projectile.addTag(ECHO_PROJECTILE_TAG);
		projectile.setCustomName(Component.empty().withStyle(style -> style
				.withInsertion(EchoEntityState.projectileMarker())));
		projectile.setCustomNameVisible(false);
		if (addOwnEntity(level, projectile)) {
			saved.spawnedProjectiles.add(projectile);
		}
	}

	private SavedEcho createEcho(RecordingTrack track) {
		SavedEcho saved = new SavedEcho();
		saved.id = UUID.randomUUID().toString();
		saved.numericId = allocateEchoId();
		saved.name = Integer.toString(saved.numericId);
		saved.recordingId = track.recordingId;
		saved.sourceUuid = track.sourceUuid.toString();
		saved.recordingParticipants = new ArrayList<>(track.recordingParticipants);
		saved.dimension = track.dimension;
		saved.sourceName = track.sourceName;
		saved.mainArm = track.mainArm.name();
		saved.frames = track.frames;
		saved.vehicleData = new HashMap<>(track.vehicleData);
		saved.settings = settings.copy();
		saved.enabled = true;
		if (track.resolvedProfile != null) {
			saved.rememberProfile(track.resolvedProfile);
		}
		return saved;
	}

	private void storeRecording(SavedEcho echo) {
		storage.writeRecording(echo.id, echo.frames, () -> {
			echo.stored = true;
			runOnServer(this::save);
		});
	}

	private boolean spawnEcho(SavedEcho saved, ServerLevel level, EchoFrame frame) {
		Mannequin entity = Compat.MANNEQUIN.create(level, EntitySpawnReason.COMMAND);
		if (entity == null) {
			return false;
		}
		entity.addTag(ECHO_TAG);
		entity.addTag("farlands_echoes.id." + saved.id);
		Compat.setInvulnerable(entity, true);
		entity.setNoGravity(true);
		entity.setSilent(true);
		try {
			entity.setMainArm(net.minecraft.world.entity.HumanoidArm.valueOf(saved.mainArm));
		} catch (IllegalArgumentException | NullPointerException ignored) {
			entity.setMainArm(net.minecraft.world.entity.HumanoidArm.RIGHT);
		}
		((MannequinAccessor) entity).farlandsEchoes$setHideDescription(true);
		ResolvableProfile known = saved.knownProfile();
		if (known != null) {
			((MannequinAccessor) entity).farlandsEchoes$setProfile(known);
		} else {
			showProfile(entity, saved.sourceName, saved::rememberProfile);
		}
		frame.applyVisuals(entity, server.registryAccess());
		applyEntitySettings(saved, entity);
		if (!addOwnEntity(level, entity)) {
			clearCollisionTeam(entity);
			return false;
		}
		saved.entity = entity;
		return true;
	}

	private void applyEntitySettings(SavedEcho saved, Mannequin entity) {
		if (entity == null) {
			return;
		}
		entity.addTag(ECHO_TAG);
		boolean hitbox = saved.isEnabled() && saved.settings.echoHitboxes;
		boolean collision = saved.isEnabled() && saved.settings.echoCollisions;
		setTag(entity, ECHO_HITBOX_TAG, hitbox);
		setTag(entity, ECHO_COLLISION_TAG, collision);
		updateCollisionTeam(entity, collision);
		String visibleName = saved.sourceName == null || saved.sourceName.isBlank() ? saved.name : saved.sourceName;
		if (settings.echoIDs) {
			visibleName += " [#" + saved.numericId + "]";
		}
		entity.setCustomName(Component.literal(visibleName).withStyle(style -> style
				.withInsertion(EchoEntityState.echoMarker(
						hitbox,
						collision,
						saved.swingSequence,
						saved.swingOffHand,
						entity.deathTime,
						entity.hurtTime))));
		entity.setCustomNameVisible(saved.isEnabled() && saved.settings.echoNameTags);
	}

	private void updateCollisionTeam(Entity entity, boolean collides) {
		Scoreboard scoreboard = server.getScoreboard();
		PlayerTeam team = scoreboard.getPlayerTeam(NO_COLLISION_TEAM);
		if (team == null) {
			team = scoreboard.addPlayerTeam(NO_COLLISION_TEAM);
			team.setCollisionRule(Team.CollisionRule.NEVER);
		}
		String entry = entity.getScoreboardName();
		if (collides) {
			if (scoreboard.getPlayersTeam(entry) == team) {
				scoreboard.removePlayerFromTeam(entry, team);
			}
		} else if (scoreboard.getPlayersTeam(entry) != team) {
			scoreboard.addPlayerToTeam(entry, team);
		}
	}

	private void clearCollisionTeam(Entity entity) {
		Scoreboard scoreboard = server.getScoreboard();
		PlayerTeam team = scoreboard.getPlayerTeam(NO_COLLISION_TEAM);
		if (team != null && scoreboard.getPlayersTeam(entity.getScoreboardName()) == team) {
			scoreboard.removePlayerFromTeam(entity.getScoreboardName(), team);
		}
	}

	/**
	 * Puts back the blocks this echo changed. Blocks in unloaded chunks stay on the list
	 * for the next loop, unless {@code loadChunks} asks for the job to be finished now.
	 */
	private void resetEchoWorld(SavedEcho saved, boolean loadChunks) {
		ServerLevel level = level(saved.dimension);
		if (level == null) {
			return;
		}
		Iterator<String> iterator = saved.changedBlocks.iterator();
		while (iterator.hasNext()) {
			String key = iterator.next();
			BlockPos pos = parseBlockKey(key);
			if (pos != null && !loadChunks && !level.isLoaded(pos)) {
				continue;
			}
			iterator.remove();
			JsonElement origin = saved.blockOrigins.get(key);
			if (pos == null || origin == null || saved.externallyTouchedBlocks.contains(key)) {
				continue;
			}
			try {
				level.setBlock(pos, EchoAction.decodeState(origin, server.registryAccess()), 3);
				applyBlockEntitySnapshot(level, pos, saved.blockEntityOrigins.get(key));
			} catch (RuntimeException exception) {
				FarlandsEchoes.LOGGER.warn("Could not reset block {} for echo {}", pos, saved.name, exception);
			}
		}
		saved.externallyTouchedBlocks.retainAll(saved.changedBlocks);
	}

	/**
	 * Works out what the touched blocks looked like before the recording. Members of a group
	 * can edit the same block, so the earliest change of any of them decides for all.
	 */
	private static void findBlockOrigins(List<SavedEcho> recording) {
		Map<String, JsonElement> blocks = new HashMap<>();
		Map<String, String> blockEntities = new HashMap<>();
		int length = recording.stream().mapToInt(echo -> echo.frames.size()).max().orElse(0);
		for (SavedEcho echo : recording) {
			echo.blockOrigins = new LinkedHashMap<>();
			echo.blockEntityOrigins = new HashMap<>();
		}
		for (int index = 0; index < length; index++) {
			for (SavedEcho echo : recording) {
				if (index >= echo.frames.size()) {
					continue;
				}
				for (EchoAction action : echo.frames.get(index).actions) {
					if (!EchoAction.BLOCK_CHANGE.equals(action.type)) {
						continue;
					}
					String key = blockKey(action.blockPos());
					if (blocks.putIfAbsent(key, action.beforeState) == null && action.beforeBlockEntity != null) {
						blockEntities.put(key, action.beforeBlockEntity);
					}
					echo.blockOrigins.putIfAbsent(key, blocks.get(key));
					if (blockEntities.containsKey(key)) {
						echo.blockEntityOrigins.put(key, blockEntities.get(key));
					}
				}
			}
		}
	}

	private String blockEntitySnapshot(BlockEntity blockEntity) {
		if (!(blockEntity instanceof SignBlockEntity)) {
			return null;
		}
		try {
			return blockEntity.saveWithFullMetadata(server.registryAccess()).toString();
		} catch (RuntimeException exception) {
			FarlandsEchoes.LOGGER.warn("Could not snapshot sign at {}", blockEntity.getBlockPos(), exception);
			return null;
		}
	}

	private void applyBlockEntitySnapshot(ServerLevel level, BlockPos pos, String snbt) {
		if (snbt == null) {
			return;
		}
		try {
			CompoundTag tag = TagParser.parseCompoundFully(snbt);
			BlockEntity restored = BlockEntity.loadStatic(pos, level.getBlockState(pos), tag, server.registryAccess());
			if (restored != null) {
				level.setBlockEntity(restored);
				restored.setChanged();
				level.sendBlockUpdated(pos, level.getBlockState(pos), level.getBlockState(pos), 3);
			}
		} catch (Exception exception) {
			FarlandsEchoes.LOGGER.warn("Could not replay block-entity data at {}", pos, exception);
		}
	}

	private void cleanupProjectiles(SavedEcho saved) {
		saved.spawnedProjectiles.forEach(this::discardOwnEntity);
		saved.spawnedProjectiles.clear();
	}

	/** The echo's mount is for show. With its cargo it would hand out a copy of every item when it disappears. */
	private static void stripVehicle(CompoundTag tag) {
		for (String field : List.of("UUID", "Pos", "Motion", "Rotation", "Passengers", "Leash", "leash",
				"Items", "LootTable", "LootTableSeed")) {
			tag.remove(field);
		}
	}

	private void snapshotVehicle(RecordingTrack track, Entity vehicle) {
		if (vehicle == null) {
			return;
		}
		String uuid = vehicle.getUUID().toString();
		if (track.vehicleData.containsKey(uuid)) {
			return;
		}
		try {
			TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, server.registryAccess());
			vehicle.saveWithoutId(output);
			CompoundTag tag = output.buildResult();
			stripVehicle(tag);
			track.vehicleData.put(uuid, tag.toString());
		} catch (RuntimeException exception) {
			FarlandsEchoes.LOGGER.warn("Could not snapshot ridden entity {}", vehicle.getType(), exception);
		}
	}

	private void loadVehicleSnapshot(Entity vehicle, String snbt) {
		if (snbt == null || snbt.isBlank()) {
			return;
		}
		try {
			CompoundTag tag = TagParser.parseCompoundFully(snbt);
			stripVehicle(tag);
			vehicle.load(TagValueInput.create(ProblemReporter.DISCARDING, server.registryAccess(), tag));
		} catch (Exception exception) {
			FarlandsEchoes.LOGGER.warn("Could not restore a recorded ridden entity; using its default appearance", exception);
		}
	}

	private void clearBreakProgress(SavedEcho saved, Mannequin echo) {
		ServerLevel level = level(saved.dimension);
		if (level != null && saved.lastBreakPos != null) {
			level.destroyBlockProgress(echo.getId(), saved.lastBreakPos, -1);
		}
		saved.lastBreakPos = null;
	}

	private static String vehicleKey(String recordingId, String sourceVehicleUuid) {
		return recordingId + "|" + sourceVehicleUuid;
	}

	private void prepareForShutdown() {
		for (SavedEcho echo : echoes) {
			resetEchoWorld(echo, false);
			cleanupProjectiles(echo);
			despawn(echo);
		}
		playbackVehicles.values().forEach(this::discardOwnEntity);
		playbackVehicles.clear();
		for (EchoGroup group : groups) {
			for (GroupMember member : group.members) {
				removeFakeMemberEntity(member);
			}
		}
		removeStrayEntities();
	}

	private List<RecordingTrack> recordingTracksFor(ServerPlayer initiator) {
		EchoGroup group = findGroup(initiator.getUUID());
		if (group == null) {
			return List.of(RecordingTrack.real(initiator, maskFor(initiator.getUUID())));
		}
		List<RecordingTrack> tracks = new ArrayList<>();
		for (GroupMember member : group.members) {
			if (member.fake) {
				LivingEntity fake = resolveGroupMemberEntity(member);
				if (fake != null) {
					tracks.add(RecordingTrack.fake(member, fake));
				}
				continue;
			}
			ServerPlayer online = server.getPlayerList().getPlayer(UUID.fromString(member.uuid));
			if (online != null) {
				tracks.add(RecordingTrack.real(online, maskFor(online.getUUID())));
			}
		}
		return tracks;
	}

	private OperationResult createFakeGroupMember(EchoGroup group, ServerPlayer leader, String targetName) {
		if (!targetName.matches("[A-Za-z0-9_]{1,16}")) {
			return failure("Fake player names must be valid Minecraft profile names.");
		}
		GroupMember member = GroupMember.fake(targetName, leader);
		if (!spawnFakeMember(member, leader.level())) {
			return failure("Minecraft could not create the fake player entity.");
		}
		group.members.add(member);
		save();
		return success("Added fake player " + targetName + ".");
	}

	private void watchBlock(RecordingTrack track, ServerLevel level, BlockPos pos) {
		track.watchedBlocks.putIfAbsent(pos.immutable(), new WatchedBlock(
				level.getBlockState(pos), blockEntitySnapshot(level.getBlockEntity(pos))));
	}

	private void collectBlockChanges(RecordingTrack track, Level level) {
		if (!(level instanceof ServerLevel serverLevel)) {
			track.watchedBlocks.clear();
			return;
		}
		for (Map.Entry<BlockPos, WatchedBlock> entry : track.watchedBlocks.entrySet()) {
			BlockState after = serverLevel.getBlockState(entry.getKey());
			String afterData = blockEntitySnapshot(serverLevel.getBlockEntity(entry.getKey()));
			if (!after.equals(entry.getValue().state) || !java.util.Objects.equals(afterData, entry.getValue().blockEntityData)) {
				track.pendingActions.add(EchoAction.blockChange(
						entry.getKey(), entry.getValue().state, after,
						entry.getValue().blockEntityData, afterData, server.registryAccess()));
			}
		}
		track.watchedBlocks.clear();
	}

	private void load() {
		if (!Files.exists(storage.index)) {
			return;
		}
		SaveData data;
		try (Reader reader = Files.newBufferedReader(storage.index, StandardCharsets.UTF_8)) {
			data = GSON.fromJson(reader, SaveData.class);
		} catch (IOException | RuntimeException exception) {
			// The next save replaces this file. Keep what is left of it.
			FarlandsEchoes.LOGGER.error("Could not load echoes from {}", storage.index, exception);
			storage.backUpIndex("damaged");
			return;
		}
		if (data == null) {
			return;
		}
		settings = data.settings == null ? new EchoSettings() : data.settings;
		settings.sanitize();
		if (data.groups != null) {
			groups.addAll(data.groups);
		}
		if (data.masks != null) {
			masks.putAll(data.masks);
		}
		if (data.echoes != null) {
			loadEchoes(data.echoes);
		}
		FarlandsEchoes.LOGGER.info("Loaded {} saved echoes and {} groups", echoes.size(), groups.size());
	}

	private void loadEchoes(List<SavedEcho> saved) {
		if (saved.stream().anyMatch(SavedEcho::hasFrames)) {
			FarlandsEchoes.LOGGER.info("Moving recordings from an older version into their own files");
			storage.backUpIndex("before-upgrade");
		}
		saved.parallelStream().forEach(echo -> {
			if (!echo.hasFrames()) {
				try {
					echo.frames = storage.readRecording(echo.id);
					echo.stored = true;
				} catch (IOException | RuntimeException exception) {
					FarlandsEchoes.LOGGER.error("Could not load the recording of echo '{}', leaving it out", echo.name, exception);
					return;
				}
			}
			EchoFrame previous = null;
			for (EchoFrame frame : echo.frames) {
				frame.afterLoad(previous);
				previous = frame;
			}
		});
		Set<Integer> claimedIds = new HashSet<>();
		Map<String, List<SavedEcho>> recordings = new LinkedHashMap<>();
		for (SavedEcho echo : saved) {
			if (!echo.hasFrames()) {
				continue;
			}
			if (echo.id == null || echo.id.isBlank()) {
				echo.id = UUID.randomUUID().toString();
			}
			if (echo.numericId <= 0) {
				try {
					int legacyId = Integer.parseInt(echo.name);
					if (legacyId > 0 && !claimedIds.contains(legacyId)) {
						echo.numericId = legacyId;
					}
				} catch (NumberFormatException | NullPointerException ignored) {
				}
			}
			if (echo.numericId <= 0 || claimedIds.contains(echo.numericId)) {
				echo.numericId = firstFreeId(claimedIds);
			}
			claimedIds.add(echo.numericId);
			if (echo.name == null || echo.name.isBlank()) {
				echo.name = Integer.toString(echo.numericId);
			}
			if (echo.sourceName == null || echo.sourceName.isBlank()) {
				echo.sourceName = echo.ownerName == null || echo.ownerName.isBlank() ? echo.name : echo.ownerName;
			}
			if (echo.recordingId == null || echo.recordingId.isBlank()) {
				echo.recordingId = echo.id;
			}
			if (echo.vehicleData == null) {
				echo.vehicleData = new HashMap<>();
			}
			if (echo.settings == null) {
				echo.settings = settings.copy();
			}
			if (echo.enabled == null) {
				echo.enabled = true;
			}
			echoes.add(echo);
			recordings.computeIfAbsent(echo.recordingId, ignored -> new ArrayList<>()).add(echo);
		}
		for (List<SavedEcho> recording : recordings.values()) {
			if (recording.stream().anyMatch(echo -> echo.blockOrigins == null || echo.blockEntityOrigins == null)) {
				findBlockOrigins(recording);
			}
		}
		for (SavedEcho echo : echoes) {
			echo.initializeRuntime();
			if (!echo.stored) {
				storeRecording(echo);
			}
		}
	}

	/** Runs later on the server thread, unless the server has stopped by then. */
	private void runOnServer(Runnable action) {
		server.execute(() -> {
			if (instance == this) {
				action.run();
			}
		});
	}

	private void save() {
		storage.writeIndex(new SaveData(this), GSON);
	}

	private void removeSession(RecordingSession session) {
		recordingSessions.remove(session);
		removeSessionMappings(session);
	}

	private void removeSessionMappings(RecordingSession session) {
		sessionsByPlayer.values().removeIf(value -> value == session);
	}

	private boolean canStopSession(RecordingSession session, ServerPlayer player) {
		if (session.controllerUuid.equals(player.getUUID())) {
			return true;
		}
		EchoGroup group = session.groupId == null ? null : findGroupById(session.groupId);
		return group != null && group.isLeader(player.getUUID());
	}

	private RecordingTrack trackFor(ServerPlayer player) {
		RecordingSession session = sessionsByPlayer.get(player.getUUID());
		RecordingTrack track = session == null || session.paused ? null : session.track(player.getUUID());
		return track != null && track.isIn(player.level()) ? track : null;
	}

	private LivingEntity resolveTrackEntity(RecordingTrack track) {
		if (!track.fake) {
			return server.getPlayerList().getPlayer(track.sourceUuid);
		}
		return resolveGroupMemberEntity(track.member);
	}

	private static LivingEntity resolveGroupMemberEntity(GroupMember member) {
		return member.entity == null || member.entity.isRemoved() ? null : member.entity;
	}

	private void removeFakeMemberEntity(GroupMember member) {
		if (member.entity != null) {
			discardOwnEntity(member.entity);
			member.entity = null;
		}
	}

	private SavedEcho findEcho(String name) {
		try {
			SavedEcho byId = findEchoById(Integer.parseInt(name));
			if (byId != null) {
				return byId;
			}
		} catch (NumberFormatException | NullPointerException ignored) {
		}
		for (SavedEcho echo : echoes) {
			if (echo.name != null && echo.name.equalsIgnoreCase(name)) {
				return echo;
			}
		}
		return null;
	}

	private SavedEcho findEchoById(int id) {
		for (SavedEcho echo : echoes) {
			if (echo.numericId == id) {
				return echo;
			}
		}
		return null;
	}

	private EchoGroup findGroup(UUID memberUuid) {
		for (EchoGroup group : groups) {
			if (group.hasMember(memberUuid)) {
				return group;
			}
		}
		return null;
	}

	private EchoGroup findGroupById(String id) {
		for (EchoGroup group : groups) {
			if (group.id.equals(id)) {
				return group;
			}
		}
		return null;
	}

	private boolean groupHasRecording(EchoGroup group) {
		for (GroupMember member : group.members) {
			try {
				if (!member.fake && sessionsByPlayer.containsKey(UUID.fromString(member.uuid))) {
					return true;
				}
			} catch (IllegalArgumentException ignored) {
			}
		}
		return false;
	}

	private MaskProfile maskFor(UUID uuid) {
		return masks.get(uuid.toString());
	}

	public boolean hasGroup(ServerPlayer player) {
		return findGroup(player.getUUID()) != null;
	}

	public boolean isGroupLeader(ServerPlayer player) {
		EchoGroup group = findGroup(player.getUUID());
		return group != null && group.isLeader(player.getUUID());
	}

	public void playerJoined(ServerPlayer player) {
		syncMasksTo(player);
		MaskProfile mask = maskFor(player.getUUID());
		if (mask == null) {
			return;
		}
		updateGroupMemberName(player.getUUID(), mask.name);
		refreshMaskDisplay(player);
		lookUpProfile(mask.name, target -> {
			if (target == null) {
				FarlandsEchoes.LOGGER.warn("Could not restore the skin of mask {} for {}", mask.name, player.getUUID());
			} else if (maskFor(player.getUUID()) == mask) {
				broadcastMask(player.getUUID(), target);
			}
		});
	}

	public void playerDisconnected(ServerPlayer player) {
		// Masks persist by UUID and are restored when the player rejoins.
	}

	public String maskedName(UUID uuid) {
		// Asked for every player name the server handles, so skip the lookup when nobody is masked.
		MaskProfile mask = masks.isEmpty() ? null : maskFor(uuid);
		return mask == null ? null : mask.name;
	}

	private int allocateEchoId() {
		for (int candidate = 1; candidate <= settings.maximumEchoes + echoes.size() + 1; candidate++) {
			if (findEchoById(candidate) == null) {
				return candidate;
			}
		}
		return echoes.size() + 1;
	}

	private static int firstFreeId(Set<Integer> claimed) {
		int candidate = 1;
		while (claimed.contains(candidate)) {
			candidate++;
		}
		return candidate;
	}

	/** Shows a skin by name at once and fills in the full profile when it arrives. */
	private void showProfile(Mannequin entity, String name, Consumer<GameProfile> onFound) {
		((MannequinAccessor) entity).farlandsEchoes$setProfile(ResolvableProfile.createUnresolved(name));
		lookUpProfile(name, profile -> {
			if (profile == null) {
				return;
			}
			onFound.accept(profile);
			if (!entity.isRemoved()) {
				((MannequinAccessor) entity).farlandsEchoes$setProfile(ResolvableProfile.createResolved(profile));
			}
		});
	}

	/**
	 * Asks Mojang for a profile without making the server wait for the answer. Minecraft
	 * caches the results. {@code onResult} runs on the server thread and gets null if the
	 * profile does not exist or could not be fetched.
	 */
	private void lookUpProfile(String name, Consumer<GameProfile> onResult) {
		CompletableFuture.supplyAsync(
				() -> server.services().profileResolver().fetchByName(name).orElse(null), Util.nonCriticalIoPool())
				.exceptionally(exception -> {
					FarlandsEchoes.LOGGER.warn("Could not resolve Minecraft profile {}", name, exception);
					return null;
				})
				.thenAccept(profile -> runOnServer(() -> onResult.accept(profile)));
	}

	private void refreshMaskDisplay(ServerPlayer changed) {
		server.getPlayerList().broadcastAll(new ClientboundPlayerInfoUpdatePacket(
				ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME, changed));
	}

	private void syncMasksTo(ServerPlayer player) {
		if (!ServerPlayNetworking.canSend(player, MaskSyncPayload.TYPE)) {
			return;
		}
		// Players who are offline announce their mask when they join.
		for (ServerPlayer online : server.getPlayerList().getPlayers()) {
			MaskProfile mask = maskFor(online.getUUID());
			if (mask == null) {
				continue;
			}
			lookUpProfile(mask.name, profile -> {
				if (profile != null && maskFor(online.getUUID()) == mask && !player.hasDisconnected()) {
					ServerPlayNetworking.send(player, new MaskSyncPayload(
							online.getUUID(), ResolvableProfile.createResolved(profile)));
				}
			});
		}
	}

	private void broadcastMask(UUID playerUuid, GameProfile profile) {
		MaskSyncPayload payload = new MaskSyncPayload(playerUuid,
				profile == null ? null : ResolvableProfile.createResolved(profile));
		for (ServerPlayer online : server.getPlayerList().getPlayers()) {
			if (ServerPlayNetworking.canSend(online, MaskSyncPayload.TYPE)) {
				ServerPlayNetworking.send(online, payload);
			}
		}
	}

	private void refreshCommands(ServerPlayer player) {
		server.getCommands().sendCommands(player);
	}

	private void updateGroupMemberName(UUID playerUuid, String name) {
		EchoGroup group = findGroup(playerUuid);
		if (group == null) {
			return;
		}
		for (GroupMember member : group.members) {
			if (member.matches(playerUuid)) {
				member.name = name;
			}
		}
		if (group.isLeader(playerUuid)) {
			group.leaderName = name;
		}
	}

	private void maintainFakeMembers() {
		boolean changed = false;
		for (EchoGroup group : groups) {
			Iterator<GroupMember> iterator = group.members.iterator();
			while (iterator.hasNext()) {
				GroupMember member = iterator.next();
				if (!member.fake) {
					continue;
				}
				Mannequin fake = member.entity;
				if (fake != null && fake.isDeadOrDying()) {
					// Minecraft plays the death animation and removes the entity itself.
					ownEntities.remove(fake);
					iterator.remove();
					changed = true;
					continue;
				}
				ServerLevel level = level(member.dimension);
				if (level == null) {
					continue;
				}
				if (fake == null || fake.isRemoved()) {
					// While the area is unloaded the member only exists as saved data.
					if (isLoaded(level, member.anchorX, member.anchorZ)) {
						spawnFakeMember(member, level);
					}
					continue;
				}
				member.anchorX = fake.getX();
				member.anchorY = fake.getY();
				member.anchorZ = fake.getZ();
				member.anchorYSet = true;
				member.yaw = fake.getYRot();
				member.pitch = fake.getXRot();
				if (!isLoaded(level, fake.getX(), fake.getZ())) {
					removeFakeMemberEntity(member);
				} else if (EchoEntityState.canAttackFake(fake) != settings.attackFakePlayers) {
					applyFakeSettings(member, fake);
				}
			}
		}
		if (changed) {
			save();
		}
	}

	private void applyFakeSettings(GroupMember member, Mannequin fake) {
		setTag(fake, FAKE_ATTACKABLE_TAG, settings.attackFakePlayers);
		Compat.setInvulnerable(fake, !settings.attackFakePlayers);
		fake.setCustomName(Component.literal(member.name).withStyle(style -> style
				.withInsertion(EchoEntityState.fakeMarker(settings.attackFakePlayers))));
	}

	private boolean spawnFakeMember(GroupMember member, ServerLevel level) {
		Mannequin fake = Compat.MANNEQUIN.create(level, EntitySpawnReason.COMMAND);
		if (fake == null) {
			return false;
		}
		if (!member.anchorYSet) {
			member.anchorY = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
					(int) Math.floor(member.anchorX), (int) Math.floor(member.anchorZ)) + 1.0;
			member.anchorYSet = true;
		}
		fake.addTag(FAKE_PLAYER_TAG);
		applyFakeSettings(member, fake);
		fake.setSilent(true);
		fake.setPos(member.anchorX, member.anchorY, member.anchorZ);
		fake.setYRot(member.yaw);
		fake.setXRot(member.pitch);
		fake.setCustomNameVisible(true);
		((MannequinAccessor) fake).farlandsEchoes$setHideDescription(true);
		showProfile(fake, member.name, profile -> { });
		if (!addOwnEntity(level, fake)) {
			return false;
		}
		member.entity = fake;
		return true;
	}

	private ServerLevel level(String dimension) {
		Identifier id = Identifier.tryParse(dimension);
		return id == null ? null : server.getLevel(ResourceKey.create(Registries.DIMENSION, id));
	}

	private void expireInvites() {
		int tick = server.getTickCount();
		pendingInvites.values().removeIf(invite -> invite.expiresAtTick < tick);
	}

	private static void setTag(Entity entity, String tag, boolean enabled) {
		if (enabled) {
			entity.addTag(tag);
		} else {
			entity.removeTag(tag);
		}
	}

	private static String blockKey(BlockPos pos) {
		return pos.getX() + "," + pos.getY() + "," + pos.getZ();
	}

	private static BlockPos parseBlockKey(String key) {
		try {
			String[] parts = key.split(",", 3);
			return new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
		} catch (RuntimeException exception) {
			return null;
		}
	}

	private static OperationResult success(String message) {
		return new OperationResult(true, message);
	}

	private static OperationResult failure(String message) {
		return new OperationResult(false, message);
	}

	public record OperationResult(boolean success, String message) {
	}

	private static final class RecordingSession {
		final String recordingId = UUID.randomUUID().toString();
		final UUID controllerUuid;
		final String controllerName;
		final List<RecordingTrack> tracks;
		final String groupId;
		boolean paused;
		int recordedTicks;

		RecordingSession(ServerPlayer controller, List<RecordingTrack> tracks, String groupId) {
			this.controllerUuid = controller.getUUID();
			this.controllerName = controller.getScoreboardName();
			this.tracks = tracks;
			this.groupId = groupId;
			List<String> participants = tracks.stream().map(track -> track.sourceUuid.toString()).toList();
			for (RecordingTrack track : tracks) {
				track.recordingId = recordingId;
				track.recordingParticipants = participants;
			}
		}

		RecordingTrack track(UUID uuid) {
			for (RecordingTrack track : tracks) {
				if (!track.fake && track.sourceUuid.equals(uuid)) {
					return track;
				}
			}
			return null;
		}
	}

	private static final class RecordingTrack {
		String recordingId;
		List<String> recordingParticipants = List.of();
		UUID sourceUuid;
		String sourceName;
		String profileName;
		String dimension;
		boolean fake;
		net.minecraft.world.entity.HumanoidArm mainArm;
		com.mojang.authlib.GameProfile resolvedProfile;
		List<EchoFrame> frames = new ArrayList<>();
		List<EchoAction> pendingActions = new ArrayList<>();
		Map<BlockPos, WatchedBlock> watchedBlocks = new LinkedHashMap<>();
		Map<String, String> vehicleData = new HashMap<>();
		boolean wasSwinging;
		boolean pendingSwing;
		String pendingSwingHand;
		int swingCooldown;
		int recordedDeathTicks;
		boolean toldAboutDimension;
		GroupMember member;

		boolean isIn(Level level) {
			return level.dimension().identifier().toString().equals(dimension);
		}

		static RecordingTrack real(ServerPlayer player, MaskProfile mask) {
			RecordingTrack track = new RecordingTrack();
			track.sourceUuid = player.getUUID();
			track.sourceName = mask == null ? player.getScoreboardName() : mask.name;
			track.profileName = track.sourceName;
			track.dimension = player.level().dimension().identifier().toString();
			track.mainArm = player.getMainArm();
			track.resolvedProfile = mask == null ? player.getGameProfile() : null;
			track.wasSwinging = Compat.isSwinging(player);
			return track;
		}

		static RecordingTrack fake(GroupMember member, LivingEntity entity) {
			RecordingTrack track = new RecordingTrack();
			track.sourceUuid = entity.getUUID();
			track.sourceName = member.name;
			track.profileName = member.name;
			track.dimension = entity.level().dimension().identifier().toString();
			track.fake = true;
			track.member = member;
			track.mainArm = entity.getMainArm();
			track.wasSwinging = Compat.isSwinging(entity);
			return track;
		}
	}

	private record WatchedBlock(BlockState state, String blockEntityData) {
	}

	private static final class SavedEcho {
		String id;
		int numericId;
		String name;
		String recordingId;
		String sourceUuid;
		List<String> recordingParticipants = new ArrayList<>();
		String dimension;
		String sourceName;
		String mainArm;
		String ownerName;
		List<EchoFrame> frames = new ArrayList<>();
		Map<String, String> vehicleData = new HashMap<>();
		EchoSettings settings;
		Boolean enabled;

		/** What each touched block looked like before the recording, by {@link #blockKey}. */
		Map<String, JsonElement> blockOrigins;
		Map<String, String> blockEntityOrigins;
		/** The recorded player's profile including the skin, so it does not depend on Mojang after a restart. */
		JsonElement profile;

		transient Mannequin entity;
		/** Whether the recording is on disk. Only then is the echo listed in echoes.json. */
		transient volatile boolean stored;
		transient int frameIndex;
		transient boolean needsReset;
		transient Set<String> changedBlocks = new LinkedHashSet<>();
		transient Set<Entity> spawnedProjectiles = new HashSet<>();
		transient Set<String> externallyTouchedBlocks = new HashSet<>();
		transient BlockPos lastBreakPos;
		transient int swingSequence;
		transient int swingTicks;
		transient boolean swingOffHand;

		boolean isEnabled() {
			return enabled == null || enabled;
		}

		boolean hasFrames() {
			return frames != null && !frames.isEmpty();
		}

		void rememberProfile(GameProfile resolved) {
			profile = ResolvableProfile.CODEC.encodeStart(JsonOps.INSTANCE, ResolvableProfile.createResolved(resolved))
					.result().orElse(null);
		}

		ResolvableProfile knownProfile() {
			return profile == null ? null : ResolvableProfile.CODEC.parse(JsonOps.INSTANCE, profile).result().orElse(null);
		}

		void initializeRuntime() {
			frameIndex = 0;
			needsReset = true;
			// The world still shows the end of the recording, so every touched block has to go back first.
			changedBlocks = new LinkedHashSet<>(blockOrigins.keySet());
			spawnedProjectiles = new HashSet<>();
			externallyTouchedBlocks = new HashSet<>();
			lastBreakPos = null;
			swingSequence = 0;
			swingTicks = 0;
			swingOffHand = false;
		}
	}

	private static final class EchoGroup {
		String id;
		String leaderUuid;
		String leaderName;
		List<GroupMember> members = new ArrayList<>();

		boolean hasMember(UUID uuid) {
			return members.stream().anyMatch(member -> member.matches(uuid));
		}

		boolean isLeader(UUID uuid) {
			return leaderUuid.equals(uuid.toString());
		}

		GroupMember findMember(String name) {
			return members.stream().filter(member -> member.name.equalsIgnoreCase(name)).findFirst().orElse(null);
		}
	}

	private static final class GroupMember {
		String uuid;
		String name;
		boolean fake;
		String dimension;
		boolean anchorSet;
		double anchorX;
		double anchorY;
		double anchorZ;
		boolean anchorYSet;
		float yaw;
		float pitch;

		transient Mannequin entity;

		static GroupMember real(ServerPlayer player) {
			GroupMember member = new GroupMember();
			member.uuid = player.getUUID().toString();
			member.name = player.getScoreboardName();
			return member;
		}

		static GroupMember fake(String name, ServerPlayer at) {
			GroupMember member = new GroupMember();
			member.uuid = UUID.randomUUID().toString();
			member.name = name;
			member.fake = true;
			member.dimension = at.level().dimension().identifier().toString();
			member.anchorSet = true;
			member.anchorX = at.getX();
			member.anchorY = at.getY();
			member.anchorZ = at.getZ();
			member.anchorYSet = true;
			member.yaw = at.getYRot();
			member.pitch = at.getXRot();
			return member;
		}

		boolean matches(UUID playerUuid) {
			return !fake && uuid.equals(playerUuid.toString());
		}
	}

	private static final class MaskProfile {
		String name;
	}

	private static final class PendingInvite {
		String groupId;
		String leaderName;
		int expiresAtTick;
	}

	private static final class SaveData {
		int format = 4;
		EchoSettings settings;
		List<SavedEcho> echoes;
		List<EchoGroup> groups;
		Map<String, MaskProfile> masks;

		SaveData() {
		}

		SaveData(EchoManager manager) {
			settings = manager.settings;
			echoes = manager.echoes.stream().filter(echo -> echo.stored).toList();
			groups = manager.groups;
			masks = manager.masks;
		}
	}
}
