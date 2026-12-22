package com.farlandsechoes.test;

import static com.farlandsechoes.test.EchoTestSupport.*;

import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.vehicle.boat.ChestBoat;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public class EchoPlaybackTests {
	/** Loads every class the mod hooks into, so a hook that no longer fits this Minecraft version fails here. */
	@GameTest(maxTicks = 20)
	public void everyHookApplies(GameTestHelper helper) {
		org.spongepowered.asm.mixin.MixinEnvironment.getCurrentEnvironment().audit();
		helper.succeed();
	}

	/** https://github.com/Lumareth/Echoes/issues/1: vanilla asks "can anything at all collide with you?" with a null entity. */
	@GameTest(maxTicks = 20)
	public void collisionCheckWithoutAnEntityDoesNotCrash(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		for (String name : new String[] {"cow", "oak_boat", "minecart", "shulker"}) {
			EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.getValue(Identifier.withDefaultNamespace(name));
			Entity entity = type.create(level, EntitySpawnReason.COMMAND);
			entity.setPos(Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(3, 2, 3))));
			level.addFreshEntity(entity);
			level.getEntityCollisions(null, entity.getBoundingBox().inflate(0.5));
			entity.discard();
		}
		helper.succeed();
	}

	/** The same crash the way servers hit it: a player, night time, and ordinary mob spawning. No echoes involved. */
	@GameTest(maxTicks = 4000, environment = "farlands_echoes_test:spawning")
	public void naturalMobSpawningDoesNotCrash(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Vec3 area = farArea(helper);
		MockPlayer player = MockPlayer.join(level, name("Night"), area);
		helper.startSequence()
				.thenWaitUntil(() -> {
					breathe();
					check(helper, loaded(level, area), "area not loaded");
				})
				.thenExecute(() -> {
					level.getServer().getCommands().performPrefixedCommand(level.getServer().createCommandSourceStack(), "time set 18000");
					level.getGameRules().set(GameRules.SPAWN_MOBS, true, level.getServer());
				})
				.thenIdle(3000)
				.thenExecute(() -> {
					int mobs = level.getEntitiesOfClass(net.minecraft.world.entity.Mob.class,
							AABB.ofSize(area, 260, 60, 260)).size();
					level.getGameRules().set(GameRules.SPAWN_MOBS, false, level.getServer());
					player.leave();
					check(helper, mobs > 0, "test setup: no mobs spawned");
				})
				.thenSucceed();
	}

	@GameTest(maxTicks = 200)
	public void pauseAndResumeWork(GameTestHelper helper) {
		MockPlayer player = MockPlayer.join(helper.getLevel(), name("Pause"), farArea(helper));
		helper.startSequence()
				.thenExecute(() -> checkContains(helper, player.run("echo record"), "Recording started"))
				.thenIdle(5)
				.thenExecute(() -> {
					checkContains(helper, player.run("echo pause"), "paused");
					checkContains(helper, player.run("echo resume"), "resumed");
				})
				.thenIdle(5)
				.thenExecute(() -> {
					checkContains(helper, player.run("echo stop"), "Saved 1");
					player.leave();
				})
				.thenSucceed();
	}

	private static ChestBoat boatWithDiamonds(ServerLevel level, Vec3 position) {
		ChestBoat boat = (ChestBoat) BuiltInRegistries.ENTITY_TYPE.getValue(Identifier.withDefaultNamespace("oak_chest_boat")).create(level, EntitySpawnReason.COMMAND);
		boat.setPos(position);
		boat.setItem(0, new ItemStack(Items.DIAMOND, 64));
		level.addFreshEntity(boat);
		return boat;
	}

	@GameTest(maxTicks = 1000)
	public void chestBoatDoesNotDuplicateItems(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Vec3 area = farArea(helper);
		MockPlayer player = MockPlayer.join(level, name("Boat"), area).op();
		ChestBoat[] boat = new ChestBoat[1];
		helper.startSequence()
				.thenWaitUntil(() -> {
					breathe();
					check(helper, loaded(level, area), "area not loaded");
				})
				.thenExecute(() -> {
					boat[0] = boatWithDiamonds(level, area);
					player.startRiding(boat[0], true, true);
					player.run("echo record");
				})
				.thenIdle(20)
				.thenExecute(() -> checkContains(helper, player.run("echo stop"), "Saved 1"))
				.thenIdle(10)
				.thenExecute(() -> checkContains(helper, player.run("echo disable " + echoId(helper, player, player.getScoreboardName())), "Disabled"))
				.thenIdle(2)
				.thenExecute(() -> {
					int dropped = level.getEntitiesOfClass(ItemEntity.class, AABB.ofSize(area, 40, 40, 40)).stream()
							.filter(item -> item.getItem().is(Items.DIAMOND)).mapToInt(item -> item.getItem().getCount()).sum();
					player.leave();
					check(helper, dropped == 0, "disabling the echo dropped " + dropped + " free diamonds");
				})
				.thenSucceed();
	}

	@GameTest(maxTicks = 1000)
	public void deletingAnEchoRemovesItsMount(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Vec3 area = farArea(helper);
		MockPlayer player = MockPlayer.join(level, name("Rider"), area).op();
		helper.startSequence()
				.thenWaitUntil(() -> {
					breathe();
					check(helper, loaded(level, area), "area not loaded");
				})
				.thenExecute(() -> {
					player.startRiding(boatWithDiamonds(level, area), true, true);
					player.run("echo record");
				})
				.thenIdle(10)
				.thenExecute(player::stopRiding)
				.thenIdle(40)
				.thenExecute(() -> checkContains(helper, player.run("echo stop"), "Saved 1"))
				.thenIdle(30)
				.thenExecute(() -> {
					Mannequin echo = echoesOf(level.getServer(), player.getScoreboardName()).getFirst();
					check(helper, echo.getVehicle() == null, "test setup: echo should be on foot here");
					checkContains(helper, player.run("echo delete " + echoId(helper, player, player.getScoreboardName())), "Deleted");
				})
				.thenIdle(3)
				.thenExecute(() -> {
					int left = taggedNear(level, "farlands_echoes.mount", area, 64).size();
					player.leave();
					check(helper, left == 0, left + " invisible mount(s) left in the world");
				})
				.thenSucceed();
	}

	/** Frames recorded in the Nether used to be replayed at those coordinates in the Overworld. */
	@GameTest(maxTicks = 1500)
	public void changingDimensionDoesNotThrowTheEchoAcrossTheWorld(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ServerLevel nether = level.getServer().getLevel(Level.NETHER);
		Vec3 area = farArea(helper);
		MockPlayer player = MockPlayer.join(level, name("Portal"), area);
		double[] furthest = {0};
		helper.startSequence()
				.thenWaitUntil(() -> {
					breathe();
					check(helper, loaded(level, area), "area not loaded");
				})
				.thenExecute(() -> player.run("echo record"))
				.thenIdle(20)
				.thenExecute(() -> player.moveTo(nether, area.add(90, 160, 0)))
				.thenIdle(20)
				.thenExecute(() -> {
					player.moveTo(level, area);
					checkContains(helper, player.run("echo stop"), "Saved 1");
				})
				.thenWaitUntil(() -> {
					breathe();
					check(helper, loaded(level, area), "area not loaded");
				})
				.thenExecuteFor(90, () -> {
					for (Mannequin echo : echoesOf(level.getServer(), player.getScoreboardName())) {
						furthest[0] = Math.max(furthest[0], echo.position().distanceTo(area));
					}
				})
				.thenExecute(() -> {
					player.leave();
					check(helper, furthest[0] < 5, "echo ended up " + Math.round(furthest[0]) + " blocks away");
				})
				.thenSucceed();
	}

	/** An echo whose path crosses the edge of the loaded area used to vanish there. */
	@GameTest(maxTicks = 4000)
	public void echoComesBackAfterWalkingOutOfLoadedChunks(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Vec3 area = farArea(helper);
		MockPlayer player = MockPlayer.join(level, name("Walker"), area);
		int[] step = {0};
		int[] seen = {0};
		helper.startSequence()
				.thenWaitUntil(() -> {
					breathe();
					check(helper, loaded(level, area), "area not loaded");
				})
				.thenExecute(() -> player.run("echo record"))
				.thenExecuteFor(100, () -> {
					breathe();
					step[0]++;
					int out = step[0] <= 50 ? step[0] : 100 - step[0];
					player.moveTo(area.add(out * 8, 0, 0));
				})
				.thenExecute(() -> checkContains(helper, player.run("echo stop"), "Saved 1"))
				.thenExecuteFor(400, EchoTestSupport::breathe)
				.thenExecuteFor(220, () -> {
					breathe();
					if (taggedNear(level, "farlands_echoes.echo", area, 60).stream()
							.anyMatch(entity -> entity.getCustomName().getString().equals(player.getScoreboardName()))) {
						seen[0]++;
					}
				})
				.thenExecute(() -> {
					player.leave();
					check(helper, seen[0] >= 20, "echo was only near its start for " + seen[0] + " of 220 ticks");
				})
				.thenSucceed();
	}
}
