package com.farlandsechoes.test;

import static com.farlandsechoes.test.EchoTestSupport.*;

import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

public class EchoGroupTests {
	private static void makeGroup(GameTestHelper helper, MockPlayer leader, MockPlayer... members) {
		checkContains(helper, leader.run("echo group create"), "Group created");
		for (MockPlayer member : members) {
			checkContains(helper, leader.run("echo group invite " + member.getScoreboardName()), "Invited");
			checkContains(helper, member.run("echo accept"), "Joined");
		}
	}

	@GameTest(maxTicks = 40)
	public void commandsWork(GameTestHelper helper) {
		Vec3 area = farArea(helper);
		MockPlayer leader = MockPlayer.join(helper.getLevel(), name("Lead"), area);
		MockPlayer member = MockPlayer.join(helper.getLevel(), name("Memb"), area);
		MockPlayer other = MockPlayer.join(helper.getLevel(), name("Other"), area);

		checkContains(helper, member.run("echo accept"), "do not have a pending");
		checkContains(helper, leader.run("echo group create"), "Group created");
		checkContains(helper, leader.run("echo group invite " + member.getScoreboardName()), "Invited");
		check(helper, member.messages.stream().anyMatch(line -> line.contains("invited you")), "member was not told about the invite");
		checkContains(helper, member.run("echo refuse"), "refused");
		checkContains(helper, member.run("echo accept"), "do not have a pending");
		checkContains(helper, leader.run("echo group invite " + member.getScoreboardName()), "Invited");
		checkContains(helper, member.run("echo accept"), "Joined");
		checkContains(helper, leader.run("echo group invite " + member.getScoreboardName()), "already in your");
		checkContains(helper, member.run("echo group invite " + other.getScoreboardName()), "Only an echo group leader");
		checkContains(helper, member.run("echo group kick " + leader.getScoreboardName()), "Only an echo group leader");
		checkContains(helper, member.run("echo group disband"), "Only an echo group leader");
		checkContains(helper, leader.run("echo group leave"), "must use /echo group disband");
		checkContains(helper, leader.run("echo group kick " + leader.getScoreboardName()), "cannot be kicked");
		checkContains(helper, other.run("echo group create"), "Group created");
		checkContains(helper, leader.run("echo group invite " + other.getScoreboardName()), "already in another");
		checkContains(helper, member.run("echo group list"), member.getScoreboardName());
		checkContains(helper, member.run("echo group leave"), "Left");
		checkContains(helper, leader.run("echo group invite " + member.getScoreboardName()), "Invited");
		checkContains(helper, member.run("echo accept"), "Joined");
		checkContains(helper, leader.run("echo group kick " + member.getScoreboardName()), "Removed");
		checkContains(helper, leader.run("echo group disband"), "disbanded");
		checkContains(helper, other.run("echo group disband"), "disbanded");
		leader.leave();
		member.leave();
		other.leave();
		helper.succeed();
	}

	@GameTest(maxTicks = 800)
	public void everyMemberGetsAnEchoAndTheyStayInStep(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Vec3 area = farArea(helper);
		MockPlayer leader = MockPlayer.join(level, name("Lead"), area);
		MockPlayer member = MockPlayer.join(level, name("Memb"), area.add(3, 0, 0));
		int[] step = {0};
		helper.startSequence()
				.thenWaitUntil(() -> {
					breathe();
					check(helper, loaded(level, area), "area not loaded");
				})
				.thenExecute(() -> {
					makeGroup(helper, leader, member);
					checkContains(helper, leader.run("echo record"), "Recording started (2)");
					checkContains(helper, member.run("echo group leave"), "cannot leave");
					checkContains(helper, member.run("echo pause"), "Only");
				})
				.thenExecuteFor(40, () -> {
					step[0]++;
					leader.moveTo(area.add(0, 0, step[0] * 0.1));
					member.moveTo(area.add(3, 0, step[0] * 0.1));
				})
				.thenExecute(() -> checkContains(helper, leader.run("echo stop"), "Saved 2"))
				.thenIdle(3)
				.thenExecuteFor(100, () -> {
					List<Mannequin> first = echoesOf(level.getServer(), leader.getScoreboardName());
					List<Mannequin> second = echoesOf(level.getServer(), member.getScoreboardName());
					check(helper, first.size() == 1 && second.size() == 1, "echo count " + first.size() + "/" + second.size());
					check(helper, Math.abs(first.getFirst().getZ() - second.getFirst().getZ()) < 0.001, "echoes out of step");
				})
				.thenExecute(() -> {
					leader.leave();
					member.leave();
				})
				.thenSucceed();
	}

	/** One echo's chunks unload while the other keeps playing: they used to drift apart for good. */
	@GameTest(maxTicks = 3000)
	public void echoesStayInStepWhenOnlyOneIsLoaded(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Vec3 area = farArea(helper);
		Vec3 distant = area.add(1000, 0, 0);
		MockPlayer leader = MockPlayer.join(level, name("Lead"), area);
		MockPlayer member = MockPlayer.join(level, name("Memb"), distant);
		int[] step = {0};
		helper.startSequence()
				.thenWaitUntil(() -> {
					breathe();
					check(helper, loaded(level, area) && loaded(level, distant), "area not loaded");
				})
				.thenExecute(() -> {
					makeGroup(helper, leader, member);
					checkContains(helper, leader.run("echo record"), "Recording started (2)");
				})
				.thenExecuteFor(97, () -> {
					step[0]++;
					leader.moveTo(area.add(0, 0, step[0] * 0.05));
					member.moveTo(distant.add(0, 0, step[0] * 0.05));
				})
				.thenExecute(() -> {
					checkContains(helper, leader.run("echo stop"), "Saved 2");
					member.moveTo(area);
				})
				.thenExecuteFor(230, EchoTestSupport::breathe)
				.thenExecute(() -> member.moveTo(distant))
				.thenWaitUntil(() -> {
					breathe();
					check(helper, loaded(level, distant)
							&& echoesOf(level.getServer(), member.getScoreboardName()).size() == 1, "member echo did not come back");
				})
				.thenIdle(20)
				.thenExecuteFor(60, () -> {
					Mannequin first = echoesOf(level.getServer(), leader.getScoreboardName()).getFirst();
					Mannequin second = echoesOf(level.getServer(), member.getScoreboardName()).getFirst();
					check(helper, Math.abs(first.getZ() - second.getZ()) < 0.001,
							"echoes drifted " + Math.round(Math.abs(first.getZ() - second.getZ()) / 0.05) + " ticks apart");
				})
				.thenExecute(() -> {
					leader.leave();
					member.leave();
				})
				.thenSucceed();
	}

	/** A player who is already recording must not have that recording taken over by a group recording. */
	@GameTest(maxTicks = 200)
	public void soloRecordingSurvivesJoiningAGroup(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Vec3 area = farArea(helper);
		MockPlayer leader = MockPlayer.join(level, name("Lead"), area);
		MockPlayer solo = MockPlayer.join(level, name("Solo"), area);
		helper.startSequence()
				.thenExecute(() -> checkContains(helper, solo.run("echo record"), "Recording started (1)"))
				.thenIdle(20)
				.thenExecute(() -> {
					makeGroup(helper, leader, solo);
					leader.run("echo record");
				})
				.thenIdle(20)
				.thenExecute(() -> {
					checkContains(helper, solo.run("echo stop"), "Saved 1");
					leader.run("echo stop");
					leader.leave();
					solo.leave();
				})
				.thenSucceed();
	}

	@GameTest(maxTicks = 200)
	public void lateJoinerCannotReplaceTheGroupRecording(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Vec3 area = farArea(helper);
		MockPlayer leader = MockPlayer.join(level, name("Lead"), area);
		MockPlayer member = MockPlayer.join(level, name("Memb"), area);
		MockPlayer late = MockPlayer.join(level, name("Late"), area);
		helper.startSequence()
				.thenExecute(() -> {
					makeGroup(helper, leader, member);
					checkContains(helper, member.run("echo record"), "Recording started (2)");
				})
				.thenIdle(20)
				.thenExecute(() -> {
					leader.run("echo group invite " + late.getScoreboardName());
					late.run("echo accept");
					String result = late.run("echo record");
					check(helper, !result.contains("Recording started"), "late joiner replaced the running recording: " + result);
				})
				.thenIdle(5)
				.thenExecute(() -> {
					checkContains(helper, member.run("echo stop"), "Saved 2");
					leader.leave();
					member.leave();
					late.leave();
				})
				.thenSucceed();
	}

	@GameTest(maxTicks = 200)
	public void memberLeavingAtOnceDoesNotBlockStop(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Vec3 area = farArea(helper);
		MockPlayer leader = MockPlayer.join(level, name("Lead"), area);
		MockPlayer member = MockPlayer.join(level, name("Memb"), area);
		helper.startSequence()
				.thenExecute(() -> {
					makeGroup(helper, leader, member);
					leader.run("echo record");
					member.leave();
				})
				.thenIdle(40)
				.thenExecute(() -> {
					checkContains(helper, leader.run("echo stop"), "Saved 1");
					leader.leave();
				})
				.thenSucceed();
	}

	/** The held last frame used to repeat its actions, so one arrow became one arrow per tick. */
	@GameTest(maxTicks = 800)
	public void disconnectedMemberDoesNotRepeatTheirLastAction(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Vec3 area = farArea(helper);
		MockPlayer leader = MockPlayer.join(level, name("Lead"), area);
		MockPlayer member = MockPlayer.join(level, name("Memb"), area.add(3, 0, 0));
		int[] most = {0};
		helper.startSequence()
				.thenWaitUntil(() -> {
					breathe();
					check(helper, loaded(level, area), "area not loaded");
				})
				.thenExecute(() -> {
					makeGroup(helper, leader, member);
					leader.run("echo record");
				})
				.thenIdle(10)
				.thenExecute(() -> {
					Arrow arrow = new Arrow(level, member, new ItemStack(Items.ARROW), null);
					arrow.setDeltaMovement(0, 1.5, 0);
					level.addFreshEntity(arrow);
				})
				.thenIdle(1)
				.thenExecute(member::leave)
				.thenIdle(40)
				.thenExecute(() -> checkContains(helper, leader.run("echo stop"), "Saved 2"))
				.thenExecuteFor(120, () -> most[0] = Math.max(most[0],
						taggedNear(level, "farlands_echoes.projectile", area, 200).size()))
				.thenExecute(() -> {
					leader.leave();
					check(helper, most[0] == 1, "one recorded arrow was replayed as " + most[0]);
				})
				.thenSucceed();
	}

	@GameTest(maxTicks = 200)
	public void membersAreToldWhenTheRecorderLeaves(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Vec3 area = farArea(helper);
		MockPlayer leader = MockPlayer.join(level, name("Lead"), area);
		MockPlayer member = MockPlayer.join(level, name("Memb"), area);
		helper.startSequence()
				.thenExecute(() -> {
					makeGroup(helper, leader, member);
					leader.run("echo record");
				})
				.thenIdle(20)
				.thenExecute(() -> {
					member.messages.clear();
					leader.leave();
				})
				.thenIdle(3)
				.thenExecute(() -> {
					check(helper, member.messages.stream().anyMatch(line -> line.contains("recording")),
							"the recording was dropped without telling anyone");
					checkContains(helper, member.run("echo record"), "Recording started");
					member.leave();
				})
				.thenSucceed();
	}

	/** Two members edit the same block. Each echo used to restore its own idea of the original. */
	@GameTest(maxTicks = 800)
	public void sharedBlockEditsReplayAndCleanUp(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Vec3 area = farArea(helper);
		MockPlayer builder = MockPlayer.join(level, name("Build"), area).op();
		MockPlayer breaker = MockPlayer.join(level, name("Break"), area.add(2, 0, 0));
		BlockPos ground = BlockPos.containing(area).offset(1, -1, 2);
		BlockPos target = ground.above();
		int[] stoneTicks = {0};
		helper.startSequence()
				.thenWaitUntil(() -> {
					breathe();
					check(helper, loaded(level, area), "area not loaded");
				})
				.thenExecute(() -> {
					makeGroup(helper, builder, breaker);
					builder.run("echo record");
				})
				.thenIdle(10)
				.thenExecute(() -> builder.place(ground, new ItemStack(Items.STONE)))
				.thenIdle(10)
				.thenExecute(() -> {
					check(helper, level.getBlockState(target).is(Blocks.STONE), "test setup: stone was not placed");
					breaker.breakBlock(target);
				})
				.thenIdle(40)
				.thenExecute(() -> checkContains(helper, builder.run("echo stop"), "Saved 2"))
				.thenIdle(62)
				.thenExecuteFor(62, () -> {
					if (level.getBlockState(target).is(Blocks.STONE)) {
						stoneTicks[0]++;
					}
				})
				.thenExecute(() -> {
					int first = echoId(helper, builder, builder.getScoreboardName());
					int second = echoId(helper, builder, breaker.getScoreboardName());
					checkContains(helper, builder.run("echo delete " + first), "Deleted");
					checkContains(helper, builder.run("echo delete " + second), "Deleted");
					boolean leftover = !level.getBlockState(target).isAir();
					builder.leave();
					breaker.leave();
					check(helper, !leftover, "deleting the echoes left a block behind that was never there");
					check(helper, stoneTicks[0] >= 8 && stoneTicks[0] <= 13,
							"stone should be there for about 11 ticks per loop, was " + stoneTicks[0]);
				})
				.thenSucceed();
	}

	/** Walking away from a fake member used to spawn another copy of them, over and over. */
	@GameTest(maxTicks = 3000)
	public void fakeMemberIsNotDuplicatedWhenUnloaded(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Vec3 area = farArea(helper);
		MockPlayer leader = MockPlayer.join(level, name("Lead"), area);
		String fakeName = name("Fake");
		helper.startSequence()
				.thenWaitUntil(() -> {
					breathe();
					check(helper, loaded(level, area), "area not loaded");
				})
				.thenExecute(() -> {
					makeGroup(helper, leader);
					checkContains(helper, leader.run("echo group invite " + fakeName), "Added fake player");
				})
				.thenIdle(10)
				.thenExecute(() -> {
					check(helper, taggedNear(level, "farlands_echoes.fake_player", area, 64).size() == 1, "fake member did not spawn");
					leader.moveTo(area.add(1500, 0, 0));
				})
				.thenExecuteFor(300, EchoTestSupport::breathe)
				.thenExecute(() -> leader.moveTo(area))
				.thenWaitUntil(() -> {
					breathe();
					check(helper, loaded(level, area), "area not loaded");
				})
				.thenExecuteFor(60, EchoTestSupport::breathe)
				.thenExecute(() -> {
					int count = taggedNear(level, "farlands_echoes.fake_player", area, 64).size();
					leader.run("echo group disband");
					int left = taggedNear(level, "farlands_echoes.fake_player", area, 64).size();
					leader.leave();
					check(helper, count == 1, "expected 1 fake member, found " + count);
					check(helper, left == 0, left + " fake members left after disbanding");
				})
				.thenSucceed();
	}

	@GameTest(maxTicks = 800)
	public void fakeMemberIsRecordedAndCanDie(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Vec3 area = farArea(helper);
		MockPlayer leader = MockPlayer.join(level, name("Lead"), area);
		String fakeName = name("Fake");
		helper.startSequence()
				.thenWaitUntil(() -> {
					breathe();
					check(helper, loaded(level, area), "area not loaded");
				})
				.thenExecute(() -> {
					makeGroup(helper, leader);
					leader.run("echo group invite " + fakeName);
				})
				.thenIdle(5)
				.thenExecute(() -> checkContains(helper, leader.run("echo record"), "Recording started (2)"))
				.thenIdle(20)
				.thenExecute(() -> {
					checkContains(helper, leader.run("echo stop"), "Saved 2");
					Entity fake = taggedNear(level, "farlands_echoes.fake_player", area, 64).getFirst();
					fake.kill(level);
				})
				.thenIdle(40)
				.thenExecute(() -> {
					check(helper, echoesOf(level.getServer(), fakeName).size() == 1, "fake member's echo is missing");
					check(helper, !leader.run("echo group list").contains(fakeName), "dead fake member is still in the group");
					check(helper, taggedNear(level, "farlands_echoes.fake_player", area, 64).isEmpty(), "dead fake member respawned");
					leader.leave();
				})
				.thenSucceed();
	}

	@GameTest(maxTicks = 200)
	public void onlyOperatorsCanManageEveryonesEchoes(GameTestHelper helper) {
		MockPlayer player = MockPlayer.join(helper.getLevel(), name("Plain"), farArea(helper));
		helper.startSequence()
				.thenExecute(() -> checkContains(helper, player.run("echo record"), "Recording started"))
				.thenIdle(10)
				.thenExecute(() -> {
					checkContains(helper, player.run("echo stop"), "Saved 1");
					int id = echoId(helper, player, player.getScoreboardName());
					for (String command : List.of("settings", "settings EchoIDs false", "delete " + id, "delete all",
							"disable " + id, "enable " + id, "sync " + id, "sync all")) {
						String result = player.run("echo " + command);
						check(helper, result.contains("<--[HERE]"), "a normal player could run /echo " + command + ": " + result);
					}
					checkContains(helper, player.run("echo list"), "#" + id);
					player.op();
					checkContains(helper, player.run("echo settings"), "Echo settings");
					checkContains(helper, player.run("echo disable " + id), "Disabled");
					checkContains(helper, player.run("echo delete " + id), "Deleted");
					player.leave();
				})
				.thenSucceed();
	}

	private static java.util.List<String> tab(MockPlayer player, String command) {
		return com.farlandsechoes.compat.CommandCompat.suggestionsFor(player, command).join().getList().stream()
				.map(com.mojang.brigadier.suggestion.Suggestion::getText).toList();
	}

	@GameTest(maxTicks = 200)
	public void tabCompletionWorks(GameTestHelper helper) {
		Vec3 area = farArea(helper);
		MockPlayer leader = MockPlayer.join(helper.getLevel(), name("Tab"), area).op();
		MockPlayer member = MockPlayer.join(helper.getLevel(), name("Mate"), area);
		helper.startSequence()
				.thenExecute(() -> {
					makeGroup(helper, leader, member);
					leader.run("echo record");
				})
				.thenIdle(10)
				.thenExecute(() -> {
					checkContains(helper, leader.run("echo stop"), "Saved 2");
					int id = echoId(helper, leader, leader.getScoreboardName());
					check(helper, tab(leader, "echo settings Max").contains("MaximumEchoes"), "settings: " + tab(leader, "echo settings Max"));
					check(helper, tab(leader, "echo group kick ").contains(member.getScoreboardName()), "kick: " + tab(leader, "echo group kick "));
					check(helper, tab(leader, "echo teleport ").contains(Integer.toString(id)), "teleport: " + tab(leader, "echo teleport "));
					check(helper, tab(leader, "echo delete ").contains(Integer.toString(id)), "delete: " + tab(leader, "echo delete "));
					check(helper, tab(leader, "echo rename ").contains(Integer.toString(id)), "rename: " + tab(leader, "echo rename "));
					leader.run("echo settings AllowDeletingAllEchoes true");
					leader.run("echo delete all");
					leader.run("echo group disband");
					leader.leave();
					member.leave();
				})
				.thenSucceed();
	}
}
