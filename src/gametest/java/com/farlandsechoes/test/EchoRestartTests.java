package com.farlandsechoes.test;

import static com.farlandsechoes.test.EchoTestSupport.*;

import com.farlandsechoes.EchoManager;
import com.farlandsechoes.compat.Compat;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPInputStream;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

/** Each test restarts the mod, so each one runs in an environment (and therefore a batch) of its own. */
public class EchoRestartTests {
	private static void restart(MinecraftServer server) {
		EchoManager.stop(server);
		EchoManager.start(server);
	}

	@GameTest(maxTicks = 1000, environment = "farlands_echoes_test:restart_a")
	public void echoesAndGroupsSurviveARestart(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Vec3 area = farArea(helper);
		MockPlayer player = MockPlayer.join(level, name("Saver"), area);
		String fakeName = name("Fake");
		helper.startSequence()
				.thenWaitUntil(() -> {
					breathe();
					check(helper, loaded(level, area), "area not loaded");
				})
				.thenExecute(() -> {
					player.run("echo group create");
					player.run("echo group invite " + fakeName);
					checkContains(helper, player.run("echo record"), "Recording started (2)");
				})
				.thenIdle(20)
				.thenExecute(() -> {
					checkContains(helper, player.run("echo stop"), "Saved 2");
					restart(level.getServer());
				})
				.thenIdle(20)
				.thenExecute(() -> {
					int echoes = echoesOf(level.getServer(), player.getScoreboardName()).size();
					int fakes = taggedNear(level, "farlands_echoes.fake_player", area, 64).size();
					checkContains(helper, player.run("echo group list"), fakeName);
					player.leave();
					check(helper, echoes == 1, echoes + " echoes after a restart");
					check(helper, fakes == 1, fakes + " fake members after a restart");
				})
				.thenSucceed();
	}

	/** What a crash or a rolled back region file leaves behind: the echo is saved but its entity is gone. */
	@GameTest(maxTicks = 1000, environment = "farlands_echoes_test:restart_b")
	public void missingEchoEntityIsRecreated(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Vec3 area = farArea(helper);
		MockPlayer player = MockPlayer.join(level, name("Lost"), area);
		helper.startSequence()
				.thenWaitUntil(() -> {
					breathe();
					check(helper, loaded(level, area), "area not loaded");
				})
				.thenExecute(() -> player.run("echo record"))
				.thenIdle(20)
				.thenExecute(() -> {
					checkContains(helper, player.run("echo stop"), "Saved 1");
					EchoManager.stop(level.getServer());
					echoesOf(level.getServer(), player.getScoreboardName()).forEach(Entity::discard);
					EchoManager.start(level.getServer());
				})
				.thenIdle(40)
				.thenExecute(() -> {
					int echoes = echoesOf(level.getServer(), player.getScoreboardName()).size();
					player.leave();
					check(helper, echoes == 1, "echo is enabled but has " + echoes + " entities");
				})
				.thenSucceed();
	}

	/** Tab completion offers the masked name; inviting it used to create a fake player instead. */
	@GameTest(maxTicks = 200, environment = "farlands_echoes_test:restart_c")
	public void maskedPlayerCanBeInvited(GameTestHelper helper) throws IOException {
		MinecraftServer server = helper.getLevel().getServer();
		Vec3 area = farArea(helper);
		MockPlayer leader = MockPlayer.join(helper.getLevel(), name("Lead"), area);
		MockPlayer masked = MockPlayer.join(helper.getLevel(), name("Hidden"), area);
		EchoManager.stop(server);
		Path file = server.getWorldPath(LevelResource.ROOT).resolve("farlands_echoes").resolve("echoes.json");
		JsonObject data = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
		JsonObject mask = new JsonObject();
		mask.addProperty("name", "MaskName");
		data.getAsJsonObject("masks").add(masked.getUUID().toString(), mask);
		Files.writeString(file, data.toString());
		EchoManager.start(server);
		leader.run("echo group create");
		checkContains(helper, leader.run("echo group invite MaskName"), "Invited");
		checkContains(helper, masked.run("echo accept"), "Joined");
		leader.run("echo group disband");
		leader.leave();
		masked.leave();
		helper.succeed();
	}

	/** 0.9.0 kept all frames in echoes.json and saved its entities, often too many of them, with the world. */
	@GameTest(maxTicks = 1000, environment = "farlands_echoes_test:restart_d")
	public void savesFromOlderVersionsAreUpgraded(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		MinecraftServer server = level.getServer();
		Path folder = server.getWorldPath(LevelResource.ROOT).resolve("farlands_echoes");
		Vec3 area = farArea(helper);
		MockPlayer player = MockPlayer.join(level, name("Old"), area);
		int[] step = {0};
		helper.startSequence()
				.thenWaitUntil(() -> {
					breathe();
					check(helper, loaded(level, area), "area not loaded");
				})
				.thenExecute(() -> {
					player.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.DIAMOND_HELMET));
					player.run("echo record");
				})
				.thenExecuteFor(30, () -> player.moveTo(area.add(0, 0, ++step[0] * 0.1)))
				.thenExecute(() -> {
					checkContains(helper, player.run("echo stop"), "Saved 1");
					EchoManager.stop(server);
					toOldFormat(folder);
					for (int i = 0; i < 5; i++) {
						Entity copy = Compat.MANNEQUIN.create(level, EntitySpawnReason.COMMAND);
						copy.addTag("farlands_echoes.fake_player");
						copy.setPos(area);
						level.addFreshEntity(copy);
					}
					EchoManager.start(server);
				})
				.thenIdle(40)
				.thenExecute(() -> {
					int echoes = echoesOf(server, player.getScoreboardName()).size();
					boolean helmet = echoes == 1 && echoesOf(server, player.getScoreboardName()).getFirst()
							.getItemBySlot(EquipmentSlot.HEAD).is(Items.DIAMOND_HELMET);
					int copies = taggedNear(level, "farlands_echoes.fake_player", area, 64).size();
					restart(server);
					boolean stillListed = player.run("echo list").contains(player.getScoreboardName());
					player.leave();
					check(helper, echoes == 1 && helmet, "old echo was not restored with its equipment");
					check(helper, copies == 0, copies + " leftover copies were not cleared");
					check(helper, stillListed, "echo was lost in the first restart after the upgrade");
					check(helper, contains(folder, "echoes-before-upgrade"), "no backup of the old save");
				})
				.thenSucceed();
	}

	/** The broken file used to be overwritten with an empty one at the next save. */
	@GameTest(maxTicks = 200, environment = "farlands_echoes_test:restart_e")
	public void damagedSaveIsKept(GameTestHelper helper) throws IOException {
		MinecraftServer server = helper.getLevel().getServer();
		Path folder = server.getWorldPath(LevelResource.ROOT).resolve("farlands_echoes");
		EchoManager.stop(server);
		Path file = folder.resolve("echoes.json");
		String good = Files.readString(file);
		Files.writeString(file, good.substring(0, good.length() / 2));
		restartAfterDamage(server);
		check(helper, contains(folder, "echoes-damaged"), "the damaged file was not kept");
		EchoManager.stop(server);
		Files.writeString(file, good);
		EchoManager.start(server);
		helper.succeed();
	}

	private static void restartAfterDamage(MinecraftServer server) {
		EchoManager.start(server);
		EchoManager.current().settingsChanged();
	}

	private static boolean contains(Path folder, String prefix) {
		try (var files = Files.list(folder)) {
			return files.anyMatch(path -> path.getFileName().toString().startsWith(prefix));
		} catch (IOException exception) {
			throw new UncheckedIOException(exception);
		}
	}

	private static void toOldFormat(Path folder) {
		try {
			Path file = folder.resolve("echoes.json");
			JsonObject data = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
			data.addProperty("format", 3);
			for (var element : data.getAsJsonArray("echoes")) {
				JsonObject echo = element.getAsJsonObject();
				Path recording = folder.resolve("recordings").resolve(echo.get("id").getAsString() + ".json.gz");
				JsonArray frames;
				try (var reader = new InputStreamReader(new GZIPInputStream(Files.newInputStream(recording)), StandardCharsets.UTF_8)) {
					frames = JsonParser.parseReader(reader).getAsJsonArray();
				}
				JsonObject equipment = null;
				for (var frame : frames) {
					if (frame.getAsJsonObject().has("equipment")) {
						equipment = frame.getAsJsonObject().getAsJsonObject("equipment");
					}
					frame.getAsJsonObject().add("equipment", equipment.deepCopy());
				}
				echo.add("frames", frames);
				echo.remove("blockOrigins");
				echo.remove("blockEntityOrigins");
				echo.remove("profile");
				Files.delete(recording);
			}
			Files.writeString(file, data.toString());
		} catch (IOException exception) {
			throw new UncheckedIOException(exception);
		}
	}
}
