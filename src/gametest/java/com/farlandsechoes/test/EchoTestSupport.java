package com.farlandsechoes.test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.phys.Vec3;

final class EchoTestSupport {
	private static final AtomicInteger NEXT_AREA = new AtomicInteger();
	private static final AtomicInteger NEXT_NAME = new AtomicInteger();
	/** The top block of the test world's superflat ground, which moved between Minecraft versions. */
	static int floor(ServerLevel level) {
		return level.getChunkSource().getGenerator().getSpawnHeight(level) - 1;
	}

	private EchoTestSupport() {
	}

	/** A spot far from every other test, so nothing but this test's players keeps its chunks loaded. */
	static Vec3 farArea(GameTestHelper helper) {
		BlockPos origin = helper.absolutePos(BlockPos.ZERO);
		return new Vec3((origin.getX() >> 4 << 4) + 8.5, floor(helper.getLevel()) + 1, (origin.getZ() >> 4 << 4) + 4000 + NEXT_AREA.incrementAndGet() * 4000 + 8.5);
	}

	static String name(String prefix) {
		return prefix + NEXT_NAME.incrementAndGet();
	}

	static void check(GameTestHelper helper, boolean condition, String message) {
		if (!condition) {
			throw helper.assertionException(Component.literal(message));
		}
	}

	static void checkContains(GameTestHelper helper, String actual, String expected) {
		check(helper, actual.contains(expected), "expected \"" + expected + "\" but got \"" + actual + "\"");
	}

	static boolean loaded(ServerLevel level, Vec3 position) {
		return level.isPositionEntityTicking(BlockPos.containing(position));
	}

	/** Gametests tick flat out. Chunk loading runs on real threads, so give it real time. */
	static void breathe() {
		try {
			Thread.sleep(8);
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
		}
	}

	static List<Entity> tagged(MinecraftServer server, String tag) {
		List<Entity> found = new ArrayList<>();
		for (ServerLevel level : server.getAllLevels()) {
			for (Entity entity : level.getAllEntities()) {
				if (entity.entityTags().contains(tag)) {
					found.add(entity);
				}
			}
		}
		return found;
	}

	static List<Entity> taggedNear(ServerLevel level, String tag, Vec3 center, double radius) {
		return tagged(level.getServer(), tag).stream()
				.filter(entity -> entity.level() == level && entity.position().distanceTo(center) < radius).toList();
	}

	static List<Mannequin> echoesOf(MinecraftServer server, String playerName) {
		return tagged(server, "farlands_echoes.echo").stream()
				.filter(entity -> entity.getCustomName() != null
						&& entity.getCustomName().getString().split(" ")[0].equals(playerName))
				.map(Mannequin.class::cast).toList();
	}

	static int echoId(GameTestHelper helper, MockPlayer player, String sourceName) {
		Matcher matcher = Pattern.compile("#(\\d+)[^\\[\\n]*\\[" + sourceName + "]").matcher(player.run("echo list"));
		check(helper, matcher.find(), "no echo listed for " + sourceName);
		return Integer.parseInt(matcher.group(1));
	}
}
