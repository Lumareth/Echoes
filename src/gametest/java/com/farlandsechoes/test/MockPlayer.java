package com.farlandsechoes.test;

import com.mojang.authlib.GameProfile;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.ReferenceCountUtil;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** A real player on the player list, minus the network. Chat and command output is kept in {@link #messages}. */
final class MockPlayer extends ServerPlayer {
	final List<String> messages = new ArrayList<>();
	private final MinecraftServer server;

	private MockPlayer(MinecraftServer server, ServerLevel level, GameProfile profile) {
		super(server, level, profile, ClientInformation.createDefault());
		this.server = server;
	}

	static MockPlayer join(ServerLevel level, String name, Vec3 position) {
		return join(level, name, UUID.randomUUID(), position);
	}

	static MockPlayer join(ServerLevel level, String name, UUID uuid, Vec3 position) {
		MinecraftServer server = level.getServer();
		GameProfile profile = new GameProfile(uuid, name);
		MockPlayer player = new MockPlayer(server, level, profile);
		player.setPos(position);
		net.minecraft.network.Connection connection = new net.minecraft.network.Connection(PacketFlow.SERVERBOUND);
		// Outgoing packets are dropped so long runs and benchmarks do not pile them up in memory.
		new EmbeddedChannel(new ChannelOutboundHandlerAdapter() {
			@Override
			public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) {
				ReferenceCountUtil.release(message);
				promise.setSuccess();
			}
		}, connection);
		server.getPlayerList().placeNewPlayer(connection, player, CommonListenerCookie.createInitial(profile, false));
		player.setNoGravity(true);
		player.moveTo(position);
		return player;
	}

	@Override
	public void sendSystemMessage(Component component, boolean overlay) {
		messages.add(component.getString());
	}

	MockPlayer op() {
		// The test server's default operator level is 0, so ask for the usual one.
		server.getPlayerList().op(nameAndId(), Optional.of(LevelBasedPermissionSet.GAMEMASTER), Optional.empty());
		return this;
	}

	void leave() {
		server.getPlayerList().deop(nameAndId());
		server.getPlayerList().remove(this);
	}

	void moveTo(Vec3 position) {
		setPos(position);
		level().getChunkSource().move(this);
	}

	void moveTo(ServerLevel level, Vec3 position) {
		teleportTo(level, position.x, position.y, position.z, Set.of(), getYRot(), getXRot(), false);
		level().getChunkSource().move(this);
	}

	/** Runs a command as this player and returns what it printed. */
	String run(String command) {
		int before = messages.size();
		server.getCommands().performPrefixedCommand(createCommandSourceStack(), command);
		return String.join("\n", messages.subList(before, messages.size()));
	}

	void place(BlockPos ground, ItemStack stack) {
		setItemInHand(InteractionHand.MAIN_HAND, stack);
		gameMode.useItemOn(this, level(), stack, InteractionHand.MAIN_HAND,
				new BlockHitResult(Vec3.atCenterOf(ground), Direction.UP, ground, false));
	}

	void breakBlock(BlockPos pos) {
		gameMode.destroyBlock(pos);
	}
}
