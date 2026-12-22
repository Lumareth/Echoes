package com.farlandsechoes.compat;

import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import java.util.concurrent.CompletableFuture;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;

/** Works out tab completion. {@code typing} is whoever is typing the command, or null for the console. */
@FunctionalInterface
public interface Suggester {
	CompletableFuture<Suggestions> suggest(MinecraftServer server, Entity typing, CommandContext<?> context,
			SuggestionsBuilder builder) throws CommandSyntaxException;
}
