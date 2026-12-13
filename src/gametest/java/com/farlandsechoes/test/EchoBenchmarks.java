package com.farlandsechoes.test;

import static com.farlandsechoes.test.EchoTestSupport.*;

import com.farlandsechoes.EchoManager;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Skipped unless run with "gradlew runGameTest -Pbench". Results are logged on lines starting with BENCH. */
public class EchoBenchmarks {
	private static final Logger LOGGER = LoggerFactory.getLogger("BENCH");

	private static boolean skip(GameTestHelper helper) {
		if (Boolean.getBoolean("echoes.bench")) {
			return false;
		}
		helper.succeed();
		return true;
	}

	private static void dress(MockPlayer player) {
		player.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.NETHERITE_SWORD));
		player.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
		player.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.NETHERITE_HELMET));
		player.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.NETHERITE_CHESTPLATE));
		player.setItemSlot(EquipmentSlot.LEGS, new ItemStack(Items.NETHERITE_LEGGINGS));
		player.setItemSlot(EquipmentSlot.FEET, new ItemStack(Items.NETHERITE_BOOTS));
	}

	private static void walk(List<MockPlayer> players, Vec3 area, int step) {
		for (int index = 0; index < players.size(); index++) {
			double angle = step * 0.05 + index;
			players.get(index).setPos(area.add(index % 10 * 2 + Math.cos(angle) * 3, 0, index / 10 * 2 + Math.sin(angle) * 3));
			players.get(index).setYRot(step * 3 % 360);
		}
	}

	private static long heapUsed() {
		for (int i = 0; i < 4; i++) {
			System.gc();
		}
		return Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
	}

	private static String tickStats(MinecraftServer server, int ticks, Runnable beforeEach) {
		long[] samples = new long[ticks];
		for (int i = 0; i < ticks; i++) {
			beforeEach.run();
			long start = System.nanoTime();
			EchoManager.tick(server);
			samples[i] = System.nanoTime() - start;
		}
		Arrays.sort(samples);
		return String.format(Locale.ROOT, "avg %.3f ms, p99 %.3f ms, max %.3f ms",
				Arrays.stream(samples).average().orElse(0) / 1e6, samples[(int) (ticks * 0.99)] / 1e6, samples[ticks - 1] / 1e6);
	}

	private static double timeMs(Runnable action) {
		long start = System.nanoTime();
		action.run();
		return (System.nanoTime() - start) / 1e6;
	}

	/** 40 people in a group, which is the default limit, recorded for five minutes. */
	@GameTest(maxTicks = 20000, environment = "farlands_echoes_test:bench_a")
	public void fullGroup(GameTestHelper helper) {
		if (skip(helper)) {
			return;
		}
		ServerLevel level = helper.getLevel();
		MinecraftServer server = level.getServer();
		Vec3 area = farArea(helper);
		List<MockPlayer> players = new ArrayList<>();
		for (int i = 0; i < 40; i++) {
			players.add(MockPlayer.join(level, name("Bench"), area));
			dress(players.get(i));
		}
		MockPlayer leader = players.getFirst().op();
		helper.startSequence()
				.thenWaitUntil(() -> {
					breathe();
					check(helper, loaded(level, area), "area not loaded");
				})
				.thenExecute(() -> {
					LOGGER.info("BENCH idle, no echoes: {}", tickStats(server, 2000, () -> { }));
					LOGGER.info("BENCH group command with nothing saved: {} ms", String.format(Locale.ROOT, "%.2f", timeMs(() -> leader.run("echo group create"))));
					for (MockPlayer member : players.subList(1, players.size())) {
						leader.run("echo group invite " + member.getScoreboardName());
						member.run("echo accept");
					}
					leader.run("echo settings AllowDeletingAllEchoes true");
					checkContains(helper, leader.run("echo record"), "Recording started (40)");
					long before = heapUsed();
					int[] step = {0};
					LOGGER.info("BENCH recording 40 players: {}", tickStats(server, 6000, () -> walk(players, area, step[0]++)));
					LOGGER.info("BENCH memory for 40 players x 5 min: {} MB", (heapUsed() - before) >> 20);
					LOGGER.info("BENCH /echo stop with 40 x 5 min: {} ms", Math.round(timeMs(() -> checkContains(helper, leader.run("echo stop"), "Saved 40"))));
					LOGGER.info("BENCH playing 40 echoes, first loop: {}", tickStats(server, 6000, () -> { }));
					LOGGER.info("BENCH playing 40 echoes, later loops: {}", tickStats(server, 6000, () -> { }));
					LOGGER.info("BENCH changing one setting with 40 x 5 min saved: {} ms", Math.round(timeMs(() -> leader.run("echo settings EchoNameTags true"))));
				})
				.thenIdle(5)
				.thenExecute(() -> {
					LOGGER.info("BENCH restart (stop + load) with 40 x 5 min: {} ms", Math.round(timeMs(() -> {
						EchoManager.stop(server);
						EchoManager.start(server);
					})));
					// Only now is everything certain to be on disk: recordings are written in the background.
					LOGGER.info("BENCH save folder: {} MB", folderSize(server) >> 20);
					LOGGER.info("BENCH delete all: {} ms", Math.round(timeMs(() -> leader.run("echo delete all"))));
					leader.run("echo group disband");
					players.forEach(MockPlayer::leave);
				})
				.thenSucceed();
	}

	private static long folderSize(MinecraftServer server) {
		try (var files = Files.walk(server.getWorldPath(LevelResource.ROOT).resolve("farlands_echoes"))) {
			return files.filter(Files::isRegularFile).mapToLong(path -> path.toFile().length()).sum();
		} catch (IOException exception) {
			throw new java.io.UncheckedIOException(exception);
		}
	}

	/** 20 echoes and 5 fake members that nobody is near. Ideally this costs nothing. */
	@GameTest(maxTicks = 20000, environment = "farlands_echoes_test:bench_b")
	public void nobodyNearby(GameTestHelper helper) {
		if (skip(helper)) {
			return;
		}
		ServerLevel level = helper.getLevel();
		MinecraftServer server = level.getServer();
		Vec3 area = farArea(helper);
		MockPlayer player = MockPlayer.join(level, name("Away"), area).op();
		List<Long> samples = new ArrayList<>();
		int[] recording = {0};
		helper.startSequence()
				.thenWaitUntil(() -> {
					breathe();
					check(helper, loaded(level, area), "area not loaded");
				})
				.thenExecute(() -> player.run("echo group create"))
				.thenExecute(() -> {
					for (int i = 0; i < 4; i++) {
						player.run("echo group invite " + name("BFake"));
					}
				})
				.thenExecuteFor(84, () -> {
					if (recording[0]++ % 21 == 0) {
						player.run("echo stop");
						checkContains(helper, player.run("echo record"), "Recording started (5)");
					}
				})
				.thenExecute(() -> {
					player.run("echo stop");
					player.moveTo(area.add(3000, 0, 0));
				})
				.thenExecuteFor(60, EchoTestSupport::breathe)
				.thenExecuteFor(100, () -> {
					breathe();
					long start = System.nanoTime();
					EchoManager.tick(server);
					samples.add(System.nanoTime() - start);
					if (samples.size() % 25 == 0) {
						LOGGER.info("BENCH   away tick {}: {} ms", samples.size(), samples.getLast() / 1_000_000);
					}
				})
				.thenExecute(() -> {
					samples.sort(null);
					LOGGER.info("BENCH 20 echoes + 4 fake members, nobody nearby: avg {} ms, p99 {} ms, max {} ms",
							String.format(Locale.ROOT, "%.3f", samples.stream().mapToLong(Long::longValue).average().orElse(0) / 1e6),
							String.format(Locale.ROOT, "%.3f", samples.get(samples.size() * 99 / 100) / 1e6),
							String.format(Locale.ROOT, "%.3f", samples.getLast() / 1e6));
					player.moveTo(area);
				})
				.thenWaitUntil(() -> {
					breathe();
					check(helper, loaded(level, area), "area not loaded");
				})
				.thenExecuteFor(40, EchoTestSupport::breathe)
				.thenExecute(() -> {
					LOGGER.info("BENCH fake member entities after coming back: {} (should be 4)",
							taggedNear(level, "farlands_echoes.fake_player", area, 100).size());
					player.run("echo delete all");
					player.run("echo group disband");
					player.leave();
				})
				.thenSucceed();
	}
}
