package com.farlandsechoes.client.compat;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.component.SwingAnimation;

/** The client parts of Minecraft that differ between versions. This copy is for 26.4 and later. */
public final class ClientCompat {
	private ClientCompat() {
	}

	public static boolean isScreenOpen(Minecraft client) {
		return client.gui.screen() != null;
	}

	/** Shows a swing that is {@code progress} (0 to 1) of the way through. */
	public static void showSwing(AvatarRenderState state, InteractionHand hand, HumanoidArm mainArm, float progress) {
		state.currentSwing = new LivingEntity.SwingDescription(hand, SwingAnimation.DEFAULT, SwingAnimation.DEFAULT.duration());
		state.swingAnimation = progress;
	}

	public static void hideSwing(AvatarRenderState state) {
		state.currentSwing = null;
		state.swingAnimation = 0.0F;
	}
}
