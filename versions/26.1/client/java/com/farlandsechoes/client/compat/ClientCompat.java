package com.farlandsechoes.client.compat;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;

/** The client parts of Minecraft that differ between versions. This copy is for 26.1 to 26.1.2. */
public final class ClientCompat {
	private ClientCompat() {
	}

	public static boolean isScreenOpen(Minecraft client) {
		return client.screen != null;
	}

	/** Shows a swing that is {@code progress} (0 to 1) of the way through. */
	public static void showSwing(AvatarRenderState state, InteractionHand hand, HumanoidArm mainArm, float progress) {
		state.attackTime = progress;
		state.attackArm = hand == InteractionHand.OFF_HAND ? mainArm.getOpposite() : mainArm;
	}

	public static void hideSwing(AvatarRenderState state) {
		state.attackTime = 0.0F;
	}
}
